package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Integer protocol version carried by every [ProtocolEnvelope].
 *
 * Breaking wire changes bump the version. Additive changes that stay backwards compatible are
 * tolerated through [kotlinx.serialization.json.Json] unknown-field handling.
 */
@Serializable(with = ProtocolVersionSerializer::class)
@JvmInline
value class ProtocolVersion(val value: Int) : Comparable<ProtocolVersion> {
    val isSupported: Boolean
        get() = this in SUPPORTED_RANGE

    override fun compareTo(other: ProtocolVersion): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()

    companion object {
        val V1 = ProtocolVersion(1)

        /** Version used by this app when creating outgoing envelopes. */
        val CURRENT = V1

        /** Lowest version this app can still understand. */
        val MIN_SUPPORTED = V1

        /** Highest version this app understands. */
        val MAX_SUPPORTED = V1

        val SUPPORTED_RANGE: ClosedRange<ProtocolVersion> = MIN_SUPPORTED..MAX_SUPPORTED

        fun isCompatible(
            version: ProtocolVersion,
            supportedRange: ClosedRange<ProtocolVersion> = SUPPORTED_RANGE,
        ): Boolean = version in supportedRange
    }
}

object ProtocolVersionSerializer : KSerializer<ProtocolVersion> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor(
            "ru.kima.droidmirror.common.protocol.ProtocolVersion",
            PrimitiveKind.INT
        )

    override fun serialize(encoder: Encoder, value: ProtocolVersion) {
        encoder.encodeInt(value.value)
    }

    override fun deserialize(decoder: Decoder): ProtocolVersion =
        ProtocolVersion(decoder.decodeInt())
}
