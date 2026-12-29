package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Messages exchanged over the WebSocket signaling channel.
 */
@Serializable
sealed interface SignalingMessage

@Serializable
enum class PeerRole {
    @SerialName("host")
    HOST,

    @SerialName("viewer")
    VIEWER,
}

@Serializable
@SerialName(MessageTypeNames.HELLO)
data class Hello(
    val deviceId: String,
    val deviceName: String,
    val role: PeerRole,
    val appVersion: String? = null,
) : SignalingMessage

@Serializable
@SerialName(MessageTypeNames.AUTH_REQUEST)
data class AuthRequest(
    val sessionId: String,
    val hostDeviceId: String,
    val hostDeviceName: String,
    val requiresApproval: Boolean = true,
) : SignalingMessage

@Serializable
enum class AuthMethod {
    @SerialName("pin")
    PIN,

    @SerialName("paired_token")
    PAIRED_TOKEN,
}

@Serializable
@SerialName(MessageTypeNames.AUTH_RESPONSE)
data class AuthResponse(
    val sessionId: String,
    val method: AuthMethod,
    val pin: String? = null,
    val pairedToken: String? = null,
) : SignalingMessage

@Serializable
enum class AuthFailureReason {
    @SerialName("invalid_pin")
    INVALID_PIN,

    @SerialName("invalid_token")
    INVALID_TOKEN,

    @SerialName("token_expired")
    TOKEN_EXPIRED,

    @SerialName("token_revoked")
    TOKEN_REVOKED,

    @SerialName("denied_by_host")
    DENIED_BY_HOST,

    @SerialName("too_many_attempts")
    TOO_MANY_ATTEMPTS,

    @SerialName("unsupported_method")
    UNSUPPORTED_METHOD,

    @SerialName("other")
    OTHER,
}

@Serializable
@SerialName(MessageTypeNames.AUTH_RESULT)
data class AuthResult(
    val sessionId: String,
    val success: Boolean,
    val pairedToken: String? = null,
    val failureReason: AuthFailureReason? = null,
) : SignalingMessage

@Serializable
@SerialName(MessageTypeNames.OFFER)
data class Offer(
    val sessionId: String,
    val sdp: String,
) : SignalingMessage

@Serializable
@SerialName(MessageTypeNames.ANSWER)
data class Answer(
    val sessionId: String,
    val sdp: String,
) : SignalingMessage

@Serializable
@SerialName(MessageTypeNames.ICE_CANDIDATE)
data class IceCandidate(
    val sessionId: String,
    val candidate: String,
    val sdpMid: String? = null,
    val sdpMLineIndex: Int? = null,
    val usernameFragment: String? = null,
) : SignalingMessage

@Serializable
enum class DisconnectReason {
    @SerialName("user_requested")
    USER_REQUESTED,

    @SerialName("host_stopped")
    HOST_STOPPED,

    @SerialName("session_ended")
    SESSION_ENDED,

    @SerialName("timeout")
    TIMEOUT,

    @SerialName("auth_failed")
    AUTH_FAILED,

    @SerialName("protocol_error")
    PROTOCOL_ERROR,

    @SerialName("network_error")
    NETWORK_ERROR,

    @SerialName("replaced")
    REPLACED,

    @SerialName("other")
    OTHER,
}

@Serializable
@SerialName(MessageTypeNames.DISCONNECT)
data class Disconnect(
    val sessionId: String? = null,
    val reason: DisconnectReason = DisconnectReason.USER_REQUESTED,
    val message: String? = null,
) : SignalingMessage

@Serializable
@SerialName(MessageTypeNames.PING)
data class SignalingPing(
    val id: Long,
    val timestampMs: Long,
) : SignalingMessage

@Serializable
@SerialName(MessageTypeNames.PONG)
data class SignalingPong(
    val id: Long,
    val timestampMs: Long,
) : SignalingMessage

@Serializable
enum class SignalingErrorCode {
    @SerialName("unsupported_protocol_version")
    UNSUPPORTED_PROTOCOL_VERSION,

    @SerialName("invalid_message")
    INVALID_MESSAGE,

    @SerialName("auth_required")
    AUTH_REQUIRED,

    @SerialName("auth_failed")
    AUTH_FAILED,

    @SerialName("session_not_found")
    SESSION_NOT_FOUND,

    @SerialName("session_busy")
    SESSION_BUSY,

    @SerialName("rate_limited")
    RATE_LIMITED,

    @SerialName("internal_error")
    INTERNAL_ERROR,
}

@Serializable
@SerialName(MessageTypeNames.ERROR)
data class SignalingError(
    val code: SignalingErrorCode,
    val message: String,
    val sessionId: String? = null,
    val retryable: Boolean = false,
) : SignalingMessage
