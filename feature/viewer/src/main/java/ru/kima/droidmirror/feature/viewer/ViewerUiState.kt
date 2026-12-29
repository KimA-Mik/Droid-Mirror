package ru.kima.droidmirror.feature.viewer

import ru.kima.droidmirror.common.network.DiscoveredService
import ru.kima.droidmirror.common.network.WebRtcConnectionState
import ru.kima.droidmirror.common.network.WebRtcDataChannelState
import ru.kima.droidmirror.common.protocol.AuthFailureReason
import ru.kima.droidmirror.data.database.PairedDeviceEntity

enum class ViewerConnectionPhase {
    IDLE,
    CONNECTING,
    AUTHENTICATING,
    STREAMING,
}

enum class ViewerError {
    CONFIG_FAILED,
    INVALID_ADDRESS,
    CONNECTION_FAILED,
    CONNECTION_LOST,
    AUTH_FAILED,
    INVALID_PIN,
    INVALID_TOKEN,
    ACCESS_DENIED,
    TOO_MANY_ATTEMPTS,
    HOST_BUSY,
    HOST_DISCONNECTED,
    PROTOCOL_ERROR,
    SESSION_FAILED,
    DISCOVERY_FAILED,
    PAIRED_DEVICE_ADDRESS_MISSING,
    STORAGE_ERROR,
}

data class AuthPrompt(
    val sessionId: String,
    val hostDeviceId: String,
    val hostDeviceName: String,
    val isSubmitting: Boolean = false,
    val error: AuthFailureReason? = null,
)

data class ActiveViewerStream(
    val sessionId: String,
    val hostDeviceId: String,
    val hostDeviceName: String,
    val hostAddress: String,
    val hostPort: Int,
    val connectionState: WebRtcConnectionState = WebRtcConnectionState.NEW,
    val dataChannelState: WebRtcDataChannelState = WebRtcDataChannelState.CLOSED,
    val latencyMs: Long? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val screenLocked: Boolean = false,
)

data class ViewerUiState(
    val phase: ViewerConnectionPhase = ViewerConnectionPhase.IDLE,
    val connectionHost: String? = null,
    val connectionPort: Int? = null,
    val authPrompt: AuthPrompt? = null,
    val activeStream: ActiveViewerStream? = null,
    val discoveredHosts: List<DiscoveredService> = emptyList(),
    val isDiscovering: Boolean = false,
    val pairedDevices: List<PairedDeviceEntity> = emptyList(),
    val error: ViewerError? = null,
)
