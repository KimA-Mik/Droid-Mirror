package ru.kima.droidmirror.common.network

import kotlin.math.max
import kotlin.math.min

/**
 * Fits the current physical display size into the configured video budget while preserving
 * aspect ratio and orientation. Both resulting dimensions are even for H.264 compatibility.
 */
internal fun fitCaptureSize(
    realWidth: Int,
    realHeight: Int,
    config: VideoCaptureConfig,
): Pair<Int, Int> {
    if (realWidth <= 0 || realHeight <= 0) {
        return makeEven(config.width).coerceAtLeast(MIN_CAPTURE_DIMENSION) to
                makeEven(config.height).coerceAtLeast(MIN_CAPTURE_DIMENSION)
    }

    val realLong = max(realWidth, realHeight)
    val realShort = min(realWidth, realHeight)
    val budgetLong = max(config.width, config.height)
    val budgetShort = min(config.width, config.height)

    val scale = min(
        1f,
        min(budgetLong.toFloat() / realLong.toFloat(), budgetShort.toFloat() / realShort.toFloat()),
    )
    val scaledLong = makeEven((realLong * scale).toInt())
        .coerceAtLeast(MIN_CAPTURE_DIMENSION)
    val scaledShort = makeEven((realShort * scale).toInt())
        .coerceAtLeast(MIN_CAPTURE_DIMENSION)

    return if (realWidth >= realHeight) {
        scaledLong to scaledShort
    } else {
        scaledShort to scaledLong
    }
}

private fun makeEven(value: Int): Int = if (value % 2 == 0) value else (value - 1).coerceAtLeast(2)

private const val MIN_CAPTURE_DIMENSION = 16
