package ru.kima.droidmirror.feature.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.PathMeasure
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.kima.droidmirror.common.protocol.NormalizedPoint
import ru.kima.droidmirror.common.protocol.TouchGesture
import ru.kima.droidmirror.common.protocol.TouchStroke

@RunWith(AndroidJUnit4::class)
class StreamingGestureDispatcherTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dispatches = mutableListOf<RecordedDispatch>()
    private lateinit var dispatcher: StreamingGestureDispatcher

    @Before
    fun setUp() {
        dispatches.clear()
        runOnMain {
            dispatcher = StreamingGestureDispatcher(
                mainHandler = mainHandler,
                screenSizeProvider = { SCREEN_WIDTH to SCREEN_HEIGHT },
                dispatch = { description, callback, _ ->
                    dispatches += RecordedDispatch(description, callback)
                    true
                },
            )
        }
    }

    @Test
    fun swipeStartsWithMovementInsteadOfTap() {
        runOnMain {
            dispatcher.handleGesture(
                gesture(
                    gestureId = 1L,
                    stroke = stroke(
                        startTimeMs = 0L,
                        durationMs = 1L,
                        points = listOf(P0),
                        willContinue = true,
                    ),
                ),
            )
            assertTrue("Touch-down alone must not emit a tap", dispatches.isEmpty())
            dispatcher.handleGesture(
                gesture(
                    gestureId = 1L,
                    stroke = stroke(
                        startTimeMs = 0L,
                        durationMs = 16L,
                        points = listOf(P1),
                        willContinue = true,
                    ),
                ),
            )
        }

        assertEquals(1, dispatches.size)
        val firstStroke = dispatches.single().description.getStroke(0)
        assertTrue(firstStroke.willContinue())
        assertTrue(
            "Initial swipe stroke must contain movement, not a zero-length tap",
            pathLength(firstStroke) > 0f,
        )
        completeLast()

        runOnMain {
            dispatcher.handleGesture(
                gesture(
                    gestureId = 1L,
                    stroke = stroke(
                        startTimeMs = 16L,
                        durationMs = 16L,
                        points = listOf(P1),
                        willContinue = true,
                    ),
                ),
            )
            assertEquals("Stationary pointer must not emit a tap", 1, dispatches.size)
            dispatcher.handleGesture(
                gesture(
                    gestureId = 1L,
                    stroke = stroke(
                        startTimeMs = 32L,
                        durationMs = 16L,
                        points = listOf(P2),
                        willContinue = true,
                    ),
                ),
            )
        }

        assertEquals(2, dispatches.size)
        val moveStroke = dispatches.last().description.getStroke(0)
        assertTrue(moveStroke.willContinue())
        assertTrue("Swipe continuation must move", pathLength(moveStroke) > 0f)
        completeLast()

        runOnMain {
            dispatcher.handleGesture(
                gesture(
                    gestureId = 1L,
                    stroke = stroke(
                        startTimeMs = 48L,
                        durationMs = 16L,
                        points = listOf(P2),
                        willContinue = false,
                    ),
                ),
            )
        }

        assertEquals(3, dispatches.size)
        val upStroke = dispatches.last().description.getStroke(0)
        assertFalse(upStroke.willContinue())
        completeLast()
    }

    @Test
    fun tapEmitsSingleStationaryStrokeWithReportedDuration() {
        runOnMain {
            dispatcher.handleGesture(
                gesture(
                    gestureId = 2L,
                    stroke = stroke(
                        startTimeMs = 0L,
                        durationMs = 1L,
                        points = listOf(P0),
                        willContinue = true,
                    ),
                ),
            )
            dispatcher.handleGesture(
                gesture(
                    gestureId = 2L,
                    stroke = stroke(
                        startTimeMs = 0L,
                        durationMs = 60L,
                        points = listOf(P0),
                        willContinue = false,
                    ),
                ),
            )
        }

        assertEquals(1, dispatches.size)
        val tapStroke = dispatches.single().description.getStroke(0)
        assertFalse(tapStroke.willContinue())
        assertEquals(0f, pathLength(tapStroke), 0.001f)
        assertEquals(60L, tapStroke.duration)
        completeLast()
        Thread.sleep(80L)
        assertEquals("Delayed hold must not fire after tap completion", 1, dispatches.size)
    }

    @Test
    fun holdStartsOnceAndWaitsForMovementOrUp() {
        runOnMain {
            dispatcher.handleGesture(
                gesture(
                    gestureId = 3L,
                    stroke = stroke(
                        startTimeMs = 0L,
                        durationMs = 1L,
                        points = listOf(P0),
                        willContinue = true,
                    ),
                ),
            )
        }
        Thread.sleep(100L)

        assertEquals(1, dispatches.size)
        val downStroke = dispatches.single().description.getStroke(0)
        assertTrue(downStroke.willContinue())
        assertEquals(0f, pathLength(downStroke), 0.001f)
        completeLast()
        Thread.sleep(60L)
        assertEquals("Held pointer must not emit repeated stationary segments", 1, dispatches.size)

        runOnMain {
            dispatcher.handleGesture(
                gesture(
                    gestureId = 3L,
                    stroke = stroke(
                        startTimeMs = 100L,
                        durationMs = 16L,
                        points = listOf(P0),
                        willContinue = false,
                    ),
                ),
            )
        }

        assertEquals(2, dispatches.size)
        val upStroke = dispatches.last().description.getStroke(0)
        assertFalse(upStroke.willContinue())
        completeLast()
    }

    private fun completeLast() {
        runOnMain {
            val dispatch = dispatches.last()
            dispatch.callback?.onCompleted(dispatch.description)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        instrumentation.runOnMainSync(block)
    }

    private fun pathLength(stroke: GestureDescription.StrokeDescription): Float {
        var length = 0f
        runOnMain {
            length = PathMeasure(stroke.path, false).length
        }
        return length
    }

    private fun gesture(gestureId: Long, stroke: TouchStroke) = TouchGesture(
        gestureId = gestureId,
        strokes = listOf(stroke),
    )

    private fun stroke(
        startTimeMs: Long,
        durationMs: Long,
        points: List<NormalizedPoint>,
        willContinue: Boolean,
    ) = TouchStroke(
        pointerId = 0,
        startTimeMs = startTimeMs,
        durationMs = durationMs,
        path = points,
        willContinue = willContinue,
    )

    private data class RecordedDispatch(
        val description: GestureDescription,
        val callback: AccessibilityService.GestureResultCallback?,
    )

    private companion object {
        const val SCREEN_WIDTH = 1080
        const val SCREEN_HEIGHT = 2400
        val P0 = NormalizedPoint(0.2f, 0.2f)
        val P1 = NormalizedPoint(0.6f, 0.6f)
        val P2 = NormalizedPoint(0.8f, 0.8f)
    }
}
