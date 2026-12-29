package ru.kima.droidmirror.feature.viewer

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.SurfaceViewRenderer
import ru.kima.droidmirror.common.network.DiscoveredService
import ru.kima.droidmirror.common.network.NsdDiscoveryState
import ru.kima.droidmirror.common.network.NsdServiceDiscovery
import ru.kima.droidmirror.common.network.SignalingClient
import ru.kima.droidmirror.common.network.SignalingClientState
import ru.kima.droidmirror.common.network.ViewerWebRtcSession
import ru.kima.droidmirror.common.network.WebRtcConnectionState
import ru.kima.droidmirror.common.network.WebRtcCore
import ru.kima.droidmirror.common.network.WebRtcDataChannelState
import ru.kima.droidmirror.common.network.WebRtcSessionListener
import ru.kima.droidmirror.common.protocol.AuthFailureReason
import ru.kima.droidmirror.common.protocol.AuthMethod
import ru.kima.droidmirror.common.protocol.AuthRequest
import ru.kima.droidmirror.common.protocol.AuthResponse
import ru.kima.droidmirror.common.protocol.AuthResult
import ru.kima.droidmirror.common.protocol.ControlCodec
import ru.kima.droidmirror.common.protocol.ControlMessage
import ru.kima.droidmirror.common.protocol.ControlPing
import ru.kima.droidmirror.common.protocol.ControlPong
import ru.kima.droidmirror.common.protocol.Disconnect
import ru.kima.droidmirror.common.protocol.DisconnectReason
import ru.kima.droidmirror.common.protocol.Hello
import ru.kima.droidmirror.common.protocol.IceCandidate
import ru.kima.droidmirror.common.protocol.Offer
import ru.kima.droidmirror.common.protocol.PeerRole
import ru.kima.droidmirror.common.protocol.ProtocolCodec
import ru.kima.droidmirror.common.protocol.ProtocolException
import ru.kima.droidmirror.common.protocol.ScreenLockState
import ru.kima.droidmirror.common.protocol.SignalingError
import ru.kima.droidmirror.common.protocol.SignalingErrorCode
import ru.kima.droidmirror.common.protocol.SignalingMessage
import ru.kima.droidmirror.common.protocol.SignalingPing
import ru.kima.droidmirror.common.protocol.SignalingPong
import ru.kima.droidmirror.common.protocol.VideoStreamDimensions
import ru.kima.droidmirror.data.config.AppConfigRepository
import ru.kima.droidmirror.data.database.PairedDeviceEntity
import ru.kima.droidmirror.data.database.PairedDeviceRepository
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App-scoped viewer coordinator.
 *
 * Owns the signaling client, discovery, pairing/auth handshake, WebRTC viewer session and
 * latency probing. UI observes [state].
 */
