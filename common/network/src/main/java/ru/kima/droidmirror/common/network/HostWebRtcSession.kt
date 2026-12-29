package ru.kima.droidmirror.common.network

import android.content.Intent
import android.media.projection.MediaProjection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import ru.kima.droidmirror.common.protocol.Answer
import ru.kima.droidmirror.common.protocol.ControlCodec
import ru.kima.droidmirror.common.protocol.ControlMessage
import ru.kima.droidmirror.common.protocol.Disconnect
import ru.kima.droidmirror.common.protocol.Offer
import ru.kima.droidmirror.common.protocol.ProtocolEnvelope
import ru.kima.droidmirror.common.protocol.ProtocolException
import ru.kima.droidmirror.common.protocol.SignalingMessage
import java.io.Closeable
import java.nio.ByteBuffer
import ru.kima.droidmirror.common.protocol.IceCandidate as ProtocolIceCandidate

/**
 * Host-side WebRTC session that captures the device screen with [ScreenCapturerAndroid],
 * publishes an H.264-preferred video track and exposes the control data channel.
 *
 * Create and start this session only after the MediaProjection foreground service is running.
 */
class HostWebRtcSession(
    private val sessionId: String,
    private val webRtcCore: WebRtcCore,
    private val mediaProjectionPermissionData: Intent,
    private val videoConfig: VideoCaptureConfig = VideoCaptureConfig(),
    private val controlCodec: ControlCodec = ControlCodec(),
    private val listener: WebRtcSessionListener = NoOpWebRtcSessionListener,
) : Closeable {
    private val lock = Any()

    private val _connectionState = MutableStateFlow(WebRtcConnectionState.NEW)
    val connectionState: StateFlow<WebRtcConnectionState> = _connectionState.asStateFlow()

    private val _dataChannelState = MutableStateFlow(WebRtcDataChannelState.CLOSED)
    val dataChannelState: StateFlow<WebRtcDataChannelState> = _dataChannelState.asStateFlow()

    private var started = false
    private var closed = false
    private var remoteDescriptionSet = false

    private var peerConnection: PeerConnection? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var dataChannel: DataChannel? = null

    private val pendingRemoteCandidates = ArrayDeque<org.webrtc.IceCandidate>()

    private val mediaProjectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!closed) {
                updateConnectionState(WebRtcConnectionState.DISCONNECTED)
                listener.onError(WebRtcException("MediaProjection was stopped"))
            }
        }
    }

    private val peerConnectionObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState) = Unit

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) = Unit

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) = Unit

        override fun onIceCandidate(candidate: org.webrtc.IceCandidate) {
            if (!closed) {
                listener.onLocalSignal(candidate.toProtocolCandidate(sessionId))
            }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out org.webrtc.IceCandidate>?) = Unit

        override fun onAddStream(stream: MediaStream?) = Unit

        override fun onRemoveStream(stream: MediaStream?) = Unit

        override fun onDataChannel(channel: DataChannel?) = Unit

        override fun onRenegotiationNeeded() = Unit

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            val mapped = newState.toWebRtcConnectionState()
            updateConnectionState(mapped)
        }
    }

    fun start() {
        synchronized(lock) {
            check(!closed) { "HostWebRtcSession is closed" }
            if (started) return
            started = true
        }

        try {
            val connection = webRtcCore.createPeerConnection(peerConnectionObserver)
            synchronized(lock) { peerConnection = connection }

            val capturer =
                ScreenCapturerAndroid(mediaProjectionPermissionData, mediaProjectionCallback)
            synchronized(lock) { screenCapturer = capturer }

            val helper = webRtcCore.createSurfaceTextureHelper("DroidMirrorScreenCapture")
            synchronized(lock) { surfaceTextureHelper = helper }

            val source = webRtcCore.createVideoSource(isScreencast = true)
            synchronized(lock) { videoSource = source }
            source.setIsScreencast(true)
            source.adaptOutputFormat(videoConfig.width, videoConfig.height, videoConfig.fps)

            capturer.initialize(helper, webRtcCore.applicationContext, source.capturerObserver)

            val track = webRtcCore.createVideoTrack("screen-video", source)
            synchronized(lock) { videoTrack = track }

            val transceiver = connection.addTransceiver(
                track,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY),
            )
            preferH264(transceiver)

            val channel = connection.createDataChannel(
                CONTROL_DATA_CHANNEL_LABEL,
                DataChannel.Init().apply { ordered = true },
            )
            synchronized(lock) { dataChannel = channel }
            registerDataChannelObserver(channel)
            updateDataChannelState(channel.state().toWebRtcDataChannelState())

            val densityDpi = webRtcCore.applicationContext.resources.displayMetrics.densityDpi
            capturer.startCapture(videoConfig.width, videoConfig.height, densityDpi)

            createOffer(connection)
        } catch (cause: Throwable) {
            listener.onError(WebRtcException("Unable to start host WebRTC session", cause))
            close()
        }
    }

    fun handleSignal(message: SignalingMessage) {
        if (closed) return

        when (message) {
            is Answer -> {
                if (message.sessionId != sessionId) return
                setRemoteDescription(
                    SessionDescription(SessionDescription.Type.ANSWER, message.sdp),
                )
            }

            is ProtocolIceCandidate -> {
                if (message.sessionId != sessionId) return
                addOrQueueRemoteCandidate(message.toWebRtcCandidate())
            }

            is Disconnect -> close()

            else -> listener.onError(
                WebRtcException("Unexpected signaling message for host session: $message"),
            )
        }
    }

    fun sendControl(message: ControlMessage): Boolean {
        if (closed) return false
        val channel = synchronized(lock) { dataChannel } ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false

        val text = try {
            controlCodec.encode(ProtocolEnvelope(payload = message))
        } catch (error: ProtocolException) {
            listener.onError(error)
            return false
        }

        val buffer = DataChannel.Buffer(
            ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)),
            false,
        )
        return runCatching { channel.send(buffer) }.getOrDefault(false)
    }

    override fun close() {
        val connection: PeerConnection?
        val capturer: ScreenCapturerAndroid?
        val helper: SurfaceTextureHelper?
        val source: VideoSource?
        val track: VideoTrack?
        val channel: DataChannel?

        synchronized(lock) {
            if (closed) return
            closed = true
            connection = peerConnection.also { peerConnection = null }
            capturer = screenCapturer.also { screenCapturer = null }
            helper = surfaceTextureHelper.also { surfaceTextureHelper = null }
            source = videoSource.also { videoSource = null }
            track = videoTrack.also { videoTrack = null }
            channel = dataChannel.also { dataChannel = null }
            pendingRemoteCandidates.clear()
        }

        if (capturer != null) {
            runCatching { capturer.stopCapture() }
            runCatching { capturer.mediaProjection?.stop() }
            runCatching { capturer.dispose() }
        }
        if (channel != null) {
            runCatching { channel.unregisterObserver() }
            runCatching { channel.close() }
        }
        if (connection != null) {
            runCatching { connection.close() }
            runCatching { connection.dispose() }
        }
        if (channel != null) {
            runCatching { channel.dispose() }
        }
        if (track != null) {
            runCatching { track.dispose() }
        }
        if (source != null) {
            runCatching { source.dispose() }
        }
        if (helper != null) {
            runCatching { helper.dispose() }
        }

        updateDataChannelState(WebRtcDataChannelState.CLOSED)
        updateConnectionState(WebRtcConnectionState.CLOSED)
    }

    private fun createOffer(connection: PeerConnection) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }

        connection.createOffer(
            object : SimpleSdpObserver(
                onCreateSuccess = { description ->
                    if (!closed) {
                        connection.setLocalDescription(
                            object : SimpleSdpObserver(
                                onSetSuccess = {
                                    if (!closed) {
                                        val localDescription =
                                            connection.localDescription ?: description
                                        listener.onLocalSignal(
                                            Offer(
                                                sessionId = sessionId,
                                                sdp = localDescription.description,
                                            ),
                                        )
                                    }
                                },
                                onFailure = { error ->
                                    reportError("setLocalDescription failed", error)
                                },
                            ) {},
                            description,
                        )
                    }
                },
                onFailure = { error -> reportError("createOffer failed", error) },
            ) {},
            constraints,
        )
    }

    private fun setRemoteDescription(description: SessionDescription) {
        val connection = synchronized(lock) { peerConnection } ?: return
        connection.setRemoteDescription(
            object : SimpleSdpObserver(
                onSetSuccess = {
                    if (!closed) {
                        val queued = synchronized(lock) {
                            remoteDescriptionSet = true
                            pendingRemoteCandidates.toList()
                                .also { pendingRemoteCandidates.clear() }
                        }
                        queued.forEach { candidate ->
                            val added = runCatching { connection.addIceCandidate(candidate) }
                                .getOrDefault(false)
                            if (!added) {
                                listener.onError(WebRtcException("Failed to add queued ICE candidate"))
                            }
                        }
                    }
                },
                onFailure = { error -> reportError("setRemoteDescription failed", error) },
            ) {},
            description,
        )
    }

    private fun addOrQueueRemoteCandidate(candidate: org.webrtc.IceCandidate) {
        val connection = synchronized(lock) { peerConnection } ?: return
        val shouldAdd = synchronized(lock) {
            if (!remoteDescriptionSet) {
                pendingRemoteCandidates.add(candidate)
                false
            } else {
                true
            }
        }
        if (!shouldAdd) return

        val added = runCatching { connection.addIceCandidate(candidate) }.getOrDefault(false)
        if (!added) {
            listener.onError(WebRtcException("Failed to add remote ICE candidate"))
        }
    }

    private fun registerDataChannelObserver(channel: DataChannel) {
        channel.registerObserver(
            object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) = Unit

                override fun onStateChange() {
                    updateDataChannelState(channel.state().toWebRtcDataChannelState())
                }

                override fun onMessage(buffer: DataChannel.Buffer) {
                    if (closed) return
                    if (buffer.binary) {
                        listener.onProtocolError(
                            ProtocolException.MalformedMessage(
                                "Binary control messages are not supported",
                            ),
                        )
                        return
                    }
                    val text = buffer.readUtf8Text()
                    try {
                        val envelope = controlCodec.decode(text)
                        listener.onControlMessage(envelope.payload)
                    } catch (error: ProtocolException) {
                        listener.onProtocolError(error)
                    }
                }
            },
        )
    }

    private fun preferH264(transceiver: RtpTransceiver) {
        val codecs = runCatching { webRtcCore.videoSenderCodecCapabilities() }.getOrNull().orEmpty()
        if (codecs.isEmpty()) return
        val sorted = codecs.sortedByDescending { codec ->
            codec.name?.contains("H264", ignoreCase = true) == true ||
                    codec.mimeType?.contains("H264", ignoreCase = true) == true
        }
        runCatching { transceiver.setCodecPreferences(sorted) }
    }

    private fun reportError(prefix: String, error: String) {
        if (!closed) {
            listener.onError(WebRtcException("$prefix: $error"))
        }
    }

    private fun updateConnectionState(state: WebRtcConnectionState) {
        if (_connectionState.value != state) {
            _connectionState.value = state
            listener.onConnectionStateChanged(state)
        }
    }

    private fun updateDataChannelState(state: WebRtcDataChannelState) {
        if (_dataChannelState.value != state) {
            _dataChannelState.value = state
            listener.onDataChannelStateChanged(state)
        }
    }
}
