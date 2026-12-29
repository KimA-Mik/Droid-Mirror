package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import kotlin.reflect.KClass

sealed class ProtocolException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class UnsupportedVersion(
        val received: ProtocolVersion,
        val supportedRange: ClosedRange<ProtocolVersion>,
    ) : ProtocolException(
        "Unsupported protocol version ${received.value}; " +
                "supported range is ${supportedRange.start.value}..${supportedRange.endInclusive.value}",
    )

    class MissingProtocolVersion : ProtocolException("Missing protocolVersion field in envelope")

    class MalformedMessage(
        val details: String,
        cause: Throwable? = null,
    ) : ProtocolException("Malformed protocol message: $details", cause)

    class UnknownMessageType(val type: String) : ProtocolException("Unknown message type: $type")

    class EncodingFailed(
        val details: String,
        cause: Throwable? = null,
    ) : ProtocolException("Unable to encode protocol message: $details", cause)
}

/**
 * Codec for Protobuf-encoded signaling envelopes with explicit version validation.
 */
class ProtocolCodec(
    supportedVersions: ClosedRange<ProtocolVersion> = ProtocolVersion.SUPPORTED_RANGE,
) {
    private val support = ProtoEnvelopeSupport(supportedVersions, signalingRegistry)

    fun encode(envelope: ProtocolEnvelope<SignalingMessage>): ByteArray =
        support.encode(envelope)

    fun decode(raw: ByteArray): ProtocolEnvelope<SignalingMessage> =
        support.decode(raw)
}

/**
 * Codec for Protobuf-encoded control envelopes with explicit version validation.
 */
class ControlCodec(
    supportedVersions: ClosedRange<ProtocolVersion> = ProtocolVersion.SUPPORTED_RANGE,
) {
    private val support = ProtoEnvelopeSupport(supportedVersions, controlRegistry)

    fun encode(envelope: ProtocolEnvelope<ControlMessage>): ByteArray =
        support.encode(envelope)

    fun decode(raw: ByteArray): ProtocolEnvelope<ControlMessage> =
        support.decode(raw)
}

@Serializable
internal data class ProtoEnvelopeFrame(
    val protocolVersion: Int = 0,
    val type: String = "",
    val payload: ByteArray = ByteArray(0),
    val hasPayload: Boolean = false,
)

@OptIn(ExperimentalSerializationApi::class)
private class ProtoEnvelopeSupport<T : Any>(
    private val supportedVersions: ClosedRange<ProtocolVersion>,
    private val registry: MessageRegistry<T>,
) {
    private val protoBuf = ProtoBuf {
        encodeDefaults = true
    }

    fun encode(envelope: ProtocolEnvelope<T>): ByteArray {
        validateVersion(envelope.protocolVersion)
        val (type, payloadBytes) = registry.encodePayload(envelope.payload, protoBuf)
        val frame = ProtoEnvelopeFrame(
            protocolVersion = envelope.protocolVersion.value,
            type = type,
            payload = payloadBytes,
            hasPayload = true,
        )
        return try {
            protoBuf.encodeToByteArray(ProtoEnvelopeFrame.serializer(), frame)
        } catch (exception: SerializationException) {
            throw ProtocolException.EncodingFailed(
                details = exception.message ?: "Serialization failed",
                cause = exception,
            )
        } catch (exception: IllegalArgumentException) {
            throw ProtocolException.EncodingFailed(
                details = exception.message ?: "Invalid message content",
                cause = exception,
            )
        }
    }

    fun decode(raw: ByteArray): ProtocolEnvelope<T> {
        val frame = try {
            protoBuf.decodeFromByteArray(ProtoEnvelopeFrame.serializer(), raw)
        } catch (exception: SerializationException) {
            throw ProtocolException.MalformedMessage(
                details = exception.message ?: "Decoding failed",
                cause = exception,
            )
        } catch (exception: IllegalArgumentException) {
            throw ProtocolException.MalformedMessage(
                details = exception.message ?: "Invalid envelope content",
                cause = exception,
            )
        }
        if (frame.protocolVersion == 0) {
            throw ProtocolException.MissingProtocolVersion()
        }
        val version = ProtocolVersion(frame.protocolVersion)
        validateVersion(version)
        if (frame.type.isBlank()) {
            throw ProtocolException.MalformedMessage("Missing message type")
        }
        if (!frame.hasPayload) {
            throw ProtocolException.MalformedMessage("Missing message payload")
        }
        val payload = registry.decodePayload(frame.type, frame.payload, protoBuf)
        return ProtocolEnvelope(
            protocolVersion = version,
            payload = payload,
        )
    }

    private fun validateVersion(version: ProtocolVersion) {
        if (version !in supportedVersions) {
            throw ProtocolException.UnsupportedVersion(version, supportedVersions)
        }
    }
}

