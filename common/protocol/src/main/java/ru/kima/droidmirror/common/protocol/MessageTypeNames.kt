package ru.kima.droidmirror.common.protocol

internal object MessageTypeNames {
    const val HELLO = "hello"
    const val AUTH_REQUEST = "auth_request"
    const val AUTH_RESPONSE = "auth_response"
    const val AUTH_RESULT = "auth_result"
    const val OFFER = "offer"
    const val ANSWER = "answer"
    const val ICE_CANDIDATE = "ice_candidate"
    const val DISCONNECT = "disconnect"
    const val PING = "ping"
    const val PONG = "pong"
    const val ERROR = "error"
    const val TOUCH_GESTURE = "touch_gesture"
    const val TEXT_INPUT = "text_input"
    const val NAVIGATION_ACTION = "navigation_action"
    const val VIDEO_STREAM_DIMENSIONS = "video_stream_dimensions"
    const val SCREEN_LOCK_STATE = "screen_lock_state"

    val SIGNALING_ALL: Set<String> = setOf(
        HELLO,
        AUTH_REQUEST,
        AUTH_RESPONSE,
        AUTH_RESULT,
        OFFER,
        ANSWER,
        ICE_CANDIDATE,
        DISCONNECT,
        PING,
        PONG,
        ERROR,
    )

    val CONTROL_ALL: Set<String> = setOf(
        TOUCH_GESTURE,
        TEXT_INPUT,
        NAVIGATION_ACTION,
        VIDEO_STREAM_DIMENSIONS,
        SCREEN_LOCK_STATE,
        PING,
        PONG,
    )
}
