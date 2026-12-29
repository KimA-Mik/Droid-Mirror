package ru.kima.droidmirror.common.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolCodecTest {
    private val codec = ProtocolCodec()

    @Test
    fun `all signaling messages round trip`() {
        val messages: List<SignalingMessage> = listOf(
            Hello(
                deviceId = "viewer-1",
                deviceName = "Pixel",
                role = PeerRole.VIEWER,
                appVersion = "1.0",
            ),
            Hello(
                deviceId = "host-1",
                deviceName = "Tablet",
                role = PeerRole.HOST,
            ),
            AuthRequest(
                sessionId = "session-1",
                hostDeviceId = "host-1",
                hostDeviceName = "Tablet",
            ),
            AuthResponse(
                sessionId = "session-1",
                method = AuthMethod.PIN,
                pin = "123456",
            ),
            AuthResponse(
                sessionId = "session-1",
                method = AuthMethod.PAIRED_TOKEN,
                pairedToken = "paired-token",
            ),
            AuthResult(
                sessionId = "session-1",
                success = true,
                pairedToken = "new-paired-token",
            ),
            AuthResult(
                sessionId = "session-1",
                success = false,
                failureReason = AuthFailureReason.INVALID_PIN,
            ),
            Offer(sessionId = "session-1", sdp = "v=0\r\no=- 1 1 IN IP4 0.0.0.0\r\n"),
            Answer(sessionId = "session-1", sdp = "v=0\r\no=- 2 2 IN IP4 0.0.0.0\r\n"),
            IceCandidate(
                sessionId = "session-1",
                candidate = "candidate:1 1 udp 2122260223 192.168.1.2 50000 typ host",
                sdpMid = "0",
                sdpMLineIndex = 0,
                usernameFragment = "ufrag",
            ),
            IceCandidate(
                sessionId = "session-1",
                candidate = "candidate:2 1 udp 2122260223 192.168.1.2 50001 typ host",
            ),
            Disconnect(
                sessionId = "session-1",
                reason = DisconnectReason.HOST_STOPPED,
                message = "Host stopped",
            ),
            Disconnect(),
            SignalingPing(id = 7L, timestampMs = 1_700_000_000_000L),
            SignalingPong(id = 7L, timestampMs = 1_700_000_000_000L),
            SignalingError(
                code = SignalingErrorCode.AUTH_FAILED,
                message = "Invalid PIN",
                sessionId = "session-1",
                retryable = true,
            ),
        )

        messages.forEach { message ->
            val encoded = codec.encode(ProtocolEnvelope(payload = message))
            assertTrue(
                "Envelope must contain protocolVersion",
                encoded.contains("\"protocolVersion\":1")
            )

            val decoded = codec.decode(encoded)
            assertEquals(ProtocolVersion.CURRENT, decoded.protocolVersion)
            assertEquals(message, decoded.payload)
        }
    }

    @Test
    fun `unknown fields in envelope and payload are ignored`() {
        val raw = """
            {
              "protocolVersion": 1,
              "futureEnvelopeField": "ignored",
              "payload": {
                "type": "offer",
                "sessionId": "session-1",
                "sdp": "sdp",
                "futurePayloadField": 123,
                "nested": { "anything": true }
              }
            }
        """.trimIndent()

        val decoded = codec.decode(raw)

        assertEquals(
            Offer(sessionId = "session-1", sdp = "sdp"),
            decoded.payload,
        )
    }

    @Test
    fun `unsupported protocol version is rejected explicitly`() {
        val raw = """
            {
              "protocolVersion": 2,
              "payload": { "type": "disconnect" }
            }
        """.trimIndent()

        val exception = assertThrows(ProtocolException.UnsupportedVersion::class.java) {
            codec.decode(raw)
        }

        assertEquals(ProtocolVersion(2), exception.received)
        assertEquals(ProtocolVersion.MIN_SUPPORTED, exception.supportedRange.start)
        assertEquals(ProtocolVersion.MAX_SUPPORTED, exception.supportedRange.endInclusive)
    }

    @Test
    fun `unsupported protocol version is rejected before payload decoding`() {
        val raw = """
            {
              "protocolVersion": 999,
              "payload": { "type": "message_from_the_future" }
            }
        """.trimIndent()

        val exception = assertThrows(ProtocolException.UnsupportedVersion::class.java) {
            codec.decode(raw)
        }

        assertEquals(ProtocolVersion(999), exception.received)
    }

    @Test
    fun `missing protocol version is rejected`() {
        val raw = """
            {
              "payload": { "type": "disconnect" }
            }
        """.trimIndent()

        assertThrows(ProtocolException.MissingProtocolVersion::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `malformed json is reported as typed error`() {
        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode("{not json")
        }

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode("[]")
        }
    }

    @Test
    fun `unknown signaling message type is reported as typed error`() {
        val raw = """
            {
              "protocolVersion": 1,
              "payload": { "type": "future_message", "value": 1 }
            }
        """.trimIndent()

        val exception = assertThrows(ProtocolException.UnknownMessageType::class.java) {
            codec.decode(raw)
        }

        assertEquals("future_message", exception.type)
    }

    @Test
    fun `missing payload discriminator is malformed`() {
        val raw = """
            {
              "protocolVersion": 1,
              "payload": { "deviceId": "viewer-1" }
            }
        """.trimIndent()

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `encoding envelope with unsupported version is rejected`() {
        val envelope = ProtocolEnvelope<SignalingMessage>(
            protocolVersion = ProtocolVersion(2),
            payload = Disconnect(),
        )

        assertThrows(ProtocolException.UnsupportedVersion::class.java) {
            codec.encode(envelope)
        }
    }

    @Test
    fun `custom supported range accepts matching version`() {
        val v2Codec = ProtocolCodec(
            supportedVersions = ProtocolVersion(1)..ProtocolVersion(2),
        )
        val raw = """
            {
              "protocolVersion": 2,
              "payload": { "type": "disconnect" }
            }
        """.trimIndent()

        val decoded = v2Codec.decode(raw)

        assertEquals(ProtocolVersion(2), decoded.protocolVersion)
        assertEquals(Disconnect(), decoded.payload)
    }

    @Test
    fun `version compatibility uses supported range`() {
        assertTrue(ProtocolVersion.CURRENT.isSupported)
        assertTrue(ProtocolVersion.isCompatible(ProtocolVersion.V1))
        assertFalse(ProtocolVersion(0).isSupported)
        assertFalse(ProtocolVersion(2).isSupported)
    }
}
