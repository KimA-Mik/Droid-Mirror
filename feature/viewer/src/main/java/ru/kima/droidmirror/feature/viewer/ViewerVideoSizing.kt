package ru.kima.droidmirror.feature.viewer

import kotlin.math.min

/**
 * Largest size that fits within the available container while preserving the video aspect ratio.
 */
internal fun fitVideoSize(
    containerWidth: Float,
    containerHeight: Float,
    videoWidth: Int,
    videoHeight: Int,
): Pair<Float, Float> {
    if (containerWidth <= 0f || containerHeight <= 0f || videoWidth <= 0 || videoHeight <= 0) {
        return 0f to 0f
    }
    val scale = min(
        containerWidth / videoWidth.toFloat(),
        containerHeight / videoHeight.toFloat(),
    )
    return (videoWidth * scale) to (videoHeight * scale)
}

/**
 * Applies frame rotation metadata to the decoded frame dimensions.
 */
internal fun orientedFrameSize(width: Int, height: Int, rotationDegrees: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return 0 to 0
    val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
    return if (normalizedRotation == 90 || normalizedRotation == 270) {
        height to width
    } else {
        width to height
    }
}
