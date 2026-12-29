package ru.kima.droidmirror.common.network

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoCaptureSizingTest {
    @Test
    fun `landscape display is scaled to configured budget`() {
        val result = fitCaptureSize(
            realWidth = 2400,
            realHeight = 1080,
            config = VideoCaptureConfig(width = 1280, height = 720, fps = 30),
        )

        assertEquals(1280 to 576, result)
    }

    @Test
    fun `portrait display swaps and scales to configured budget`() {
        val result = fitCaptureSize(
            realWidth = 1080,
            realHeight = 2400,
            config = VideoCaptureConfig(width = 1280, height = 720, fps = 30),
        )

        assertEquals(576 to 1280, result)
    }

    @Test
    fun `smaller display keeps native even dimensions`() {
        val result = fitCaptureSize(
            realWidth = 640,
            realHeight = 360,
            config = VideoCaptureConfig(width = 1280, height = 720, fps = 30),
        )

        assertEquals(640 to 360, result)
    }

    @Test
    fun `1080p portrait rotates to portrait 1080p budget`() {
        val result = fitCaptureSize(
            realWidth = 1080,
            realHeight = 2400,
            config = VideoCaptureConfig(width = 1920, height = 1080, fps = 60),
        )

        assertEquals(864 to 1920, result)
    }
}
