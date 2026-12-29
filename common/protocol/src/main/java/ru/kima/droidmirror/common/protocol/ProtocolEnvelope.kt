package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.Serializable

/**
 * Common envelope for every signaling and control message.
 *
 * The wire representation is a Protobuf frame carrying [protocolVersion], a message type name and
 * the Protobuf-encoded payload.
 */
@Serializable
data class ProtocolEnvelope<T>(
    val protocolVersion: ProtocolVersion = ProtocolVersion.CURRENT,
    val payload: T,
)