private interface MessagePayloadCodec<M : Any> {
    fun encode(message: M, protoBuf: ProtoBuf): ByteArray
    fun decode(payload: ByteArray, protoBuf: ProtoBuf): M
}

private class ProtoMessageCodec<M : Any>(
    private val serializer: KSerializer<M>,
) : MessagePayloadCodec<M> {
    override fun encode(message: M, protoBuf: ProtoBuf): ByteArray =
        protoBuf.encodeToByteArray(serializer, message)

    override fun decode(payload: ByteArray, protoBuf: ProtoBuf): M =
        protoBuf.decodeFromByteArray(serializer, payload)
}

private class ProtoMappingCodec<M : Any, P : Any>(
    private val serializer: KSerializer<P>,
    private val toProto: (M) -> P,
    private val fromProto: (P) -> M,
) : MessagePayloadCodec<M> {
    override fun encode(message: M, protoBuf: ProtoBuf): ByteArray =
        protoBuf.encodeToByteArray(serializer, toProto(message))

    override fun decode(payload: ByteArray, protoBuf: ProtoBuf): M =
        fromProto(protoBuf.decodeFromByteArray(serializer, payload))
}

private class MessageEntry(
    val type: String,
    val messageClass: KClass<*>,
    val codec: MessagePayloadCodec<*>,
)

private class MessageRegistry<T : Any>(
    entries: List<MessageEntry>,
) {
    private val byClass = entries.associateBy { it.messageClass }
    private val byType = entries.associateBy { it.type }

    @Suppress("UNCHECKED_CAST")
    fun encodePayload(payload: T, protoBuf: ProtoBuf): Pair<String, ByteArray> {
        val entry = byClass[payload::class]
            ?: throw ProtocolException.EncodingFailed(
                "Unsupported message class: ${payload::class.qualifiedName}",
            )

        @Suppress("UNCHECKED_CAST")
        val codec = entry.codec as MessagePayloadCodec<T>
        val bytes = try {
            codec.encode(payload, protoBuf)
        } catch (exception: SerializationException) {
            throw ProtocolException.EncodingFailed(
                details = exception.message ?: "Serialization failed",
                cause = exception,
            )
        } catch (exception: IllegalArgumentException) {
            throw ProtocolException.EncodingFailed(
                details = exception.message ?: "Invalid message content",
                cause = exception,
            )
        }
        return entry.type to bytes
    }

    fun decodePayload(type: String, payload: ByteArray, protoBuf: ProtoBuf): T {
        val entry = byType[type] ?: throw ProtocolException.UnknownMessageType(type)

        @Suppress("UNCHECKED_CAST")
        val codec = entry.codec as MessagePayloadCodec<T>
        return try {
            codec.decode(payload, protoBuf)
        } catch (exception: SerializationException) {
            throw ProtocolException.MalformedMessage(
                details = exception.message ?: "Decoding failed",
                cause = exception,
            )
        } catch (exception: IllegalArgumentException) {
            throw ProtocolException.MalformedMessage(
                details = exception.message ?: "Invalid message content",
                cause = exception,
            )
        }
    }
}

