package ru.kima.droidmirror.feature.host

import ru.kima.droidmirror.common.network.WebRtcConnectionState
import ru.kima.droidmirror.common.network.WebRtcDataChannelState
import ru.kima.droidmirror.data.config.AppConfig

enum class HostStatus {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
}

enum class HostError {
    CONFIG_FAILED,
    PROJECTION_FAILED,
    SERVER_START_FAILED,
    NSD_REGISTRATION_FAILED,
    PAIRED_DEVICE_SAVE_FAILED,
}

data class PendingViewerRequest(
    val sessionId: String,
    val clientId: String,
    val deviceId: String,
    val deviceName: String,
    val requestedAtEpochMs: Long,
)

data class ActiveViewerSession(
    val sessionId: String,
    val clientId: String,
    val deviceId: String,
    val deviceName: String,
    val connectionState: WebRtcConnectionState,
    val dataChannelState: WebRtcDataChannelState,
)

data class HostUiState(
    val status: HostStatus = HostStatus.STOPPED,
    val localIpAddress: String? = null,
    val port: Int = AppConfig.DEFAULT_HOST_PORT,
    val pin: String? = null,
    val pendingRequests: List<PendingViewerRequest> = emptyList(),
    val activeViewer: ActiveViewerSession? = null,
    val needsProjectionConsent: Boolean = false,
    val error: HostError? = null,
)
