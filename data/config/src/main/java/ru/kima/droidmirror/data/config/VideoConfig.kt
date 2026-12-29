package ru.kima.droidmirror.data.config

import kotlinx.serialization.Serializable

/**
 * Video capture/stream configuration stored independently from the rest of [AppConfig].
 */
@Serializable
data class VideoConfig(
    val width: Int = DEFAULT_WIDTH,
    val height: Int = DEFAULT_HEIGHT,
    val fps: Int = DEFAULT_FPS,
    val bitrateKbps: Int = DEFAULT_BITRATE_KBPS,
) {
    init {
        require(width in MIN_DIMENSION..MAX_DIMENSION && width % 2 == 0) {
            "video width must be an even number in $MIN_DIMENSION..$MAX_DIMENSION, was $width"
        }
        require(height in MIN_DIMENSION..MAX_DIMENSION && height % 2 == 0) {
            "video height must be an even number in $MIN_DIMENSION..$MAX_DIMENSION, was $height"
        }
        require(fps in MIN_FPS..MAX_FPS) {
            "video fps must be in $MIN_FPS..$MAX_FPS, was $fps"
        }
        require(bitrateKbps in MIN_BITRATE_KBPS..MAX_BITRATE_KBPS) {
            "video bitrate must be in $MIN_BITRATE_KBPS..$MAX_BITRATE_KBPS kbps, was $bitrateKbps"
        }
    }

    fun matchesResolution(other: VideoConfig): Boolean =
        width == other.width && height == other.height && fps == other.fps

    companion object {
        const val MIN_DIMENSION = 16
        const val MAX_DIMENSION = 4096
        const val MIN_FPS = 1
        const val MAX_FPS = 120

        const val MIN_BITRATE_KBPS = 20_000
        const val MAX_BITRATE_KBPS = 50_000
        const val BITRATE_STEP_KBPS = 500

        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val DEFAULT_FPS = 30
        const val DEFAULT_BITRATE_KBPS = 20_000

        val presets: List<VideoConfig> = listOf(
            VideoConfig(width = 640, height = 360, fps = 30, bitrateKbps = 20_000),
            VideoConfig(width = 854, height = 480, fps = 30, bitrateKbps = 20_000),
            VideoConfig(width = 1280, height = 720, fps = 30, bitrateKbps = 20_000),
            VideoConfig(width = 1920, height = 1080, fps = 30, bitrateKbps = 30_000),
            VideoConfig(width = 1920, height = 1080, fps = 60, bitrateKbps = 50_000),
        )
    }
}
