package ru.kima.droidmirror.common.network

import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import ru.kima.droidmirror.common.protocol.ControlCodec
import ru.kima.droidmirror.common.protocol.ControlMessage
import ru.kima.droidmirror.common.protocol.ProtocolEnvelope
import ru.kima.droidmirror.common.protocol.ProtocolException
import ru.kima.droidmirror.common.protocol.IceCandidate as ProtocolIceCandidate

internal const val CONTROL_DATA_CHANNEL_LABEL = "control"

internal fun ProtocolIceCandidate.toWebRtcCandidate(): IceCandidate = IceCandidate(
    sdpMid ?: "0",
    sdpMLineIndex ?: 0,
    candidate,
)

internal fun IceCandidate.toProtocolCandidate(sessionId: String): ProtocolIceCandidate =
    ProtocolIceCandidate(
        sessionId = sessionId,
        candidate = sdp,
        sdpMid = sdpMid,
        sdpMLineIndex = sdpMLineIndex,
        usernameFragment = usernameFragment,
    )

internal fun DataChannel.Buffer.readBytes(): ByteArray {
    val bytes = ByteArray(data.remaining())
    data.duplicate().get(bytes)
    return bytes
}

internal fun encodeControlMessage(
    message: ControlMessage,
    controlCodec: ControlCodec,
): ByteArray = controlCodec.encode(ProtocolEnvelope(payload = message))

internal fun decodeControlMessage(
    buffer: DataChannel.Buffer,
    controlCodec: ControlCodec,
): ControlMessage {
    if (!buffer.binary) {
        throw ProtocolException.MalformedMessage(
            "Text control messages are not supported",
        )
    }
    return controlCodec.decode(buffer.readBytes()).payload
}

internal open class SimpleSdpObserver(
    private val onCreateSuccess: (SessionDescription) -> Unit = {},
    private val onSetSuccess: () -> Unit = {},
    private val onFailure: (String) -> Unit = {},
) : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) {
        onCreateSuccess.invoke(description)
    }

    override fun onSetSuccess() {
        onSetSuccess.invoke()
    }

    override fun onCreateFailure(error: String?) {
        onFailure.invoke(error ?: "Unknown SDP creation error")
    }

    override fun onSetFailure(error: String?) {
        onFailure.invoke(error ?: "Unknown SDP negotiation error")
    }
}
