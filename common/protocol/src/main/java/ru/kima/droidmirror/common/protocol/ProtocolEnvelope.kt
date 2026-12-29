package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.Serializable

/**
 * Common wire envelope for every signaling and control message.
 *
 * [protocolVersion] is always encoded, because the JSON codecs enable default-value encoding.
 */
@Serializable
data class ProtocolEnvelope<T>(
    val protocolVersion: ProtocolVersion = ProtocolVersion.CURRENT,
    val payload: T,
)
