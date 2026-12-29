package ru.kima.droidmirror.common.network

import org.webrtc.DataChannel
import org.webrtc.PeerConnection
import ru.kima.droidmirror.common.protocol.ControlMessage
import ru.kima.droidmirror.common.protocol.ProtocolException
import ru.kima.droidmirror.common.protocol.SignalingMessage

enum class WebRtcConnectionState {
    NEW,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    FAILED,
    CLOSED,
}

enum class WebRtcDataChannelState {
    CONNECTING,
    OPEN,
    CLOSING,
    CLOSED,
}

data class VideoCaptureConfig(
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 30,
    val bitrateKbps: Int = 0,
) {
    init {
        require(width > 0 && height > 0) { "Video dimensions must be positive" }
        require(fps in 1..120) { "Video fps must be in 1..120, was $fps" }
        require(bitrateKbps >= 0) { "Video bitrate must not be negative, was $bitrateKbps" }
    }
}

class WebRtcException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface WebRtcSessionListener {
    fun onLocalSignal(message: SignalingMessage) = Unit
    fun onControlMessage(message: ControlMessage) = Unit
    fun onConnectionStateChanged(state: WebRtcConnectionState) = Unit
    fun onDataChannelStateChanged(state: WebRtcDataChannelState) = Unit
    fun onProtocolError(error: ProtocolException) = Unit
    fun onCaptureRestartRequired() = Unit
    fun onError(error: Throwable) = Unit
}

object NoOpWebRtcSessionListener : WebRtcSessionListener

internal fun PeerConnection.PeerConnectionState.toWebRtcConnectionState(): WebRtcConnectionState =
    when (this) {
        PeerConnection.PeerConnectionState.NEW -> WebRtcConnectionState.NEW
        PeerConnection.PeerConnectionState.CONNECTING -> WebRtcConnectionState.CONNECTING
        PeerConnection.PeerConnectionState.CONNECTED -> WebRtcConnectionState.CONNECTED
        PeerConnection.PeerConnectionState.DISCONNECTED -> WebRtcConnectionState.DISCONNECTED
        PeerConnection.PeerConnectionState.FAILED -> WebRtcConnectionState.FAILED
        PeerConnection.PeerConnectionState.CLOSED -> WebRtcConnectionState.CLOSED
        else -> WebRtcConnectionState.DISCONNECTED
    }

internal fun DataChannel.State.toWebRtcDataChannelState(): WebRtcDataChannelState =
    when (this) {
        DataChannel.State.CONNECTING -> WebRtcDataChannelState.CONNECTING
        DataChannel.State.OPEN -> WebRtcDataChannelState.OPEN
        DataChannel.State.CLOSING -> WebRtcDataChannelState.CLOSING
        DataChannel.State.CLOSED -> WebRtcDataChannelState.CLOSED
        else -> WebRtcDataChannelState.CLOSED
    }
