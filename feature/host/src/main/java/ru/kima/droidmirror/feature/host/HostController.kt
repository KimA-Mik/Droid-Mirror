package ru.kima.droidmirror.feature.host

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.kima.droidmirror.common.network.DroidMirrorNsd
import ru.kima.droidmirror.common.network.HostWebRtcSession
import ru.kima.droidmirror.common.network.LocalNetworkAddresses
import ru.kima.droidmirror.common.network.NsdServiceRegistrar
import ru.kima.droidmirror.common.network.SignalingServer
import ru.kima.droidmirror.common.network.SignalingServerEvent
import ru.kima.droidmirror.common.network.VideoCaptureConfig
import ru.kima.droidmirror.common.network.WebRtcConnectionState
import ru.kima.droidmirror.common.network.WebRtcCore
import ru.kima.droidmirror.common.network.WebRtcDataChannelState
import ru.kima.droidmirror.common.network.WebRtcSessionListener
import ru.kima.droidmirror.common.protocol.Answer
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
import ru.kima.droidmirror.common.protocol.PeerRole
import ru.kima.droidmirror.common.protocol.ProtocolCodec
import ru.kima.droidmirror.common.protocol.ProtocolVersion
import ru.kima.droidmirror.common.protocol.SignalingError
import ru.kima.droidmirror.common.protocol.SignalingErrorCode
import ru.kima.droidmirror.common.protocol.SignalingMessage
import ru.kima.droidmirror.common.protocol.SignalingPing
import ru.kima.droidmirror.common.protocol.SignalingPong
import ru.kima.droidmirror.data.config.AppConfig
import ru.kima.droidmirror.data.config.AppConfigRepository
import ru.kima.droidmirror.data.database.PairedDeviceEntity
import ru.kima.droidmirror.data.database.PairedDeviceRepository
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App-scoped host coordinator.
 *
 * Owns the signaling server, NSD registration, pairing/authentication flow, WebRTC host session
 * and accessibility dispatch while hosting. UI state is exposed through [state].
 */
