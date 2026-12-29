package ru.kima.droidmirror.common.network

/**
 * Shared endpoint information for the embedded signaling WebSocket server and its clients.
 */
object SignalingEndpoint {
    const val WEBSOCKET_PATH = "/signaling"

    fun webSocketUrl(host: String, port: Int): String {
        val normalizedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        return "ws://$normalizedHost:$port$WEBSOCKET_PATH"
    }
}
