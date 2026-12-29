package ru.kima.droidmirror.common.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCodecTest {
    private val codec = ControlCodec()

    @Test
    fun `all control messages round trip`() {
        val messages: List<ControlMessage> = listOf(
            TouchGesture(
                gestureId = 1L,
                strokes = listOf(
                    TouchStroke(
                        pointerId = 0,
                        startTimeMs = 0L,
                        durationMs = 120L,
                        path = listOf(NormalizedPoint(0.5f, 0.5f)),
                    ),
                    TouchStroke(
                        pointerId = 1,
                        startTimeMs = 20L,
                        durationMs = 340L,
                        path = listOf(
                            NormalizedPoint(0.1f, 0.2f),
                            NormalizedPoint(0.5f, 0.5f),
                            NormalizedPoint(0.9f, 0.8f),
                        ),
                        willContinue = true,
                    ),
                ),
            ),
            TextInput(text = "Hello, Droid Mirror!"),
            NavigationAction(command = NavigationCommand.BACK),
            NavigationAction(command = NavigationCommand.HOME),
            NavigationAction(command = NavigationCommand.RECENTS),
            VideoStreamDimensions(width = 576, height = 1280),
            ScreenLockState(locked = true),
            ScreenLockState(locked = false),
            ControlPing(id = 11L, timestampMs = 1_700_000_000_000L),
            ControlPong(id = 11L, timestampMs = 1_700_000_000_000L),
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
    fun `unknown fields in control envelope and payload are ignored`() {
        val raw = """
            {
              "protocolVersion": 1,
              "extra": true,
              "payload": {
                "type": "navigation_action",
                "command": "back",
                "futureField": "ignored"
              }
            }
        """.trimIndent()

        val decoded = codec.decode(raw)

        assertEquals(
            NavigationAction(NavigationCommand.BACK),
            decoded.payload,
        )
    }

    @Test
    fun `unsupported control protocol version is rejected`() {
        val raw = """
            {
              "protocolVersion": 5,
              "payload": { "type": "text_input", "text": "hello" }
            }
        """.trimIndent()

        val exception = assertThrows(ProtocolException.UnsupportedVersion::class.java) {
            codec.decode(raw)
        }

        assertEquals(ProtocolVersion(5), exception.received)
    }

    @Test
    fun `unknown control message type is reported as typed error`() {
        val raw = """
            {
              "protocolVersion": 1,
              "payload": { "type": "key_event", "keyCode": 4 }
            }
        """.trimIndent()

        val exception = assertThrows(ProtocolException.UnknownMessageType::class.java) {
            codec.decode(raw)
        }

        assertEquals("key_event", exception.type)
    }

    @Test
    fun `out of range normalized point is rejected as malformed`() {
        val raw = """
            {
              "protocolVersion": 1,
              "payload": {
                "type": "touch_gesture",
                "gestureId": 1,
                "strokes": [
                  {
                    "pointerId": 0,
                    "durationMs": 50,
                    "path": [{ "x": 1.5, "y": 0.5 }]
                  }
                ]
              }
            }
        """.trimIndent()

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `empty touch gesture is rejected as malformed`() {
        val raw = """
            {
              "protocolVersion": 1,
              "payload": {
                "type": "touch_gesture",
                "gestureId": 1,
                "strokes": []
              }
            }
        """.trimIndent()

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `non-positive video stream dimensions are rejected as malformed`() {
        val raw = """
            {
              "protocolVersion": 1,
              "payload": {
                "type": "video_stream_dimensions",
                "width": 0,
                "height": 1280
              }
            }
        """.trimIndent()

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `malformed control message is reported as typed error`() {
        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode("{broken")
        }

        val missingField = """
            {
              "protocolVersion": 1,
              "payload": { "type": "text_input" }
            }
        """.trimIndent()

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(missingField)
        }
    }
}
