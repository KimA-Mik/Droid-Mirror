package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
 * Shared JSON configuration for both protocol channels.
 *
 * - [Json.encodeDefaults] keeps `protocolVersion` on every envelope.
 * - [Json.ignoreUnknownKeys] provides forward-compatible parsing of additive fields.
 * - `classDiscriminator = "type"` enables JSON polymorphism for message sealed interfaces.
 */
object ProtocolJson {
    val Default: Json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }
}

/**
 * Codec for envelope-wrapped signaling messages with explicit version validation.
 */
class ProtocolCodec(
    supportedVersions: ClosedRange<ProtocolVersion> = ProtocolVersion.SUPPORTED_RANGE,
    private val json: Json = ProtocolJson.Default,
) {
    private val support = EnvelopeSupport(json, supportedVersions)

    fun encode(envelope: ProtocolEnvelope<SignalingMessage>): String {
        support.validateVersion(envelope.protocolVersion)
        return support.encode(
            envelope = envelope,
            payloadSerializer = SignalingMessage.serializer(),
        )
    }

    fun decode(raw: String): ProtocolEnvelope<SignalingMessage> {
        val root = support.extractValidatedRoot(raw)
        support.ensureKnownMessageType(root, MessageTypeNames.SIGNALING_ALL)
        return support.decode(root, SignalingMessage.serializer())
    }
}

/**
 * Codec for envelope-wrapped control messages with explicit version validation.
 */
class ControlCodec(
    supportedVersions: ClosedRange<ProtocolVersion> = ProtocolVersion.SUPPORTED_RANGE,
    private val json: Json = ProtocolJson.Default,
) {
    private val support = EnvelopeSupport(json, supportedVersions)

    fun encode(envelope: ProtocolEnvelope<ControlMessage>): String {
        support.validateVersion(envelope.protocolVersion)
        return support.encode(
            envelope = envelope,
            payloadSerializer = ControlMessage.serializer(),
        )
    }

    fun decode(raw: String): ProtocolEnvelope<ControlMessage> {
        val root = support.extractValidatedRoot(raw)
        support.ensureKnownMessageType(root, MessageTypeNames.CONTROL_ALL)
        return support.decode(root, ControlMessage.serializer())
    }
}

private class EnvelopeSupport(
    private val json: Json,
    private val supportedVersions: ClosedRange<ProtocolVersion>,
) {
    fun validateVersion(version: ProtocolVersion) {
        if (version !in supportedVersions) {
            throw ProtocolException.UnsupportedVersion(version, supportedVersions)
        }
    }

    fun extractValidatedRoot(raw: String): JsonObject {
        val element = try {
            json.parseToJsonElement(raw)
        } catch (exception: SerializationException) {
            throw ProtocolException.MalformedMessage(
                details = exception.message ?: "Invalid JSON",
                cause = exception,
            )
        }
        val root = element as? JsonObject
            ?: throw ProtocolException.MalformedMessage("Envelope must be a JSON object")

        val versionElement = root["protocolVersion"]
            ?: throw ProtocolException.MissingProtocolVersion()

        val version = try {
            json.decodeFromJsonElement(ProtocolVersion.serializer(), versionElement)
        } catch (exception: SerializationException) {
            throw ProtocolException.MalformedMessage(
                details = "Invalid protocolVersion field",
                cause = exception,
            )
        }

        validateVersion(version)
        return root
    }

    fun ensureKnownMessageType(root: JsonObject, allowedTypes: Set<String>) {
        val payload = root["payload"] as? JsonObject ?: return
        val typeElement = payload["type"] as? JsonPrimitive ?: return
        if (!typeElement.isString) return

        val type = typeElement.content
        if (type !in allowedTypes) {
            throw ProtocolException.UnknownMessageType(type)
        }
    }

    fun <T> encode(envelope: ProtocolEnvelope<T>, payloadSerializer: KSerializer<T>): String {
        return try {
            json.encodeToString(ProtocolEnvelope.serializer(payloadSerializer), envelope)
        } catch (exception: SerializationException) {
            throw ProtocolException.EncodingFailed(
                details = exception.message ?: "Serialization failed",
                cause = exception,
            )
        }
    }

    fun <T> decode(root: JsonObject, payloadSerializer: KSerializer<T>): ProtocolEnvelope<T> {
        return try {
            json.decodeFromJsonElement(ProtocolEnvelope.serializer(payloadSerializer), root)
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
