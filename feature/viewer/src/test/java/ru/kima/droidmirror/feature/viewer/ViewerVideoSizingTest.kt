package ru.kima.droidmirror.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerVideoSizingTest {
    @Test
    fun `portrait video fits landscape container by height`() {
        val (width, height) = fitVideoSize(
            containerWidth = 800f,
            containerHeight = 400f,
            videoWidth = 576,
            videoHeight = 1280,
        )

        assertEquals(180f, width, 0.01f)
        assertEquals(400f, height, 0.01f)
    }

    @Test
    fun `landscape video fits portrait container by width`() {
        val (width, height) = fitVideoSize(
            containerWidth = 400f,
            containerHeight = 800f,
            videoWidth = 1280,
            videoHeight = 576,
        )

        assertEquals(400f, width, 0.01f)
        assertEquals(180f, height, 0.01f)
    }

    @Test
    fun `matching aspect ratio fills container`() {
        val (width, height) = fitVideoSize(
            containerWidth = 400f,
            containerHeight = 300f,
            videoWidth = 1280,
            videoHeight = 960,
        )

        assertEquals(400f, width, 0.01f)
        assertEquals(300f, height, 0.01f)
    }

    @Test
    fun `invalid dimensions return zero size`() {
        assertEquals(
            0f to 0f,
            fitVideoSize(
                containerWidth = 400f,
                containerHeight = 800f,
                videoWidth = 0,
                videoHeight = 1280,
            ),
        )
    }

    @Test
    fun `quarter turn rotation swaps frame dimensions`() {
        assertEquals(1280 to 576, orientedFrameSize(576, 1280, 90))
        assertEquals(1280 to 576, orientedFrameSize(576, 1280, -270))
    }

    @Test
    fun `half turn rotation keeps frame dimensions`() {
        assertEquals(576 to 1280, orientedFrameSize(576, 1280, 180))
    }
}
