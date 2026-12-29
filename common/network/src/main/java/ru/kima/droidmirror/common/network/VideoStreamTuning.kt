package ru.kima.droidmirror.common.network

/**
 * Encoding limits derived from the configured screen stream size.
 *
 * A bounded bitrate prevents large encoder bursts from building up latency in Wi-Fi queues,
 * while a high initial bitrate avoids a long low-quality ramp-up on a local network.
 */
internal data class VideoEncodingProfile(
    val minBitrateBps: Int,
    val startBitrateBps: Int,
    val maxBitrateBps: Int,
    val maxFramerate: Int,
)

internal fun videoEncodingProfile(config: VideoCaptureConfig): VideoEncodingProfile {
    val maxBitrate = if (config.bitrateKbps > 0) {
        config.bitrateKbps * 1_000
    } else {
        val pixelsPerSecond =
            config.width.toLong() * config.height.toLong() * config.fps.toLong()
        (pixelsPerSecond * BITS_PER_PIXEL_PER_FRAME).toLong()
            .coerceIn(MIN_MAX_BITRATE_BPS, MAX_MAX_BITRATE_BPS)
            .toInt()
    }
    val minBitrate = MIN_BITRATE_BPS.coerceAtMost(maxBitrate / 4).coerceAtLeast(1)
    val startBitrate = (maxBitrate * START_BITRATE_FRACTION).toInt()
        .coerceIn(minBitrate, maxBitrate)
    return VideoEncodingProfile(
        minBitrateBps = minBitrate,
        startBitrateBps = startBitrate,
        maxBitrateBps = maxBitrate,
        maxFramerate = config.fps,
    )
}

private const val BITS_PER_PIXEL_PER_FRAME = 0.10
private const val START_BITRATE_FRACTION = 0.75
private const val MIN_BITRATE_BPS = 150_000
private const val MIN_MAX_BITRATE_BPS = 600_000L
private const val MAX_MAX_BITRATE_BPS = 12_000_000L
