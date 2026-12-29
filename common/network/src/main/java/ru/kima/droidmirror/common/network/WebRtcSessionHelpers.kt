package ru.kima.droidmirror.common.network

import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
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

internal fun DataChannel.Buffer.readUtf8Text(): String {
    val bytes = ByteArray(data.remaining())
    data.duplicate().get(bytes)
    return bytes.toString(Charsets.UTF_8)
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