private val signalingRegistry = MessageRegistry<SignalingMessage>(
    listOf(
        MessageEntry(
            MessageTypeNames.HELLO,
            Hello::class,
            ProtoMappingCodec<Hello, HelloProto>(
                HelloProto.serializer(),
                toProto = { message ->
                    HelloProto(
                        deviceId = message.deviceId,
                        deviceName = message.deviceName,
                        role = message.role,
                        appVersion = message.appVersion.orEmpty(),
                        hasAppVersion = message.appVersion != null,
                    )
                },
                fromProto = { proto ->
                    Hello(
                        deviceId = proto.deviceId,
                        deviceName = proto.deviceName,
                        role = proto.role,
                        appVersion = if (proto.hasAppVersion) proto.appVersion else null,
                    )
                },
            ),
        ),
        MessageEntry(
            MessageTypeNames.AUTH_REQUEST,
            AuthRequest::class,
            ProtoMessageCodec(AuthRequest.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.AUTH_RESPONSE,
            AuthResponse::class,
            ProtoMappingCodec<AuthResponse, AuthResponseProto>(
                AuthResponseProto.serializer(),
                toProto = { message ->
                    AuthResponseProto(
                        sessionId = message.sessionId,
                        method = message.method,
                        pin = message.pin.orEmpty(),
                        hasPin = message.pin != null,
                        pairedToken = message.pairedToken.orEmpty(),
                        hasPairedToken = message.pairedToken != null,
                    )
                },
                fromProto = { proto ->
                    AuthResponse(
                        sessionId = proto.sessionId,
                        method = proto.method,
                        pin = if (proto.hasPin) proto.pin else null,
                        pairedToken = if (proto.hasPairedToken) proto.pairedToken else null,
                    )
                },
            ),
        ),
        MessageEntry(
            MessageTypeNames.AUTH_RESULT,
            AuthResult::class,
            ProtoMappingCodec<AuthResult, AuthResultProto>(
                AuthResultProto.serializer(),
                toProto = { message ->
                    AuthResultProto(
                        sessionId = message.sessionId,
                        success = message.success,
                        pairedToken = message.pairedToken.orEmpty(),
                        hasPairedToken = message.pairedToken != null,
                        failureReason = message.failureReason ?: AuthFailureReason.OTHER,
                        hasFailureReason = message.failureReason != null,
                    )
                },
                fromProto = { proto ->
                    AuthResult(
                        sessionId = proto.sessionId,
                        success = proto.success,
                        pairedToken = if (proto.hasPairedToken) proto.pairedToken else null,
                        failureReason = if (proto.hasFailureReason) {
                            proto.failureReason
                        } else {
                            null
                        },
                    )
                },
            ),
        ),
        MessageEntry(
            MessageTypeNames.OFFER,
            Offer::class,
            ProtoMessageCodec(Offer.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.ANSWER,
            Answer::class,
            ProtoMessageCodec(Answer.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.ICE_CANDIDATE,
            IceCandidate::class,
            ProtoMappingCodec<IceCandidate, IceCandidateProto>(
                IceCandidateProto.serializer(),
                toProto = { message ->
                    IceCandidateProto(
                        sessionId = message.sessionId,
                        candidate = message.candidate,
                        sdpMid = message.sdpMid.orEmpty(),
                        hasSdpMid = message.sdpMid != null,
                        sdpMLineIndex = message.sdpMLineIndex ?: 0,
                        hasSdpMLineIndex = message.sdpMLineIndex != null,
                        usernameFragment = message.usernameFragment.orEmpty(),
                        hasUsernameFragment = message.usernameFragment != null,
                    )
                },
                fromProto = { proto ->
                    IceCandidate(
                        sessionId = proto.sessionId,
                        candidate = proto.candidate,
                        sdpMid = if (proto.hasSdpMid) proto.sdpMid else null,
                        sdpMLineIndex = if (proto.hasSdpMLineIndex) {
                            proto.sdpMLineIndex
                        } else {
                            null
                        },
                        usernameFragment = if (proto.hasUsernameFragment) {
                            proto.usernameFragment
                        } else {
                            null
                        },
                    )
                },
            ),
        ),
        MessageEntry(
            MessageTypeNames.DISCONNECT,
            Disconnect::class,
            ProtoMappingCodec<Disconnect, DisconnectProto>(
                DisconnectProto.serializer(),
                toProto = { message ->
                    DisconnectProto(
                        sessionId = message.sessionId.orEmpty(),
                        hasSessionId = message.sessionId != null,
                        reason = message.reason,
                        message = message.message.orEmpty(),
                        hasMessage = message.message != null,
                    )
                },
                fromProto = { proto ->
                    Disconnect(
                        sessionId = if (proto.hasSessionId) proto.sessionId else null,
                        reason = proto.reason,
                        message = if (proto.hasMessage) proto.message else null,
                    )
                },
            ),
        ),
        MessageEntry(
            MessageTypeNames.PING,
            SignalingPing::class,
            ProtoMessageCodec(SignalingPing.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.PONG,
            SignalingPong::class,
            ProtoMessageCodec(SignalingPong.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.ERROR,
            SignalingError::class,
            ProtoMappingCodec<SignalingError, SignalingErrorProto>(
                SignalingErrorProto.serializer(),
                toProto = { message ->
                    SignalingErrorProto(
                        code = message.code,
                        message = message.message,
                        sessionId = message.sessionId.orEmpty(),
                        hasSessionId = message.sessionId != null,
                        retryable = message.retryable,
                    )
                },
                fromProto = { proto ->
                    SignalingError(
                        code = proto.code,
                        message = proto.message,
                        sessionId = if (proto.hasSessionId) proto.sessionId else null,
                        retryable = proto.retryable,
                    )
                },
            ),
        ),
    ),
)

private val controlRegistry = MessageRegistry<ControlMessage>(
    listOf(
        MessageEntry(
            MessageTypeNames.TOUCH_GESTURE,
            TouchGesture::class,
            ProtoMessageCodec(TouchGesture.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.TEXT_INPUT,
            TextInput::class,
            ProtoMessageCodec(TextInput.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.NAVIGATION_ACTION,
            NavigationAction::class,
            ProtoMessageCodec(NavigationAction.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.VIDEO_STREAM_DIMENSIONS,
            VideoStreamDimensions::class,
            ProtoMessageCodec(VideoStreamDimensions.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.SCREEN_LOCK_STATE,
            ScreenLockState::class,
            ProtoMessageCodec(ScreenLockState.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.PING,
            ControlPing::class,
            ProtoMessageCodec(ControlPing.serializer()),
        ),
        MessageEntry(
            MessageTypeNames.PONG,
            ControlPong::class,
            ProtoMessageCodec(ControlPong.serializer()),
        ),
    ),
)

@Serializable
private data class HelloProto(
    val deviceId: String,
    val deviceName: String,
    val role: PeerRole,
    val appVersion: String = "",
    val hasAppVersion: Boolean = false,
)

@Serializable
private data class AuthResponseProto(
    val sessionId: String,
    val method: AuthMethod,
    val pin: String = "",
    val hasPin: Boolean = false,
    val pairedToken: String = "",
    val hasPairedToken: Boolean = false,
)

@Serializable
private data class AuthResultProto(
    val sessionId: String,
    val success: Boolean,
    val pairedToken: String = "",
    val hasPairedToken: Boolean = false,
    val failureReason: AuthFailureReason = AuthFailureReason.OTHER,
    val hasFailureReason: Boolean = false,
)

@Serializable
private data class IceCandidateProto(
    val sessionId: String,
    val candidate: String,
    val sdpMid: String = "",
    val hasSdpMid: Boolean = false,
    val sdpMLineIndex: Int = 0,
    val hasSdpMLineIndex: Boolean = false,
    val usernameFragment: String = "",
    val hasUsernameFragment: Boolean = false,
)

@Serializable
private data class DisconnectProto(
    val sessionId: String = "",
    val hasSessionId: Boolean = false,
    val reason: DisconnectReason = DisconnectReason.USER_REQUESTED,
    val message: String = "",
    val hasMessage: Boolean = false,
)

@Serializable
private data class SignalingErrorProto(
    val code: SignalingErrorCode,
    val message: String,
    val sessionId: String = "",
    val hasSessionId: Boolean = false,
    val retryable: Boolean = false,
)
