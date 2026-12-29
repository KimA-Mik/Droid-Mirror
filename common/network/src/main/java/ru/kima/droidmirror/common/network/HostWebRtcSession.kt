package ru.kima.droidmirror.common.network

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Display
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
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
import ru.kima.droidmirror.common.protocol.ScreenLockState
import ru.kima.droidmirror.common.protocol.SignalingMessage
import ru.kima.droidmirror.common.protocol.VideoStreamDimensions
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
    private val encoderRateOwner = Any()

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

    private val mainHandler = Handler(Looper.getMainLooper())
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var screenLockReceiver: BroadcastReceiver? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var densityDpi = 0
    private var screenLocked = false
    private var projectionStopped = false
    private var viewerScreenLocked = false

    private val pendingRemoteCandidates = ArrayDeque<org.webrtc.IceCandidate>()

    private val mediaProjectionCallback = object : MediaProjection.Callback() {
        override fun onCapturedContentResize(width: Int, height: Int) {
            scheduleCaptureFormatRefresh(width, height)
        }

        override fun onStop() {
            handleProjectionStopped()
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
            val encodingProfile = videoEncodingProfile(videoConfig)
            webRtcCore.setEncoderRateLimits(encoderRateOwner, encodingProfile)

            val connection = webRtcCore.createPeerConnection(peerConnectionObserver)
            synchronized(lock) { peerConnection = connection }

            val capturer =
                ScreenCapturerAndroid(mediaProjectionPermissionData, mediaProjectionCallback)
            synchronized(lock) { screenCapturer = capturer }

            val helper = webRtcCore.createSurfaceTextureHelper("DroidMirrorScreenCapture")
            synchronized(lock) { surfaceTextureHelper = helper }

            val appContext = webRtcCore.applicationContext
            val initialDensityDpi = appContext.resources.displayMetrics.densityDpi
            val initialCaptureSize = currentCaptureSize()
            synchronized(lock) {
                densityDpi = initialDensityDpi
                captureWidth = initialCaptureSize.first
                captureHeight = initialCaptureSize.second
            }

            val source = webRtcCore.createVideoSource(isScreencast = true)
            synchronized(lock) { videoSource = source }
            source.setIsScreencast(true)
            source.adaptOutputFormat(
                initialCaptureSize.first,
                initialCaptureSize.second,
                videoConfig.fps,
            )

            capturer.initialize(helper, appContext, source.capturerObserver)

            val track = webRtcCore.createVideoTrack("screen-video", source)
            synchronized(lock) { videoTrack = track }

            val transceiver = connection.addTransceiver(
                track,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY),
            )
            preferH264(transceiver)
            configureVideoEncoding(connection, transceiver)

            val channel = connection.createDataChannel(
                CONTROL_DATA_CHANNEL_LABEL,
                DataChannel.Init().apply { ordered = true },
            )
            synchronized(lock) { dataChannel = channel }
            registerDataChannelObserver(channel)
            updateDataChannelState(channel.state().toWebRtcDataChannelState())

            capturer.startCapture(
                initialCaptureSize.first,
                initialCaptureSize.second,
                initialDensityDpi,
            )
            registerDisplayListener()
            registerScreenLockReceiver()

            createOffer(connection, transceiver)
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
        val displayRegistration: Pair<DisplayManager, DisplayManager.DisplayListener>?
        val lockReceiver: BroadcastReceiver?

        synchronized(lock) {
            if (closed) return
            closed = true
            connection = peerConnection.also { peerConnection = null }
            capturer = screenCapturer.also { screenCapturer = null }
            helper = surfaceTextureHelper.also { surfaceTextureHelper = null }
            source = videoSource.also { videoSource = null }
            track = videoTrack.also { videoTrack = null }
            channel = dataChannel.also { dataChannel = null }
            val manager = displayManager.also { displayManager = null }
            val listener = displayListener.also { displayListener = null }
            displayRegistration = if (manager != null && listener != null) {
                manager to listener
            } else {
                null
            }
            lockReceiver = screenLockReceiver.also { screenLockReceiver = null }
            pendingRemoteCandidates.clear()
        }

        webRtcCore.setEncoderRateLimits(encoderRateOwner, null)
        displayRegistration?.let { (manager, listener) ->
            runCatching { manager.unregisterDisplayListener(listener) }
        }
        if (lockReceiver != null) {
            runCatching { webRtcCore.applicationContext.unregisterReceiver(lockReceiver) }
        }
        mainHandler.removeCallbacksAndMessages(null)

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

    private fun registerDisplayListener() {
        val manager = runCatching {
            webRtcCore.applicationContext.getSystemService(DisplayManager::class.java)
        }.getOrNull() ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    scheduleCaptureFormatRefresh()
                }
            }
        }
        val accepted = synchronized(lock) {
            if (closed) {
                false
            } else {
                displayManager = manager
                displayListener = listener
                true
            }
        }
        if (!accepted) return
        runCatching { manager.registerDisplayListener(listener, mainHandler) }
    }

    private fun scheduleCaptureFormatRefresh(
        capturedWidth: Int = 0,
        capturedHeight: Int = 0,
    ) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshCaptureFormat(capturedWidth, capturedHeight)
        } else {
            mainHandler.post { refreshCaptureFormat(capturedWidth, capturedHeight) }
        }
    }

    /**
     * Starts screen capture again after the system stopped the previous MediaProjection when the
     * screen was locked. The WebRTC connection, video track and control channel stay alive.
     */
    fun restartCapture(permissionData: Intent): Boolean {
        val helper: SurfaceTextureHelper
        val source: VideoSource
        val context: Context
        val width: Int
        val height: Int
        val dpi: Int
        val previousCapturer: ScreenCapturerAndroid?
        synchronized(lock) {
            if (closed || !started) return false
            helper = surfaceTextureHelper ?: return false
            source = videoSource ?: return false
            context = webRtcCore.applicationContext
            width = captureWidth
            height = captureHeight
            dpi = densityDpi
            if (width <= 0 || height <= 0) return false
            previousCapturer = screenCapturer
        }

        if (previousCapturer != null) {
            runCatching { previousCapturer.stopCapture() }
            runCatching { previousCapturer.dispose() }
        }

        val newCapturer = ScreenCapturerAndroid(permissionData, mediaProjectionCallback)
        try {
            newCapturer.initialize(helper, context, source.capturerObserver)
            synchronized(lock) {
                if (closed) {
                    runCatching { newCapturer.dispose() }
                    return false
                }
                screenCapturer = newCapturer
            }
            newCapturer.startCapture(width, height, dpi)
            runCatching { source.adaptOutputFormat(width, height, videoConfig.fps) }
            synchronized(lock) {
                if (closed) return false
                projectionStopped = false
            }
            updateViewerScreenLockState()
            sendCurrentVideoDimensions()
            return true
        } catch (_: Throwable) {
            synchronized(lock) {
                if (screenCapturer === newCapturer) {
                    screenCapturer = null
                }
            }
            runCatching { newCapturer.stopCapture() }
            runCatching { newCapturer.dispose() }
            return false
        }
    }

    private fun registerScreenLockReceiver() {
        val context = webRtcCore.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF,
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_USER_PRESENT,
                        -> scheduleScreenLockRefresh()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        val accepted = synchronized(lock) {
            if (closed) {
                false
            } else {
                screenLockReceiver = receiver
                true
            }
        }
        if (!accepted) return
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }.isSuccess
        if (!registered) {
            synchronized(lock) {
                if (screenLockReceiver === receiver) {
                    screenLockReceiver = null
                }
            }
        }
        scheduleScreenLockRefresh()
    }

    private fun scheduleScreenLockRefresh() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshScreenLockState()
        } else {
            mainHandler.post { refreshScreenLockState() }
        }
    }

    private fun refreshScreenLockState() {
        val locked = isScreenLocked()
        synchronized(lock) {
            if (closed) return
            screenLocked = locked
        }
        updateViewerScreenLockState()
    }

    private fun isScreenLocked(): Boolean {
        val context = webRtcCore.applicationContext
        val interactive = runCatching {
            context.getSystemService(PowerManager::class.java)?.isInteractive
        }.getOrNull() ?: true
        return !interactive || runCatching {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked
        }.getOrNull() ?: false
    }

    private fun updateViewerScreenLockState() {
        val lockedForViewer: Boolean
        val changed: Boolean
        synchronized(lock) {
            if (closed) return
            lockedForViewer = screenLocked || projectionStopped
            changed = viewerScreenLocked != lockedForViewer
            viewerScreenLocked = lockedForViewer
        }
        if (changed) {
            sendControl(ScreenLockState(locked = lockedForViewer))
        }
    }

    private fun sendCurrentScreenState() {
        val locked = synchronized(lock) {
            if (closed) return
            viewerScreenLocked
        }
        sendControl(ScreenLockState(locked = locked))
    }

    private fun handleProjectionStopped() {
        val lockedAtStop = isScreenLocked() || synchronized(lock) { screenLocked }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            handleProjectionStoppedOnMain(lockedAtStop)
        } else {
            mainHandler.post { handleProjectionStoppedOnMain(lockedAtStop) }
        }
    }

    private fun handleProjectionStoppedOnMain(lockedAtStop: Boolean) {
        if (closed) return
        if (!lockedAtStop) {
            updateConnectionState(WebRtcConnectionState.DISCONNECTED)
            listener.onError(WebRtcException("MediaProjection was stopped"))
            return
        }
        val newlyStopped = synchronized(lock) {
            if (closed) return
            val wasStopped = projectionStopped
            projectionStopped = true
            screenLocked = true
            !wasStopped
        }
        updateViewerScreenLockState()
        if (newlyStopped) {
            listener.onCaptureRestartRequired()
        }
    }

    private fun refreshCaptureFormat(capturedWidth: Int = 0, capturedHeight: Int = 0) {
        val newSize = currentCaptureSize(capturedWidth, capturedHeight)
        val capturer: ScreenCapturerAndroid?
        val source: VideoSource?
        val dpi: Int
        synchronized(lock) {
            if (closed || !started) return
            if (newSize.first == captureWidth && newSize.second == captureHeight) return
            captureWidth = newSize.first
            captureHeight = newSize.second
            capturer = screenCapturer
            source = videoSource
            dpi = densityDpi
        }

        if (capturer != null) {
            runCatching {
                capturer.changeCaptureFormat(newSize.first, newSize.second, dpi)
            }
        }
        if (source != null) {
            // Match the video source aspect ratio to the actual fitted capture size so WebRTC
            // does not crop the screen content to the configured 16:9 / 9:16 box.
            runCatching {
                source.adaptOutputFormat(
                    newSize.first,
                    newSize.second,
                    videoConfig.fps,
                )
            }
        }
        sendCurrentVideoDimensions()
    }

    private fun currentCaptureSize(
        capturedWidth: Int = 0,
        capturedHeight: Int = 0,
    ): Pair<Int, Int> {
        if (capturedWidth > 0 && capturedHeight > 0) {
            return fitCaptureSize(capturedWidth, capturedHeight, videoConfig)
        }
        val context = webRtcCore.applicationContext
        var realWidth = 0
        var realHeight = 0
        val display = runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
        if (display != null) {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            runCatching { display.getRealMetrics(metrics) }
            realWidth = metrics.widthPixels
            realHeight = metrics.heightPixels
        }
        if (realWidth <= 0 || realHeight <= 0) {
            val metrics = context.resources.displayMetrics
            realWidth = metrics.widthPixels
            realHeight = metrics.heightPixels
        }
        return fitCaptureSize(realWidth, realHeight, videoConfig)
    }

    private fun sendCurrentVideoDimensions() {
        val width: Int
        val height: Int
        synchronized(lock) {
            if (closed) return
            width = captureWidth
            height = captureHeight
        }
        if (width <= 0 || height <= 0) return
        sendControl(VideoStreamDimensions(width = width, height = height))
    }

    private fun createOffer(connection: PeerConnection, transceiver: RtpTransceiver) {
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
                                        configureVideoEncoding(connection, transceiver)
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

    private fun configureVideoEncoding(
        connection: PeerConnection,
        transceiver: RtpTransceiver,
    ) {
        val profile = videoEncodingProfile(videoConfig)
        val sender = transceiver.sender
        val parameters = runCatching { sender.parameters }.getOrNull()
        if (parameters != null) {
            parameters.degradationPreference =
                RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
            parameters.encodings.forEach { encoding ->
                encoding.minBitrateBps = profile.minBitrateBps
                encoding.maxBitrateBps = profile.maxBitrateBps
                encoding.maxFramerate = profile.maxFramerate
            }
            runCatching { sender.setParameters(parameters) }
        }
        runCatching {
            connection.setBitrate(
                profile.minBitrateBps,
                profile.maxBitrateBps,
                profile.startBitrateBps,
            )
        }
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
            if (state == WebRtcDataChannelState.OPEN) {
                sendCurrentScreenState()
                sendCurrentVideoDimensions()
            }
        }
    }
}