@Singleton
class HostController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val configRepository: AppConfigRepository,
    private val pairedDeviceRepository: PairedDeviceRepository,
    private val protocolCodec: ProtocolCodec,
    private val controlCodec: ControlCodec,
    private val webRtcCore: WebRtcCore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val outgoingSignals = Channel<OutgoingSignal>(Channel.UNLIMITED)

    private val _state = MutableStateFlow(HostUiState())
    val state: StateFlow<HostUiState> = _state.asStateFlow()

    private var runtime: HostingRuntime? = null

    init {
        scope.launch {
            for (outgoing in outgoingSignals) {
                val isCurrent = synchronized(lock) { runtime === outgoing.runtime }
                if (isCurrent) {
                    outgoing.runtime.server.send(outgoing.clientId, outgoing.message)
                }
            }
        }
    }

    fun startHosting(consentData: Intent) {
        scope.launch {
            if (synchronized(lock) { runtime != null }) return@launch

            val config = try {
                configRepository.ensureDeviceId()
                configRepository.getConfig()
            } catch (_: Throwable) {
                _state.value = _state.value.copy(
                    status = HostStatus.STOPPED,
                    error = HostError.CONFIG_FAILED,
                )
                return@launch
            }

            val newRuntime = HostingRuntime(
                config = config,
                pin = generatePin(),
                consentData = consentData,
                server = SignalingServer(
                    port = config.hostPort,
                    host = "0.0.0.0",
                    codec = protocolCodec,
                ),
            ).apply {
                localIpAddress = LocalNetworkAddresses.getPreferredLocalIpv4Address()
            }

            val accepted = synchronized(lock) {
                if (runtime != null) {
                    false
                } else {
                    runtime = newRuntime
                    publishStateLocked()
                    true
                }
            }
            if (!accepted) return@launch

            try {
                HostProjectionService.start(context)
            } catch (_: Throwable) {
                stopRuntime(newRuntime, error = HostError.PROJECTION_FAILED, stopService = false)
                return@launch
            }

            newRuntime.eventsJob = scope.launch {
                newRuntime.server.events.collect { event ->
                    handleServerEvent(newRuntime, event)
                }
            }

            try {
                newRuntime.server.start()
            } catch (_: Throwable) {
                stopRuntime(newRuntime, error = HostError.SERVER_START_FAILED, stopService = true)
                return@launch
            }

            try {
                val registrar = NsdServiceRegistrar(context)
                newRuntime.nsdRegistrar = registrar
                val serviceName = config.deviceName
                    .take(MAX_NSD_SERVICE_NAME_LENGTH)
                    .ifBlank { "Droid Mirror" }
                registrar.register(
                    serviceName = serviceName,
                    port = config.hostPort,
                    attributes = mapOf(
                        DroidMirrorNsd.ATTRIBUTE_DEVICE_ID to config.deviceId,
                        DroidMirrorNsd.ATTRIBUTE_DEVICE_NAME to config.deviceName,
                        DroidMirrorNsd.ATTRIBUTE_PROTOCOL_VERSION to
                                ProtocolVersion.CURRENT.value.toString(),
                    ),
                )
            } catch (_: Throwable) {
                synchronized(lock) {
                    if (runtime === newRuntime) {
                        newRuntime.error = HostError.NSD_REGISTRATION_FAILED
                    }
                }
            }

            synchronized(lock) {
                if (runtime === newRuntime && !newRuntime.stopping) {
                    newRuntime.status = HostStatus.RUNNING
                    newRuntime.localIpAddress =
                        LocalNetworkAddresses.getPreferredLocalIpv4Address()
                    publishStateLocked()
                }
            }
        }
    }

    fun restartProjection(consentData: Intent) {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime } ?: return@launch
            val activeSession = synchronized(lock) {
                if (runtime === currentRuntime) currentRuntime.active else null
            } ?: return@launch
            val restarted = activeSession.rtcSession.restartCapture(consentData)
            if (restarted) {
                synchronized(lock) {
                    if (runtime === currentRuntime) {
                        currentRuntime.needsProjectionConsent = false
                        publishStateLocked()
                    }
                }
            }
        }
    }

    fun stopHosting() {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime }
            if (currentRuntime == null) {
                _state.value = HostUiState(
                    status = HostStatus.STOPPED,
                    port = _state.value.port,
                )
                runCatching { HostProjectionService.stop(context) }
                return@launch
            }
            stopRuntime(currentRuntime, stopService = true)
        }
    }

    fun approveRequest(sessionId: String) {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime } ?: return@launch
            val pending = synchronized(lock) {
                if (currentRuntime.active != null) {
                    null
                } else {
                    currentRuntime.pending.remove(sessionId)
                }
            }
            if (pending == null) {
                synchronized(lock) { publishStateLocked() }
                return@launch
            }
            synchronized(lock) { publishStateLocked() }

            val pairedToken = generateToken()
            val saved = runCatching {
                pairedDeviceRepository.upsert(
                    PairedDeviceEntity(
                        deviceId = pending.deviceId,
                        deviceName = pending.deviceName,
                        pairedToken = pairedToken,
                        lastConnectedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            }
            if (saved.isFailure) {
                synchronized(lock) {
                    if (runtime === currentRuntime) {
                        currentRuntime.error = HostError.PAIRED_DEVICE_SAVE_FAILED
                        publishStateLocked()
                    }
                }
                currentRuntime.server.send(
                    pending.clientId,
                    AuthResult(
                        sessionId = pending.sessionId,
                        success = false,
                        failureReason = AuthFailureReason.OTHER,
                    ),
                )
                currentRuntime.server.disconnectClient(
                    pending.clientId,
                    DisconnectReason.AUTH_FAILED,
                    "Unable to save pairing",
                )
                synchronized(lock) {
                    removeClientLocked(currentRuntime, pending.clientId)
                    publishStateLocked()
                }
                return@launch
            }

            val sent = currentRuntime.server.send(
                pending.clientId,
                AuthResult(
                    sessionId = pending.sessionId,
                    success = true,
                    pairedToken = pairedToken,
                ),
            )
            if (!sent) {
                synchronized(lock) {
                    removeClientLocked(currentRuntime, pending.clientId)
                    publishStateLocked()
                }
                return@launch
            }

            val started = startActiveSession(
                runtime = currentRuntime,
                clientId = pending.clientId,
                sessionId = pending.sessionId,
                deviceId = pending.deviceId,
                deviceName = pending.deviceName,
            )
            if (!started) {
                currentRuntime.server.send(
                    pending.clientId,
                    SignalingError(
                        code = SignalingErrorCode.SESSION_BUSY,
                        message = "Host is already serving another viewer",
                        sessionId = pending.sessionId,
                        retryable = true,
                    ),
                )
                currentRuntime.server.disconnectClient(
                    pending.clientId,
                    DisconnectReason.OTHER,
                    "Host is busy",
                )
                synchronized(lock) {
                    removeClientLocked(currentRuntime, pending.clientId)
                    publishStateLocked()
                }
            }
        }
    }

    fun denyRequest(sessionId: String) {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime } ?: return@launch
            val pending = synchronized(lock) {
                currentRuntime.pending.remove(sessionId).also { publishStateLocked() }
            } ?: return@launch

            currentRuntime.server.send(
                pending.clientId,
                AuthResult(
                    sessionId = pending.sessionId,
                    success = false,
                    failureReason = AuthFailureReason.DENIED_BY_HOST,
                ),
            )
            currentRuntime.server.disconnectClient(
                pending.clientId,
                DisconnectReason.AUTH_FAILED,
                "Access denied by host",
            )
            synchronized(lock) {
                removeClientLocked(currentRuntime, pending.clientId)
                publishStateLocked()
            }
        }
    }

    fun disconnectActiveViewer() {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime } ?: return@launch
            val activeSessionId = synchronized(lock) { currentRuntime.active?.sessionId }
                ?: return@launch
            terminateActiveSession(
                runtime = currentRuntime,
                sessionId = activeSessionId,
                reason = DisconnectReason.USER_REQUESTED,
                message = "Disconnected by host",
            )
        }
    }

    fun clearError() {
        synchronized(lock) {
            val currentRuntime = runtime
            if (currentRuntime != null) {
                currentRuntime.error = null
                publishStateLocked()
            } else {
                _state.value = _state.value.copy(error = null)
            }
        }
    }

    fun onProjectionServiceStopRequested() {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime }
            if (currentRuntime != null) {
                stopRuntime(currentRuntime, stopService = false)
            } else {
                _state.value = HostUiState(
                    status = HostStatus.STOPPED,
                    port = _state.value.port,
                )
            }
        }
    }

    fun onProjectionServiceDestroyed() {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime } ?: return@launch
            stopRuntime(currentRuntime, stopService = false)
        }
    }

    fun onProjectionServiceFailed() {
        scope.launch {
            val currentRuntime = synchronized(lock) { runtime }
            if (currentRuntime != null) {
                stopRuntime(
                    currentRuntime,
                    error = HostError.PROJECTION_FAILED,
                    stopService = false,
                )
            } else {
                _state.value = _state.value.copy(
                    status = HostStatus.STOPPED,
                    error = HostError.PROJECTION_FAILED,
                )
            }
        }
    }

    private suspend fun stopRuntime(
        runtimeToStop: HostingRuntime,
        error: HostError? = null,
        stopService: Boolean,
    ) {
        val wasCurrent = synchronized(lock) {
            if (runtime !== runtimeToStop || runtimeToStop.stopping) {
                false
            } else {
                runtimeToStop.stopping = true
                runtimeToStop.status = HostStatus.STOPPING
                publishStateLocked()
                true
            }
        }
        if (!wasCurrent) return

        runtimeToStop.eventsJob?.cancel()
        runtimeToStop.eventsJob = null

        val pendingSnapshot = synchronized(lock) {
            runtimeToStop.pending.values.toList().also { runtimeToStop.pending.clear() }
        }
        pendingSnapshot.forEach { pending ->
            runtimeToStop.server.send(
                pending.clientId,
                AuthResult(
                    sessionId = pending.sessionId,
                    success = false,
                    failureReason = AuthFailureReason.DENIED_BY_HOST,
                ),
            )
        }

        val activeSnapshot = synchronized(lock) {
            runtimeToStop.active.also { runtimeToStop.active = null }
        }
        if (activeSnapshot != null) {
            runtimeToStop.server.disconnectClient(
                activeSnapshot.clientId,
                DisconnectReason.HOST_STOPPED,
                "Host stopped hosting",
            )
            runCatching { activeSnapshot.rtcSession.close() }
            RemoteControlAccessibilityService.cancelActiveGestures()
        }
        synchronized(lock) {
            runtimeToStop.clients.clear()
            runtimeToStop.pending.clear()
            publishStateLocked()
        }

        runCatching { runtimeToStop.server.stop() }
        runCatching { runtimeToStop.nsdRegistrar?.unregister() }

        synchronized(lock) {
            if (runtime === runtimeToStop) {
                runtime = null
                _state.value = HostUiState(
                    status = HostStatus.STOPPED,
                    port = runtimeToStop.config.hostPort,
                    error = error,
                )
            }
        }
        if (stopService) {
            runCatching { HostProjectionService.stop(context) }
        }
    }

    private fun startActiveSession(
        runtime: HostingRuntime,
        clientId: String,
        sessionId: String,
        deviceId: String,
        deviceName: String,
    ): Boolean {
        val rtcSession = HostWebRtcSession(
            sessionId = sessionId,
            webRtcCore = webRtcCore,
            mediaProjectionPermissionData = runtime.consentData,
            videoConfig = VideoCaptureConfig(
                width = runtime.config.videoConfig.width,
                height = runtime.config.videoConfig.height,
                fps = runtime.config.videoConfig.fps,
                bitrateKbps = runtime.config.videoConfig.bitrateKbps,
            ),
            controlCodec = controlCodec,
            listener = object : WebRtcSessionListener {
                override fun onLocalSignal(message: SignalingMessage) {
                    outgoingSignals.trySend(
                        OutgoingSignal(runtime, clientId, message),
                    )
                }

                override fun onControlMessage(message: ControlMessage) {
                    if (message is ControlPing) {
                        scope.launch { handleControlMessage(runtime, sessionId, message) }
                    } else {
                        handleControlMessage(runtime, sessionId, message)
                    }
                }

                override fun onConnectionStateChanged(state: WebRtcConnectionState) {
                    updateActiveSession(runtime, sessionId) { it.connectionState = state }
                    if (state == WebRtcConnectionState.FAILED ||
                        state == WebRtcConnectionState.CLOSED
                    ) {
                        scope.launch {
                            val isActive = synchronized(lock) {
                                runtime === this@HostController.runtime &&
                                        runtime.active?.sessionId == sessionId
                            }
                            if (isActive) {
                                terminateActiveSession(
                                    runtime = runtime,
                                    sessionId = sessionId,
                                    reason = DisconnectReason.NETWORK_ERROR,
                                    message = "WebRTC session ended",
                                )
                            }
                        }
                    }
                }

                override fun onDataChannelStateChanged(state: WebRtcDataChannelState) {
                    updateActiveSession(runtime, sessionId) { it.dataChannelState = state }
                }

                override fun onCaptureRestartRequired() {
                    scope.launch {
                        synchronized(lock) {
                            if (runtime === this@HostController.runtime &&
                                runtime.active?.sessionId == sessionId
                            ) {
                                runtime.needsProjectionConsent = true
                                publishStateLocked()
                            }
                        }
                    }
                }

                override fun onError(error: Throwable) {
                    scope.launch {
                        val isActive = synchronized(lock) {
                            runtime === this@HostController.runtime &&
                                    runtime.active?.sessionId == sessionId
                        }
                        if (isActive) {
                            terminateActiveSession(
                                runtime = runtime,
                                sessionId = sessionId,
                                reason = DisconnectReason.NETWORK_ERROR,
                                message = "WebRTC session error",
                            )
                        }
                    }
                }
            },
        )
        val activeSession = ActiveSession(
            sessionId = sessionId,
            clientId = clientId,
            deviceId = deviceId,
            deviceName = deviceName,
            rtcSession = rtcSession,
        )
        val accepted = synchronized(lock) {
            if (runtime !== this.runtime || runtime.active != null) {
                false
            } else {
                runtime.active = activeSession
                publishStateLocked()
                true
            }
        }
        if (!accepted) {
            runCatching { rtcSession.close() }
            return false
        }
        rtcSession.start()
        return true
    }

    private fun updateActiveSession(
        runtime: HostingRuntime,
        sessionId: String,
        block: (ActiveSession) -> Unit,
    ) {
        synchronized(lock) {
            if (runtime !== this.runtime) return
            val active = runtime.active ?: return
            if (active.sessionId != sessionId) return
            block(active)
            publishStateLocked()
        }
    }

    private suspend fun terminateActiveSession(
        runtime: HostingRuntime,
        sessionId: String,
        reason: DisconnectReason,
        message: String,
    ) {
        val active = synchronized(lock) {
            if (runtime !== this.runtime) return
            val current = runtime.active
            if (current != null && current.sessionId == sessionId) {
                runtime.active = null
                publishStateLocked()
                current
            } else {
                null
            }
        } ?: return

        runCatching { active.rtcSession.close() }
        RemoteControlAccessibilityService.cancelActiveGestures()
        runtime.server.disconnectClient(active.clientId, reason, message)
        synchronized(lock) {
            removeClientLocked(runtime, active.clientId)
            publishStateLocked()
        }
    }

    private suspend fun handleServerEvent(runtime: HostingRuntime, event: SignalingServerEvent) {
        if (!isCurrent(runtime)) return
        when (event) {
            is SignalingServerEvent.ClientConnected -> Unit
            is SignalingServerEvent.ProtocolError -> Unit
            is SignalingServerEvent.ClientDisconnected -> {
                handleClientDisconnected(runtime, event.clientId)
            }

            is SignalingServerEvent.MessageReceived -> {
                handleSignalingMessage(runtime, event.clientId, event.envelope.payload)
            }
        }
    }

    private suspend fun handleSignalingMessage(
        runtime: HostingRuntime,
        clientId: String,
        message: SignalingMessage,
    ) {
        if (!isCurrent(runtime)) return
        when (message) {
            is Hello -> handleHello(runtime, clientId, message)
            is AuthResponse -> handleAuthResponse(runtime, clientId, message)
            is Answer -> handleActiveSignal(runtime, clientId, message.sessionId) { session ->
                session.handleSignal(message)
            }

            is IceCandidate -> handleActiveSignal(runtime, clientId, message.sessionId) { session ->
                session.handleSignal(message)
            }

            is Disconnect -> handleViewerDisconnect(runtime, clientId)
            is SignalingPing -> {
                runtime.server.send(
                    clientId,
                    SignalingPong(id = message.id, timestampMs = message.timestampMs),
                )
            }

            else -> {
                runtime.server.send(
                    clientId,
                    SignalingError(
                        code = SignalingErrorCode.INVALID_MESSAGE,
                        message = "Unexpected signaling message: ${message::class.simpleName}",
                        sessionId = null,
                        retryable = false,
                    ),
                )
            }
        }
    }

    private suspend fun handleHello(runtime: HostingRuntime, clientId: String, hello: Hello) {
        if (hello.role != PeerRole.VIEWER) {
            runtime.server.send(
                clientId,
                SignalingError(
                    code = SignalingErrorCode.INVALID_MESSAGE,
                    message = "Only viewer connections are accepted by the host",
                ),
            )
            runtime.server.disconnectClient(
                clientId,
                DisconnectReason.PROTOCOL_ERROR,
                "Unsupported role",
            )
            return
        }
        if (hello.deviceId.isBlank()) {
            runtime.server.send(
                clientId,
                SignalingError(
                    code = SignalingErrorCode.INVALID_MESSAGE,
                    message = "Missing deviceId",
                ),
            )
            runtime.server.disconnectClient(
                clientId,
                DisconnectReason.PROTOCOL_ERROR,
                "Missing device id",
            )
            return
        }

        val busy = synchronized(lock) { runtime.active != null }
        if (busy) {
            runtime.server.send(
                clientId,
                SignalingError(
                    code = SignalingErrorCode.SESSION_BUSY,
                    message = "Host is already serving another viewer",
                    retryable = true,
                ),
            )
            runtime.server.disconnectClient(
                clientId,
                DisconnectReason.OTHER,
                "Host is busy",
            )
            return
        }

        val sessionId = UUID.randomUUID().toString()
        val name = hello.deviceName.ifBlank { "Android viewer" }
        val accepted = synchronized(lock) {
            if (runtime !== this.runtime) {
                false
            } else {
                runtime.clients[clientId] = ClientState(
                    clientId = clientId,
                    deviceId = hello.deviceId,
                    deviceName = name,
                    sessionId = sessionId,
                )
                true
            }
        }
        if (!accepted) return

        runtime.server.send(
            clientId,
            AuthRequest(
                sessionId = sessionId,
                hostDeviceId = runtime.config.deviceId,
                hostDeviceName = runtime.config.deviceName,
                requiresApproval = true,
            ),
        )
    }

    private suspend fun handleAuthResponse(
        runtime: HostingRuntime,
        clientId: String,
        response: AuthResponse,
    ) {
        val client = synchronized(lock) { runtime.clients[clientId] } ?: return
        if (response.sessionId != client.sessionId) {
            runtime.server.send(
                clientId,
                SignalingError(
                    code = SignalingErrorCode.SESSION_NOT_FOUND,
                    message = "Unknown session",
                    sessionId = response.sessionId,
                ),
            )
            return
        }

        when (response.method) {
            AuthMethod.PIN -> handlePinAuth(runtime, client, response)
            AuthMethod.PAIRED_TOKEN -> handlePairedTokenAuth(runtime, client, response)
        }
    }

    private suspend fun handlePinAuth(
        runtime: HostingRuntime,
        client: ClientState,
        response: AuthResponse,
    ) {
        val pin = response.pin?.trim().orEmpty()
        if (pin != runtime.pin) {
            val attempts = synchronized(lock) {
                client.failedPinAttempts += 1
                client.failedPinAttempts
            }
            if (attempts >= MAX_PIN_ATTEMPTS) {
                runtime.server.send(
                    client.clientId,
                    AuthResult(
                        sessionId = client.sessionId,
                        success = false,
                        failureReason = AuthFailureReason.TOO_MANY_ATTEMPTS,
                    ),
                )
                runtime.server.disconnectClient(
                    client.clientId,
                    DisconnectReason.AUTH_FAILED,
                    "Too many PIN attempts",
                )
                synchronized(lock) {
                    removeClientLocked(runtime, client.clientId)
                    publishStateLocked()
                }
            } else {
                runtime.server.send(
                    client.clientId,
                    AuthResult(
                        sessionId = client.sessionId,
                        success = false,
                        failureReason = AuthFailureReason.INVALID_PIN,
                    ),
                )
            }
            return
        }

        val pending = PendingViewerRequest(
            sessionId = client.sessionId,
            clientId = client.clientId,
            deviceId = client.deviceId,
            deviceName = client.deviceName,
            requestedAtEpochMs = System.currentTimeMillis(),
        )
        val accepted = synchronized(lock) {
            if (runtime !== this.runtime || runtime.active != null) {
                false
            } else {
                runtime.pending[pending.sessionId] = pending
                publishStateLocked()
                true
            }
        }
        if (!accepted) {
            runtime.server.send(
                client.clientId,
                AuthResult(
                    sessionId = client.sessionId,
                    success = false,
                    failureReason = AuthFailureReason.OTHER,
                ),
            )
            runtime.server.disconnectClient(
                client.clientId,
                DisconnectReason.OTHER,
                "Host is busy",
            )
            synchronized(lock) {
                removeClientLocked(runtime, client.clientId)
                publishStateLocked()
            }
        }
    }

    private suspend fun handlePairedTokenAuth(
        runtime: HostingRuntime,
        client: ClientState,
        response: AuthResponse,
    ) {
        val token = response.pairedToken?.trim().orEmpty()
        val paired = if (token.isNotEmpty()) {
            runCatching { pairedDeviceRepository.getByDeviceId(client.deviceId) }.getOrNull()
        } else {
            null
        }
        if (paired == null || paired.pairedToken != token) {
            runtime.server.send(
                client.clientId,
                AuthResult(
                    sessionId = client.sessionId,
                    success = false,
                    failureReason = AuthFailureReason.INVALID_TOKEN,
                ),
            )
            runtime.server.disconnectClient(
                client.clientId,
                DisconnectReason.AUTH_FAILED,
                "Invalid paired token",
            )
            synchronized(lock) {
                removeClientLocked(runtime, client.clientId)
                publishStateLocked()
            }
            return
        }

        val busy = synchronized(lock) { runtime.active != null }
        if (busy) {
            runtime.server.send(
                client.clientId,
                AuthResult(
                    sessionId = client.sessionId,
                    success = false,
                    failureReason = AuthFailureReason.OTHER,
                ),
            )
            runtime.server.disconnectClient(
                client.clientId,
                DisconnectReason.OTHER,
                "Host is busy",
            )
            synchronized(lock) {
                removeClientLocked(runtime, client.clientId)
                publishStateLocked()
            }
            return
        }

        runCatching {
            pairedDeviceRepository.upsert(
                paired.copy(lastConnectedAtEpochMs = System.currentTimeMillis()),
            )
        }
        val sent = runtime.server.send(
            client.clientId,
            AuthResult(
                sessionId = client.sessionId,
                success = true,
                pairedToken = token,
            ),
        )
        if (!sent) {
            synchronized(lock) {
                removeClientLocked(runtime, client.clientId)
                publishStateLocked()
            }
            return
        }
        val started = startActiveSession(
            runtime = runtime,
            clientId = client.clientId,
            sessionId = client.sessionId,
            deviceId = client.deviceId,
            deviceName = client.deviceName,
        )
        if (!started) {
            runtime.server.disconnectClient(
                client.clientId,
                DisconnectReason.OTHER,
                "Host is busy",
            )
            synchronized(lock) {
                removeClientLocked(runtime, client.clientId)
                publishStateLocked()
            }
        }
    }

    private suspend fun handleViewerDisconnect(runtime: HostingRuntime, clientId: String) {
        val active = synchronized(lock) {
            if (runtime === this.runtime && runtime.active?.clientId == clientId) {
                runtime.active.also { runtime.active = null }
            } else {
                null
            }
        }
        if (active != null) {
            runCatching { active.rtcSession.close() }
            RemoteControlAccessibilityService.cancelActiveGestures()
        }
        synchronized(lock) {
            removeClientLocked(runtime, clientId)
            publishStateLocked()
        }
        runtime.server.disconnectClient(
            clientId,
            DisconnectReason.USER_REQUESTED,
            "Viewer disconnected",
        )
    }

    private fun handleClientDisconnected(runtime: HostingRuntime, clientId: String) {
        val active = synchronized(lock) {
            val current = runtime.active
            if (runtime === this.runtime && current != null && current.clientId == clientId) {
                if (current.isEstablished()) {
                    // Signaling is only needed for negotiation. Keep an already connected media
                    // session alive through transient WebSocket drops, Wi-Fi hiccups and screen
                    // locking on either device.
                    null
                } else {
                    runtime.active = null
                    current
                }
            } else {
                null
            }
        }
        if (active != null) {
            runCatching { active.rtcSession.close() }
            RemoteControlAccessibilityService.cancelActiveGestures()
        }
        synchronized(lock) {
            removeClientLocked(runtime, clientId)
            publishStateLocked()
        }
    }

    private suspend fun handleActiveSignal(
        runtime: HostingRuntime,
        clientId: String,
        sessionId: String,
        block: (HostWebRtcSession) -> Unit,
    ) {
        val session = synchronized(lock) {
            val active = runtime.active
            if (runtime === this.runtime &&
                active != null &&
                active.clientId == clientId &&
                active.sessionId == sessionId
            ) {
                active.rtcSession
            } else {
                null
            }
        } ?: return
        block(session)
    }

    private fun handleControlMessage(
        runtime: HostingRuntime,
        sessionId: String,
        message: ControlMessage,
    ) {
        val active = synchronized(lock) {
            val current = runtime.active
            if (runtime === this.runtime && current?.sessionId == sessionId) current else null
        } ?: return

        when (message) {
            is ControlPing -> {
                active.rtcSession.sendControl(
                    ControlPong(id = message.id, timestampMs = message.timestampMs),
                )
            }

            is ControlPong -> Unit
            else -> {
                RemoteControlAccessibilityService.dispatch(message)
            }
        }
    }

    private fun removeClientLocked(runtime: HostingRuntime, clientId: String) {
        runtime.clients.remove(clientId)
        val iterator = runtime.pending.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.clientId == clientId) {
                iterator.remove()
            }
        }
    }

    private fun isCurrent(runtime: HostingRuntime): Boolean =
        synchronized(lock) { this.runtime === runtime }

    private fun publishStateLocked() {
        val current = runtime
        if (current == null) {
            _state.value = HostUiState(
                status = HostStatus.STOPPED,
                port = _state.value.port,
            )
            return
        }
        val active = current.active?.let { session ->
            ActiveViewerSession(
                sessionId = session.sessionId,
                clientId = session.clientId,
                deviceId = session.deviceId,
                deviceName = session.deviceName,
                connectionState = session.connectionState,
                dataChannelState = session.dataChannelState,
            )
        }
        _state.value = HostUiState(
            status = current.status,
            localIpAddress = current.localIpAddress,
            port = current.config.hostPort,
            pin = current.pin,
            pendingRequests = current.pending.values.sortedBy { it.requestedAtEpochMs },
            activeViewer = active,
            needsProjectionConsent = current.needsProjectionConsent,
            error = current.error,
        )
    }

    private fun generatePin(): String = (secureRandom.nextInt(900_000) + 100_000).toString()

    private fun generateToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    private class HostingRuntime(
        val config: AppConfig,
        val pin: String,
        val consentData: Intent,
        val server: SignalingServer,
    ) {
        var status: HostStatus = HostStatus.STARTING
        var stopping: Boolean = false
        var error: HostError? = null
        var localIpAddress: String? = null
        var needsProjectionConsent: Boolean = false
        var eventsJob: Job? = null
        var nsdRegistrar: NsdServiceRegistrar? = null
        val clients = mutableMapOf<String, ClientState>()
        val pending = linkedMapOf<String, PendingViewerRequest>()
        var active: ActiveSession? = null
    }

    private data class ClientState(
        val clientId: String,
        val deviceId: String,
        val deviceName: String,
        val sessionId: String,
        var failedPinAttempts: Int = 0,
    )

    private class ActiveSession(
        val sessionId: String,
        val clientId: String,
        val deviceId: String,
        val deviceName: String,
        val rtcSession: HostWebRtcSession,
        var connectionState: WebRtcConnectionState = WebRtcConnectionState.NEW,
        var dataChannelState: WebRtcDataChannelState = WebRtcDataChannelState.CLOSED,
    ) {
        fun isEstablished(): Boolean =
            connectionState == WebRtcConnectionState.CONNECTED ||
                    dataChannelState == WebRtcDataChannelState.OPEN
    }

    private data class OutgoingSignal(
        val runtime: HostingRuntime,
        val clientId: String,
        val message: SignalingMessage,
    )

    private companion object {
        const val MAX_PIN_ATTEMPTS = 5
        const val MAX_NSD_SERVICE_NAME_LENGTH = 60
    }
}