@Singleton
class ViewerController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val configRepository: AppConfigRepository,
    private val pairedDeviceRepository: PairedDeviceRepository,
    private val protocolCodec: ProtocolCodec,
    private val controlCodec: ControlCodec,
    private val webRtcCore: WebRtcCore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val attemptSequence = AtomicLong(0L)
    private val pingSequence = AtomicLong(0L)
    private val outgoingSignals = Channel<OutgoingSignal>(Channel.UNLIMITED)

    private val _state = MutableStateFlow(ViewerUiState())
    val state: StateFlow<ViewerUiState> = _state.asStateFlow()

    private var attempt: ViewerAttempt? = null
    private var discovery: NsdServiceDiscovery? = null
    private var discoveryJob: Job? = null
    private var attachedRenderer: SurfaceViewRenderer? = null

    val eglBaseContext = webRtcCore.eglBaseContext

    init {
        scope.launch {
            pairedDeviceRepository.observeAll()
                .catch { cause ->
                    _state.update { current ->
                        current.copy(error = current.error ?: ViewerError.STORAGE_ERROR)
                    }
                }
                .collect { devices ->
                    _state.update { it.copy(pairedDevices = devices) }
                }
        }
        scope.launch {
            for (outgoing in outgoingSignals) {
                if (!isCurrent(outgoing.attempt)) continue
                try {
                    outgoing.attempt.client.send(outgoing.message)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    if (!isRtcConnected(outgoing.attempt)) {
                        terminateAttempt(outgoing.attempt, ViewerError.CONNECTION_LOST)
                    }
                }
            }
        }
    }

    fun startDiscovery() {
        scope.launch {
            if (synchronized(lock) { discovery != null }) return@launch

            val nsd = try {
                NsdServiceDiscovery(context)
            } catch (_: Throwable) {
                _state.update {
                    it.copy(
                        isDiscovering = false,
                        error = it.error ?: ViewerError.DISCOVERY_FAILED,
                    )
                }
                return@launch
            }

            val accepted = synchronized(lock) {
                if (discovery != null) {
                    false
                } else {
                    discovery = nsd
                    true
                }
            }
            if (!accepted) return@launch

            _state.update { it.copy(isDiscovering = true, discoveredHosts = emptyList()) }
            discoveryJob = scope.launch {
                launch {
                    nsd.services.collect { services ->
                        _state.update { it.copy(discoveredHosts = services) }
                    }
                }
                launch {
                    nsd.state.collect { nsdState ->
                        _state.update { current ->
                            when (nsdState) {
                                NsdDiscoveryState.Discovering -> current.copy(isDiscovering = true)
                                NsdDiscoveryState.Stopped -> current.copy(isDiscovering = false)
                                is NsdDiscoveryState.Failed -> current.copy(
                                    isDiscovering = false,
                                    error = current.error ?: ViewerError.DISCOVERY_FAILED,
                                )
                            }
                        }
                    }
                }
            }
            try {
                nsd.start()
            } catch (_: Throwable) {
                _state.update {
                    it.copy(
                        isDiscovering = false,
                        error = it.error ?: ViewerError.DISCOVERY_FAILED,
                    )
                }
            }
        }
    }

    fun stopDiscovery() {
        scope.launch {
            val nsd = synchronized(lock) {
                discovery.also { discovery = null }
            } ?: return@launch
            discoveryJob?.cancel()
            discoveryJob = null
            runCatching { nsd.stop() }
            _state.update {
                it.copy(discoveredHosts = emptyList(), isDiscovering = false)
            }
        }
    }

    fun connectToHost(host: String, port: Int) {
        val normalizedHost = host.trim()
        if (normalizedHost.isEmpty() || port !in 1..65535) {
            _state.update { it.copy(error = ViewerError.INVALID_ADDRESS) }
            return
        }
        scope.launch { connectInternal(normalizedHost, port) }
    }

    fun connectToService(service: DiscoveredService) {
        connectToHost(service.host, service.port)
    }

    fun connectToPairedDevice(device: PairedDeviceEntity) {
        val host = device.lastHostAddress
        val port = device.lastHostPort
        if (host.isNullOrBlank() || port == null || port !in 1..65535) {
            _state.update { it.copy(error = ViewerError.PAIRED_DEVICE_ADDRESS_MISSING) }
            return
        }
        connectToHost(host, port)
    }

    fun submitPin(sessionId: String, pin: String) {
        val cleaned = pin.trim()
        if (cleaned.isEmpty()) return
        scope.launch {
            val currentAttempt = synchronized(lock) { attempt } ?: return@launch
            val pending = synchronized(lock) {
                if (attempt === currentAttempt) currentAttempt.pendingAuth else null
            } ?: return@launch
            if (pending.sessionId != sessionId) return@launch

            val prompt = _state.value.authPrompt
            if (prompt == null || prompt.isSubmitting) return@launch
            _state.update {
                it.copy(authPrompt = prompt.copy(isSubmitting = true, error = null))
            }
            try {
                currentAttempt.client.send(
                    AuthResponse(
                        sessionId = sessionId,
                        method = AuthMethod.PIN,
                        pin = cleaned,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                terminateAttempt(currentAttempt, ViewerError.CONNECTION_FAILED)
            }
        }
    }

    fun disconnect() {
        scope.launch {
            val currentAttempt = synchronized(lock) { attempt }
            if (currentAttempt == null) {
                _state.update {
                    it.copy(
                        phase = ViewerConnectionPhase.IDLE,
                        connectionHost = null,
                        connectionPort = null,
                        authPrompt = null,
                        activeStream = null,
                    )
                }
                return@launch
            }
            runCatching {
                currentAttempt.client.send(
                    Disconnect(
                        reason = DisconnectReason.USER_REQUESTED,
                        message = "Viewer disconnected",
                    ),
                )
            }
            terminateAttempt(currentAttempt, error = null)
        }
    }

    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    fun sendControl(message: ControlMessage): Boolean {
        val session = synchronized(lock) {
            if (attempt?.closing == false) attempt?.rtcSession else null
        } ?: return false
        return session.sendControl(message)
    }

    fun attachRenderer(renderer: SurfaceViewRenderer) {
        val session = synchronized(lock) {
            attachedRenderer = renderer
            attempt?.rtcSession
        }
        session?.attachRenderer(renderer)
    }

    fun detachRenderer(renderer: SurfaceViewRenderer) {
        val session = synchronized(lock) {
            if (attachedRenderer === renderer) {
                attachedRenderer = null
            }
            attempt?.rtcSession
        }
        session?.detachRenderer(renderer)
    }

    fun updateVideoDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val currentAttempt = synchronized(lock) {
            if (attempt?.closing == false) attempt else null
        } ?: return
        updateActiveStream(currentAttempt) {
            if (it.videoWidth == width && it.videoHeight == height) {
                it
            } else {
                it.copy(videoWidth = width, videoHeight = height)
            }
        }
    }

    private suspend fun connectInternal(host: String, port: Int) {
        val previous = synchronized(lock) { attempt }
        if (previous != null) {
            terminateAttempt(previous, error = null)
        }

        val config = try {
            configRepository.ensureDeviceId()
            configRepository.getConfig()
        } catch (_: Throwable) {
            _state.update {
                it.copy(
                    phase = ViewerConnectionPhase.IDLE,
                    error = ViewerError.CONFIG_FAILED,
                )
            }
            return
        }

        val client = SignalingClient(protocolCodec)
        val newAttempt = ViewerAttempt(
            id = attemptSequence.incrementAndGet(),
            targetHost = host,
            targetPort = port,
            client = client,
        )
        val accepted = synchronized(lock) {
            if (attempt != null) {
                false
            } else {
                attempt = newAttempt
                true
            }
        }
        if (!accepted) {
            client.close()
            return
        }

        _state.update {
            it.copy(
                phase = ViewerConnectionPhase.CONNECTING,
                connectionHost = host,
                connectionPort = port,
                authPrompt = null,
                activeStream = null,
                error = null,
            )
        }

        newAttempt.incomingJob = scope.launch {
            client.incoming.collect { envelope ->
                handleIncomingMessage(newAttempt, envelope.payload)
            }
        }
        newAttempt.errorJob = scope.launch {
            client.protocolErrors.collect { _ ->
                terminateAttempt(newAttempt, ViewerError.PROTOCOL_ERROR)
            }
        }

        try {
            client.connect(host, port)
            if (!isCurrent(newAttempt)) return
            newAttempt.signalingStateJob = scope.launch {
                client.state.collect { state ->
                    if (state is SignalingClientState.Failed ||
                        state is SignalingClientState.Disconnected
                    ) {
                        if (!isRtcConnected(newAttempt)) {
                            terminateAttempt(newAttempt, ViewerError.CONNECTION_LOST)
                        }
                    }
                }
            }
            client.send(
                Hello(
                    deviceId = config.deviceId,
                    deviceName = config.deviceName,
                    role = PeerRole.VIEWER,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            terminateAttempt(newAttempt, ViewerError.CONNECTION_FAILED)
        }
    }

    private suspend fun handleIncomingMessage(
        attempt: ViewerAttempt,
        message: SignalingMessage,
    ) {
        if (!isCurrent(attempt)) return
        when (message) {
            is AuthRequest -> handleAuthRequest(attempt, message)
            is AuthResult -> handleAuthResult(attempt, message)
            is Offer -> routeSignal(attempt, message)
            is IceCandidate -> routeSignal(attempt, message)
            is Disconnect -> handleHostDisconnect(attempt, message)
            is SignalingPing -> {
                runCatching {
                    attempt.client.send(
                        SignalingPong(id = message.id, timestampMs = message.timestampMs),
                    )
                }
            }

            is SignalingPong -> Unit
            is SignalingError -> handleSignalingError(attempt, message)
            else -> Unit
        }
    }

    private suspend fun handleAuthRequest(attempt: ViewerAttempt, request: AuthRequest) {
        val pending = PendingAuth(
            sessionId = request.sessionId,
            hostDeviceId = request.hostDeviceId,
            hostDeviceName = request.hostDeviceName,
        )
        val accepted = synchronized(lock) {
            if (attempt !== this.attempt) {
                false
            } else {
                attempt.pendingAuth = pending
                attempt.hostDeviceId = request.hostDeviceId
                attempt.hostDeviceName = request.hostDeviceName
                true
            }
        }
        if (!accepted) return

        val paired = runCatching {
            pairedDeviceRepository.getByDeviceId(request.hostDeviceId)
        }.getOrNull()

        if (paired != null && paired.pairedToken.isNotBlank()) {
            _state.update {
                it.copy(
                    phase = ViewerConnectionPhase.AUTHENTICATING,
                    authPrompt = null,
                    connectionHost = attempt.targetHost,
                    connectionPort = attempt.targetPort,
                )
            }
            try {
                attempt.client.send(
                    AuthResponse(
                        sessionId = request.sessionId,
                        method = AuthMethod.PAIRED_TOKEN,
                        pairedToken = paired.pairedToken,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                terminateAttempt(attempt, ViewerError.CONNECTION_FAILED)
            }
        } else {
            _state.update {
                it.copy(
                    phase = ViewerConnectionPhase.AUTHENTICATING,
                    authPrompt = AuthPrompt(
                        sessionId = request.sessionId,
                        hostDeviceId = request.hostDeviceId,
                        hostDeviceName = request.hostDeviceName,
                    ),
                    connectionHost = attempt.targetHost,
                    connectionPort = attempt.targetPort,
                )
            }
        }
    }

    private suspend fun handleAuthResult(attempt: ViewerAttempt, result: AuthResult) {
        val pending = synchronized(lock) {
            if (attempt === this.attempt) attempt.pendingAuth else null
        } ?: return
        if (result.sessionId != pending.sessionId) return

        if (!result.success) {
            when (result.failureReason) {
                AuthFailureReason.INVALID_PIN -> {
                    _state.update { current ->
                        current.copy(
                            authPrompt = current.authPrompt?.copy(
                                isSubmitting = false,
                                error = AuthFailureReason.INVALID_PIN,
                            ),
                        )
                    }
                }

                AuthFailureReason.INVALID_TOKEN,
                AuthFailureReason.TOKEN_EXPIRED,
                AuthFailureReason.TOKEN_REVOKED,
                    -> {
                    runCatching { pairedDeviceRepository.delete(pending.hostDeviceId) }
                    terminateAttempt(attempt, ViewerError.INVALID_TOKEN)
                }

                AuthFailureReason.DENIED_BY_HOST ->
                    terminateAttempt(attempt, ViewerError.ACCESS_DENIED)

                AuthFailureReason.TOO_MANY_ATTEMPTS ->
                    terminateAttempt(attempt, ViewerError.TOO_MANY_ATTEMPTS)

                else -> terminateAttempt(attempt, ViewerError.AUTH_FAILED)
            }
            return
        }

        val token = result.pairedToken
            ?: runCatching { pairedDeviceRepository.getByDeviceId(pending.hostDeviceId) }
                .getOrNull()
                ?.pairedToken
        if (!token.isNullOrBlank()) {
            runCatching {
                pairedDeviceRepository.upsert(
                    PairedDeviceEntity(
                        deviceId = pending.hostDeviceId,
                        deviceName = pending.hostDeviceName,
                        pairedToken = token,
                        lastHostAddress = attempt.targetHost,
                        lastHostPort = attempt.targetPort,
                        lastConnectedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            }
        }

        val rtcSession = ViewerWebRtcSession(
            sessionId = pending.sessionId,
            webRtcCore = webRtcCore,
            controlCodec = controlCodec,
            listener = object : WebRtcSessionListener {
                override fun onLocalSignal(message: SignalingMessage) {
                    outgoingSignals.trySend(OutgoingSignal(attempt, message))
                }

                override fun onControlMessage(message: ControlMessage) {
                    scope.launch { handleControlMessage(attempt, message) }
                }

                override fun onConnectionStateChanged(state: WebRtcConnectionState) {
                    updateActiveStream(attempt) { it.copy(connectionState = state) }
                    if (state == WebRtcConnectionState.FAILED) {
                        scope.launch {
                            terminateAttempt(attempt, ViewerError.SESSION_FAILED)
                        }
                    }
                }

                override fun onDataChannelStateChanged(state: WebRtcDataChannelState) {
                    updateActiveStream(attempt) { it.copy(dataChannelState = state) }
                    when (state) {
                        WebRtcDataChannelState.OPEN -> startPingLoop(attempt)
                        WebRtcDataChannelState.CLOSING,
                        WebRtcDataChannelState.CLOSED,
                            -> stopPingLoop(attempt)

                        else -> Unit
                    }
                }

                override fun onProtocolError(error: ProtocolException) = Unit

                override fun onError(error: Throwable) {
                    scope.launch {
                        terminateAttempt(attempt, ViewerError.SESSION_FAILED)
                    }
                }
            },
        )

        val accepted = synchronized(lock) {
            if (attempt !== this.attempt) {
                false
            } else {
                attempt.pendingAuth = null
                attempt.rtcSession = rtcSession
                true
            }
        }
        if (!accepted) {
            runCatching { rtcSession.close() }
            return
        }

        _state.update {
            it.copy(
                phase = ViewerConnectionPhase.STREAMING,
                authPrompt = null,
                activeStream = ActiveViewerStream(
                    sessionId = pending.sessionId,
                    hostDeviceId = pending.hostDeviceId,
                    hostDeviceName = pending.hostDeviceName,
                    hostAddress = attempt.targetHost,
                    hostPort = attempt.targetPort,
                ),
                error = null,
            )
        }

        synchronized(lock) { attachedRenderer }?.let { renderer ->
            rtcSession.attachRenderer(renderer)
        }
        rtcSession.start()
    }

    private fun routeSignal(attempt: ViewerAttempt, message: SignalingMessage) {
        val session = synchronized(lock) {
            if (attempt === this.attempt) attempt.rtcSession else null
        } ?: return
        session.handleSignal(message)
    }

    private suspend fun handleHostDisconnect(attempt: ViewerAttempt, disconnect: Disconnect) {
        val error = when (disconnect.reason) {
            DisconnectReason.HOST_STOPPED,
            DisconnectReason.USER_REQUESTED,
            DisconnectReason.SESSION_ENDED,
                -> ViewerError.HOST_DISCONNECTED

            DisconnectReason.TIMEOUT,
            DisconnectReason.NETWORK_ERROR,
                -> ViewerError.CONNECTION_LOST

            DisconnectReason.AUTH_FAILED -> ViewerError.AUTH_FAILED
            DisconnectReason.PROTOCOL_ERROR -> ViewerError.PROTOCOL_ERROR
            else -> ViewerError.HOST_DISCONNECTED
        }
        terminateAttempt(attempt, error)
    }

    private suspend fun handleSignalingError(attempt: ViewerAttempt, error: SignalingError) {
        val mapped = when (error.code) {
            SignalingErrorCode.SESSION_BUSY -> ViewerError.HOST_BUSY
            SignalingErrorCode.AUTH_REQUIRED,
            SignalingErrorCode.AUTH_FAILED,
                -> ViewerError.AUTH_FAILED

            SignalingErrorCode.UNSUPPORTED_PROTOCOL_VERSION,
            SignalingErrorCode.INVALID_MESSAGE,
                -> ViewerError.PROTOCOL_ERROR

            else -> ViewerError.CONNECTION_LOST
        }
        terminateAttempt(attempt, mapped)
    }

    private fun updateActiveStream(
        attempt: ViewerAttempt,
        transform: (ActiveViewerStream) -> ActiveViewerStream,
    ) {
        if (!isCurrent(attempt)) return
        _state.update { current ->
            val active = current.activeStream ?: return@update current
            current.copy(activeStream = transform(active))
        }
    }

    private fun startPingLoop(attempt: ViewerAttempt) {
        val session = synchronized(lock) {
            if (attempt === this.attempt) attempt.rtcSession else null
        } ?: return
        if (attempt.pingJob?.isActive == true) return
        attempt.pingJob = scope.launch {
            while (isActive && isCurrent(attempt)) {
                val id = pingSequence.incrementAndGet()
                val sentAt = System.currentTimeMillis()
                session.sendControl(ControlPing(id = id, timestampMs = sentAt))
                delay(PING_INTERVAL_MS)
            }
        }
    }

    private fun stopPingLoop(attempt: ViewerAttempt) {
        attempt.pingJob?.cancel()
        attempt.pingJob = null
        if (isCurrent(attempt)) {
            _state.update { current ->
                current.copy(activeStream = current.activeStream?.copy(latencyMs = null))
            }
        }
    }

    private fun handleControlMessage(attempt: ViewerAttempt, message: ControlMessage) {
        val session = synchronized(lock) {
            if (attempt === this.attempt) attempt.rtcSession else null
        } ?: return
        when (message) {
            is ControlPong -> {
                val latency = (System.currentTimeMillis() - message.timestampMs)
                    .coerceAtLeast(0L)
                updateActiveStream(attempt) { it.copy(latencyMs = latency) }
            }

            is ControlPing -> {
                session.sendControl(
                    ControlPong(id = message.id, timestampMs = message.timestampMs),
                )
            }

            is VideoStreamDimensions -> {
                updateActiveStream(attempt) {
                    if (it.videoWidth == message.width && it.videoHeight == message.height) {
                        it
                    } else {
                        it.copy(videoWidth = message.width, videoHeight = message.height)
                    }
                }
            }

            is ScreenLockState -> {
                updateActiveStream(attempt) {
                    if (it.screenLocked == message.locked) {
                        it
                    } else {
                        it.copy(screenLocked = message.locked)
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun terminateAttempt(attempt: ViewerAttempt, error: ViewerError?) {
        val shouldClose = synchronized(lock) {
            if (this.attempt !== attempt || attempt.closing) {
                false
            } else {
                attempt.closing = true
                true
            }
        }
        if (!shouldClose) return

        attempt.pingJob?.cancel()
        attempt.pingJob = null
        attempt.incomingJob?.cancel()
        attempt.incomingJob = null
        attempt.errorJob?.cancel()
        attempt.errorJob = null
        attempt.signalingStateJob?.cancel()
        attempt.signalingStateJob = null

        val rtcSession = synchronized(lock) {
            attempt.rtcSession.also { attempt.rtcSession = null }
        }
        if (rtcSession != null) {
            runCatching { rtcSession.close() }
        }
        runCatching { attempt.client.close() }

        synchronized(lock) {
            if (this.attempt === attempt) {
                this.attempt = null
                _state.update { current ->
                    current.copy(
                        phase = ViewerConnectionPhase.IDLE,
                        connectionHost = null,
                        connectionPort = null,
                        authPrompt = null,
                        activeStream = null,
                        error = error,
                    )
                }
            }
        }
    }

    private fun isCurrent(attempt: ViewerAttempt): Boolean =
        synchronized(lock) { this.attempt === attempt }

    private fun isRtcConnected(attempt: ViewerAttempt): Boolean = synchronized(lock) {
        attempt.rtcSession?.connectionState?.value == WebRtcConnectionState.CONNECTED
    }

    private class ViewerAttempt(
        val id: Long,
        val targetHost: String,
        val targetPort: Int,
        val client: SignalingClient,
    ) {
        var incomingJob: Job? = null
        var errorJob: Job? = null
        var signalingStateJob: Job? = null
        var pingJob: Job? = null
        var rtcSession: ViewerWebRtcSession? = null
        var pendingAuth: PendingAuth? = null
        var hostDeviceId: String? = null
        var hostDeviceName: String? = null
        var closing: Boolean = false
    }

    private data class PendingAuth(
        val sessionId: String,
        val hostDeviceId: String,
        val hostDeviceName: String,
    )

    private data class OutgoingSignal(
        val attempt: ViewerAttempt,
        val message: SignalingMessage,
    )

    private companion object {
        const val PING_INTERVAL_MS = 2_000L
    }
}
