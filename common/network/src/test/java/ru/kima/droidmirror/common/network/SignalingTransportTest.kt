package ru.kima.droidmirror.common.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.kima.droidmirror.common.protocol.Hello
import ru.kima.droidmirror.common.protocol.Offer
import ru.kima.droidmirror.common.protocol.PeerRole
import ru.kima.droidmirror.common.protocol.ProtocolEnvelope
import ru.kima.droidmirror.common.protocol.SignalingMessage
import java.net.ServerSocket

class SignalingTransportTest {
    @Test
    fun `client and server exchange typed signaling messages`() = runBlocking {
        val port = findFreePort()
        val server = SignalingServer(port = port, host = "127.0.0.1")
        val client = SignalingClient()
        val serverEvents = Channel<SignalingServerEvent>(Channel.UNLIMITED)
        val clientIncoming = Channel<ProtocolEnvelope<SignalingMessage>>(Channel.UNLIMITED)

        val serverCollector = launch {
            server.events.collect { serverEvents.send(it) }
        }
        val clientCollector = launch {
            client.incoming.collect { clientIncoming.send(it) }
        }

        try {
            server.start()
            client.connect("127.0.0.1", port)

            val connected = withTimeout(5_000L) { serverEvents.receive() }
            val connectedEvent = connected as? SignalingServerEvent.ClientConnected
                ?: error("Expected ClientConnected, got $connected")
            val clientId = connectedEvent.clientId
            assertTrue(server.activeClientIds.contains(clientId))

            val hello = Hello(
                deviceId = "viewer-1",
                deviceName = "Pixel",
                role = PeerRole.VIEWER,
                appVersion = "1.0",
            )
            client.send(hello)

            val receivedEvent = withTimeout(5_000L) { serverEvents.receive() }
            val messageEvent = receivedEvent as? SignalingServerEvent.MessageReceived
                ?: error("Expected MessageReceived, got $receivedEvent")
            assertEquals(clientId, messageEvent.clientId)
            assertEquals(hello, messageEvent.envelope.payload)

            val offer = Offer(sessionId = "session-1", sdp = "v=0\r\n")
            assertTrue(server.send(clientId, offer))

            val clientMessage = withTimeout(5_000L) { clientIncoming.receive() }
            assertEquals(offer, clientMessage.payload)

            client.disconnect()

            val disconnectedEvent = withTimeout(5_000L) { serverEvents.receive() }
            val disconnected = disconnectedEvent as? SignalingServerEvent.ClientDisconnected
                ?: error("Expected ClientDisconnected, got $disconnectedEvent")
            assertEquals(clientId, disconnected.clientId)
        } finally {
            client.close()
            server.stop()
            serverCollector.cancel()
            clientCollector.cancel()
        }
    }

    @Test
    fun `endpoint url formats ipv4 and ipv6 hosts`() {
        assertEquals(
            "ws://192.168.1.10:8765/signaling",
            SignalingEndpoint.webSocketUrl("192.168.1.10", 8765)
        )
        assertEquals(
            "ws://[fe80::1]:8765/signaling",
            SignalingEndpoint.webSocketUrl("fe80::1", 8765)
        )
    }

    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }
}
