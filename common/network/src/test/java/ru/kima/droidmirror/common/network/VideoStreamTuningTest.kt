package ru.kima.droidmirror.common.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStreamTuningTest {
    @Test
    fun `720p30 uses bounded moderate bitrate and configured fps`() {
        val profile = videoEncodingProfile(
            VideoCaptureConfig(width = 1280, height = 720, fps = 30),
        )

        assertEquals(2_764_800, profile.maxBitrateBps)
        assertEquals(2_073_600, profile.startBitrateBps)
        assertEquals(150_000, profile.minBitrateBps)
        assertEquals(30, profile.maxFramerate)
    }

    @Test
    fun `1080p60 caps bitrate and preserves 60 fps`() {
        val profile = videoEncodingProfile(
            VideoCaptureConfig(width = 1920, height = 1080, fps = 60),
        )

        assertEquals(12_000_000, profile.maxBitrateBps)
        assertEquals(9_000_000, profile.startBitrateBps)
        assertEquals(60, profile.maxFramerate)
    }

    @Test
    fun `configured bitrate overrides automatic estimate`() {
        val profile = videoEncodingProfile(
            VideoCaptureConfig(
                width = 1280,
                height = 720,
                fps = 30,
                bitrateKbps = 5_000,
            ),
        )

        assertEquals(5_000_000, profile.maxBitrateBps)
        assertEquals(3_750_000, profile.startBitrateBps)
        assertEquals(150_000, profile.minBitrateBps)
        assertEquals(30, profile.maxFramerate)
    }

    @Test
    fun `small stream has minimum bitrate floor`() {
        val profile = videoEncodingProfile(
            VideoCaptureConfig(width = 640, height = 360, fps = 30),
        )

        assertEquals(691_200, profile.maxBitrateBps)
        assertEquals(518_400, profile.startBitrateBps)
        assertEquals(150_000, profile.minBitrateBps)
        assertTrue(profile.startBitrateBps in profile.minBitrateBps..profile.maxBitrateBps)
    }
}
