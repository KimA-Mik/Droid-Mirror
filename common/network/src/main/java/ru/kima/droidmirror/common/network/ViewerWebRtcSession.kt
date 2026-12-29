package ru.kima.droidmirror.common.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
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
 * Viewer-side WebRTC session.
 *
 * The caller must initialize the supplied [SurfaceViewRenderer] with
 * [WebRtcCore.eglBaseContext] before attaching it. Remote ICE candidates received before the
 * remote offer is applied are queued and flushed once the remote description is set.
 */
class ViewerWebRtcSession(
    private val sessionId: String,
    private val webRtcCore: WebRtcCore,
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
    private var dataChannel: DataChannel? = null
    private var remoteVideoTrack: VideoTrack? = null
    private var renderer: SurfaceViewRenderer? = null
    private var rendererAttached = false

    private val pendingRemoteCandidates = ArrayDeque<org.webrtc.IceCandidate>()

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

        override fun onAddStream(stream: MediaStream?) {
            val track = stream?.videoTracks?.firstOrNull() ?: return
            attachRemoteVideoTrack(track)
        }

        override fun onRemoveStream(stream: MediaStream?) = Unit

        override fun onDataChannel(channel: DataChannel?) {
            if (channel == null || closed) return
            synchronized(lock) { dataChannel = channel }
            registerDataChannelObserver(channel)
            updateDataChannelState(channel.state().toWebRtcDataChannelState())
        }

        override fun onRenegotiationNeeded() = Unit

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            updateConnectionState(newState.toWebRtcConnectionState())
        }

        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track() as? VideoTrack ?: return
            attachRemoteVideoTrack(track)
        }
    }

    fun start() {
        synchronized(lock) {
            check(!closed) { "ViewerWebRtcSession is closed" }
            if (started) return
            started = true
        }

        try {
            val connection = webRtcCore.createPeerConnection(peerConnectionObserver)
            synchronized(lock) { peerConnection = connection }
        } catch (cause: Throwable) {
            listener.onError(WebRtcException("Unable to start viewer WebRTC session", cause))
            close()
        }
    }

    fun attachRenderer(newRenderer: SurfaceViewRenderer) {
        var removedSinkFrom: Pair<VideoTrack, SurfaceViewRenderer>? = null
        synchronized(lock) {
            if (closed) return
            if (renderer === newRenderer) return

            val previousRenderer = renderer
            val previousTrack = remoteVideoTrack
            if (previousRenderer != null && rendererAttached && previousTrack != null) {
                removedSinkFrom = previousTrack to previousRenderer
            }
            renderer = newRenderer
            rendererAttached = false
            val track = remoteVideoTrack
            if (track != null) {
                track.addSink(newRenderer)
                rendererAttached = true
            }
        }
        removedSinkFrom?.let { (track, oldRenderer) ->
            runCatching { track.removeSink(oldRenderer) }
        }
    }

    fun detachRenderer(rendererToDetach: SurfaceViewRenderer? = null) {
        var removedSinkFrom: Pair<VideoTrack, SurfaceViewRenderer>? = null
        synchronized(lock) {
            val currentRenderer = renderer ?: return
            if (rendererToDetach != null && currentRenderer !== rendererToDetach) return
            if (rendererAttached) {
                val track = remoteVideoTrack
                if (track != null) {
                    removedSinkFrom = track to currentRenderer
                }
            }
            renderer = null
            rendererAttached = false
        }
        removedSinkFrom?.let { (track, oldRenderer) ->
            runCatching { track.removeSink(oldRenderer) }
        }
    }

    fun handleSignal(message: SignalingMessage) {
        if (closed) return

        when (message) {
            is Offer -> {
                if (message.sessionId != sessionId) return
                handleOffer(message)
            }

            is ProtocolIceCandidate -> {
                if (message.sessionId != sessionId) return
                addOrQueueRemoteCandidate(message.toWebRtcCandidate())
            }

            is Disconnect -> close()

            else -> listener.onError(
                WebRtcException("Unexpected signaling message for viewer session: $message"),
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
        var removedSinkFrom: Pair<VideoTrack, SurfaceViewRenderer>? = null
        val connection: PeerConnection?
        val channel: DataChannel?

        synchronized(lock) {
            if (closed) return
            closed = true
            if (rendererAttached) {
                val track = remoteVideoTrack
                val currentRenderer = renderer
                if (track != null && currentRenderer != null) {
                    removedSinkFrom = track to currentRenderer
                }
            }
            rendererAttached = false
            renderer = null
            remoteVideoTrack = null
            connection = peerConnection.also { peerConnection = null }
            channel = dataChannel.also { dataChannel = null }
            pendingRemoteCandidates.clear()
        }

        removedSinkFrom?.let { (track, oldRenderer) ->
            runCatching { track.removeSink(oldRenderer) }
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

        updateDataChannelState(WebRtcDataChannelState.CLOSED)
        updateConnectionState(WebRtcConnectionState.CLOSED)
    }

    private fun handleOffer(offer: Offer) {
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
                        createAnswer(connection)
                    }
                },
                onFailure = { error -> reportError("setRemoteDescription failed", error) },
            ) {},
            SessionDescription(SessionDescription.Type.OFFER, offer.sdp),
        )
    }

    private fun createAnswer(connection: PeerConnection) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        connection.createAnswer(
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
                                            Answer(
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
                onFailure = { error -> reportError("createAnswer failed", error) },
            ) {},
            constraints,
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

    private fun attachRemoteVideoTrack(track: VideoTrack) {
        var removedSinkFrom: Pair<VideoTrack, SurfaceViewRenderer>? = null
        synchronized(lock) {
            if (closed) return
            if (remoteVideoTrack === track) return

            val previousTrack = remoteVideoTrack
            val currentRenderer = renderer
            if (previousTrack != null && rendererAttached && currentRenderer != null) {
                removedSinkFrom = previousTrack to currentRenderer
            }
            remoteVideoTrack = track
            rendererAttached = false
            if (currentRenderer != null) {
                track.addSink(currentRenderer)
                rendererAttached = true
            }
        }
        removedSinkFrom?.let { (oldTrack, oldRenderer) ->
            runCatching { oldTrack.removeSink(oldRenderer) }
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
