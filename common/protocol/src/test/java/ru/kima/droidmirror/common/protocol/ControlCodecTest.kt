package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class ControlCodecTest {
    private val codec = ControlCodec()
    private val protoBuf = ProtoBuf { encodeDefaults = true }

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
            assertTrue("Encoded frame must not be empty", encoded.isNotEmpty())
            assertFalse(
                "Encoded frame must not be JSON",
                encoded.toString(Charsets.UTF_8).contains("\"protocolVersion\""),
            )

            val decoded = codec.decode(encoded)
            assertEquals(ProtocolVersion.CURRENT, decoded.protocolVersion)
            assertEquals(message, decoded.payload)
        }
    }

    @Test
    fun `unsupported control protocol version is rejected`() {
        val frame = ProtoEnvelopeFrame(
            protocolVersion = 5,
            type = MessageTypeNames.TEXT_INPUT,
            payload = ByteArray(0),
            hasPayload = true,
        )
        val raw = protoBuf.encodeToByteArray(ProtoEnvelopeFrame.serializer(), frame)

        val exception = assertThrows(ProtocolException.UnsupportedVersion::class.java) {
            codec.decode(raw)
        }

        assertEquals(ProtocolVersion(5), exception.received)
    }

    @Test
    fun `unknown control message type is reported as typed error`() {
        val frame = ProtoEnvelopeFrame(
            protocolVersion = 1,
            type = "key_event",
            payload = ByteArray(0),
            hasPayload = true,
        )
        val raw = protoBuf.encodeToByteArray(ProtoEnvelopeFrame.serializer(), frame)

        val exception = assertThrows(ProtocolException.UnknownMessageType::class.java) {
            codec.decode(raw)
        }

        assertEquals("key_event", exception.type)
    }

    @Test
    fun `out of range normalized point is rejected as malformed`() {
        val rawGesture = RawGesture(
            gestureId = 1L,
            strokes = listOf(
                RawStroke(
                    durationMs = 50L,
                    path = listOf(RawPoint(x = 1.5f, y = 0.5f)),
                ),
            ),
        )
        val raw = frameFor(
            type = MessageTypeNames.TOUCH_GESTURE,
            payload = protoBuf.encodeToByteArray(RawGesture.serializer(), rawGesture),
        )

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `empty touch gesture is rejected as malformed`() {
        val rawGesture = RawGesture(gestureId = 1L, strokes = emptyList())
        val raw = frameFor(
            type = MessageTypeNames.TOUCH_GESTURE,
            payload = protoBuf.encodeToByteArray(RawGesture.serializer(), rawGesture),
        )

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `non-positive video stream dimensions are rejected as malformed`() {
        val dimensions = RawDimensions(width = 0, height = 1280)
        val raw = frameFor(
            type = MessageTypeNames.VIDEO_STREAM_DIMENSIONS,
            payload = protoBuf.encodeToByteArray(
                RawDimensions.serializer(),
                dimensions,
            ),
        )

        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(raw)
        }
    }

    @Test
    fun `malformed control message is reported as typed error`() {
        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(byteArrayOf(0x0A, 0x7F, 0x01))
        }

        val missingPayload = ProtoEnvelopeFrame(
            protocolVersion = 1,
            type = MessageTypeNames.TEXT_INPUT,
            payload = ByteArray(0),
            hasPayload = false,
        )
        val missingPayloadRaw = protoBuf.encodeToByteArray(
            ProtoEnvelopeFrame.serializer(),
            missingPayload,
        )
        assertThrows(ProtocolException.MalformedMessage::class.java) {
            codec.decode(missingPayloadRaw)
        }
    }

    private fun frameFor(type: String, payload: ByteArray): ByteArray {
        val frame = ProtoEnvelopeFrame(
            protocolVersion = ProtocolVersion.CURRENT.value,
            type = type,
            payload = payload,
            hasPayload = true,
        )
        return protoBuf.encodeToByteArray(ProtoEnvelopeFrame.serializer(), frame)
    }

    @Serializable
    private data class RawPoint(val x: Float, val y: Float)

    @Serializable
    private data class RawStroke(
        val pointerId: Int = 0,
        val startTimeMs: Long = 0L,
        val durationMs: Long,
        val path: List<RawPoint>,
        val willContinue: Boolean = false,
    )

    @Serializable
    private data class RawGesture(
        val gestureId: Long,
        val strokes: List<RawStroke>,
    )

    @Serializable
    private data class RawDimensions(
        val width: Int,
        val height: Int,
    )
}
