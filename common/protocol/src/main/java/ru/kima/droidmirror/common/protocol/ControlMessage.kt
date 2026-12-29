package ru.kima.droidmirror.common.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Messages exchanged over the WebRTC control data channel.
 */
@Serializable
sealed interface ControlMessage

@Serializable
@SerialName(MessageTypeNames.TOUCH_GESTURE)
data class TouchGesture(
    val gestureId: Long,
    val strokes: List<TouchStroke>,
) : ControlMessage {
    init {
        require(strokes.isNotEmpty()) { "TouchGesture must contain at least one stroke" }
    }
}

/**
 * A single pointer stroke with a normalized path in the range 0..1 on both axes.
 *
 * A tap is one point, a swipe is a path with multiple points, and multi-touch gestures contain
 * several strokes with different [pointerId] values.
 */
@Serializable
data class TouchStroke(
    val pointerId: Int = 0,
    val startTimeMs: Long = 0L,
    val durationMs: Long,
    val path: List<NormalizedPoint>,
    val willContinue: Boolean = false,
) {
    init {
        require(pointerId >= 0) { "pointerId must be non-negative" }
        require(startTimeMs >= 0L) { "startTimeMs must be non-negative" }
        require(durationMs >= 0L) { "durationMs must be non-negative" }
        require(path.isNotEmpty()) { "TouchStroke path must contain at least one point" }
    }
}

@Serializable
data class NormalizedPoint(
    val x: Float,
    val y: Float,
) {
    init {
        require(x.isFinite() && y.isFinite()) { "Coordinates must be finite" }
        require(x in 0f..1f) { "x must be in 0..1, was $x" }
        require(y in 0f..1f) { "y must be in 0..1, was $y" }
    }
}

@Serializable
@SerialName(MessageTypeNames.TEXT_INPUT)
data class TextInput(
    val text: String,
) : ControlMessage

@Serializable
enum class NavigationCommand {
    @SerialName("back")
    BACK,

    @SerialName("home")
    HOME,

    @SerialName("recents")
    RECENTS,
}

@Serializable
@SerialName(MessageTypeNames.NAVIGATION_ACTION)
data class NavigationAction(
    val command: NavigationCommand,
) : ControlMessage

/**
 * Oriented dimensions of the host video stream. The host sends this when the stream starts and
 * whenever screen rotation or capture resize changes the encoded video dimensions.
 */
@Serializable
@SerialName(MessageTypeNames.VIDEO_STREAM_DIMENSIONS)
data class VideoStreamDimensions(
    val width: Int,
    val height: Int,
) : ControlMessage {
    init {
        require(width > 0 && height > 0) {
            "Video stream dimensions must be positive, was ${width}x${height}"
        }
    }
}

/**
 * Host screen availability state. While [locked] is true the viewer hides the video and shows a
 * placeholder without disconnecting the WebRTC session.
 */
@Serializable
@SerialName(MessageTypeNames.SCREEN_LOCK_STATE)
data class ScreenLockState(
    val locked: Boolean,
) : ControlMessage

@Serializable
@SerialName(MessageTypeNames.PING)
data class ControlPing(
    val id: Long,
    val timestampMs: Long,
) : ControlMessage

@Serializable
@SerialName(MessageTypeNames.PONG)
data class ControlPong(
    val id: Long,
    val timestampMs: Long,
) : ControlMessage
