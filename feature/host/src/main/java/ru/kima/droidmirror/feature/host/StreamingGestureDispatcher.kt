package ru.kima.droidmirror.feature.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.SystemClock
import ru.kima.droidmirror.common.protocol.NormalizedPoint
import ru.kima.droidmirror.common.protocol.TouchGesture

/**
 * Turns a stream of incremental touch updates into Android accessibility gesture
 * continuations. A platform gesture can only be extended from the previous segment's
 * completion callback, so incoming updates are coalesced while a segment is in flight.
 *
 * Android treats zero-length stroke paths as stationary taps. To avoid dispatching a tap
 * at the beginning of a swipe, a new gesture is held briefly until either movement or the
 * pointer-up arrives. A stationary hold is only started once that short delay elapses.
 * Stationary updates for an already started gesture are not dispatched at all; the pointer
 * simply stays down in the in-flight continuation until it moves or is released.
 */
internal class StreamingGestureDispatcher(
    private val mainHandler: Handler,
    private val screenSizeProvider: () -> Pair<Int, Int>,
    private val dispatch: (
        GestureDescription,
        AccessibilityService.GestureResultCallback?,
        Handler?,
    ) -> Boolean,
) {
    private var activeGesture: ActiveGesture? = null
    private val queuedGestures = ArrayDeque<TouchGesture>()
    private var pendingInitialDispatch: Runnable? = null

    fun handleGesture(gesture: TouchGesture): Boolean {
        if (gesture.strokes.isEmpty()) return false
        val current = activeGesture
        if (current != null && current.gestureId != gesture.gestureId) {
            cancelInitialDispatch()
            current.pointers.values.forEach { pointer ->
                pointer.willContinue = false
                pointer.pendingPoints.clear()
            }
            if (queuedGestures.size >= MAX_QUEUED_GESTURES) {
                queuedGestures.removeFirst()
            }
            queuedGestures.addLast(gesture)
            if (!current.segmentInFlight) {
                if (current.pointers.isEmpty() || !current.hasDispatchedStroke()) {
                    finish(current)
                    processQueuedGesture()
                } else {
                    dispatchNext(current)
                }
            }
            return true
        }
        val target = current ?: ActiveGesture(gesture.gestureId).also { activeGesture = it }
        merge(target, gesture)
        if (!target.segmentInFlight) {
            dispatchNext(target)
        }
        return true
    }

    fun cancelActiveGestures() {
        queuedGestures.clear()
        cancelInitialDispatch()
        val current = activeGesture ?: return
        current.pointers.values.forEach { pointer ->
            pointer.willContinue = false
            pointer.pendingPoints.clear()
        }
        if (!current.segmentInFlight) {
            if (current.pointers.isEmpty() || !current.hasDispatchedStroke()) {
                finish(current)
            } else {
                dispatchNext(current)
            }
        }
    }

    private fun merge(active: ActiveGesture, gesture: TouchGesture) {
        active.lastMessageTimeMs = SystemClock.uptimeMillis()
        for (stroke in gesture.strokes) {
            val pointer = active.pointers.getOrPut(stroke.pointerId) { PointerState() }
            val reportedDuration = stroke.startTimeMs.coerceAtLeast(0L) +
                    stroke.durationMs.coerceAtLeast(0L)
            if (reportedDuration > pointer.reportedDurationMs) {
                pointer.reportedDurationMs = reportedDuration
            }
            for (point in stroke.path) {
                val previous = pointer.pendingPoints.lastOrNull() ?: pointer.lastPoint
                if (previous == null || point != previous) {
                    pointer.pendingPoints.addLast(point)
                }
            }
            pointer.willContinue = stroke.willContinue
        }
    }

    private fun dispatchNext(
        active: ActiveGesture,
        allowInitialZeroLength: Boolean = false,
    ) {
        if (activeGesture !== active || active.segmentInFlight) return

        val now = SystemClock.uptimeMillis()
        val hasDispatchedStroke = active.hasDispatchedStroke()
        if (hasDispatchedStroke &&
            active.pointers.isNotEmpty() &&
            now - active.lastMessageTimeMs > GESTURE_IDLE_TIMEOUT_MS
        ) {
            active.pointers.values.forEach { pointer ->
                pointer.willContinue = false
                pointer.pendingPoints.clear()
            }
        }

        if (!shouldDispatchNext(active, allowInitialZeroLength, hasDispatchedStroke)) {
            return
        }

        val (screenWidth, screenHeight) = screenSizeProvider()
        if (screenWidth <= 0 || screenHeight <= 0) {
            cancelInitialDispatch()
            finish(active)
            processQueuedGesture()
            return
        }

        val hasMovement = active.pointers.values.any { pointer ->
            if (pointer.stroke == null) {
                pointer.pendingPoints.size > 1
            } else {
                pointer.pendingPoints.isNotEmpty()
            }
        }
        val anyContinuing = active.pointers.values.any { it.willContinue }
        val singlePointerInitialFinal = !hasDispatchedStroke &&
                active.pointers.size == 1 &&
                active.pointers.values.none { it.willContinue }
        val duration = when {
            singlePointerInitialFinal -> active.pointers.values.first()
                .reportedDurationMs
                .coerceIn(MIN_SEGMENT_DURATION_MS, MAX_GESTURE_STROKE_DURATION_MS)

            anyContinuing -> SEGMENT_DURATION_MS
            hasMovement -> FINAL_SEGMENT_DURATION_MS
            else -> MIN_SEGMENT_DURATION_MS
        }

        val builder = GestureDescription.Builder()
        val completedPointers = ArrayList<Int>()
        var addedStrokes = 0

        for ((pointerId, pointer) in active.pointers) {
            val previousStroke = pointer.stroke
            val previousLastPoint = pointer.lastPoint
            val path = Path()
            if (previousStroke == null || previousLastPoint == null) {
                if (pointer.pendingPoints.isEmpty()) continue
                val first = pointer.pendingPoints.removeFirst()
                path.moveTo(first.x * screenWidth, first.y * screenHeight)
                var endPoint = first
                while (pointer.pendingPoints.isNotEmpty()) {
                    val point = pointer.pendingPoints.removeFirst()
                    if (point != endPoint) {
                        path.lineTo(point.x * screenWidth, point.y * screenHeight)
                        endPoint = point
                    }
                }
                pointer.lastPoint = endPoint
                val strokeDescription = GestureDescription.StrokeDescription(
                    path,
                    0L,
                    duration,
                    pointer.willContinue,
                )
                pointer.stroke = strokeDescription
                builder.addStroke(strokeDescription)
            } else {
                val startPoint = previousLastPoint
                path.moveTo(startPoint.x * screenWidth, startPoint.y * screenHeight)
                var endPoint = startPoint
                while (pointer.pendingPoints.isNotEmpty()) {
                    val point = pointer.pendingPoints.removeFirst()
                    if (point != endPoint) {
                        path.lineTo(point.x * screenWidth, point.y * screenHeight)
                        endPoint = point
                    }
                }
                pointer.lastPoint = endPoint
                val continuedStroke = previousStroke.continueStroke(
                    path,
                    0L,
                    duration,
                    pointer.willContinue,
                )
                pointer.stroke = continuedStroke
                builder.addStroke(continuedStroke)
            }
            addedStrokes++
            if (!pointer.willContinue) {
                completedPointers.add(pointerId)
            }
        }

        if (addedStrokes == 0) {
            cancelInitialDispatch()
            finish(active)
            processQueuedGesture()
            return
        }

        cancelInitialDispatch()
        val description = builder.build()
        active.segmentInFlight = true
        completedPointers.forEach { active.pointers.remove(it) }

        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (activeGesture !== active) return
                active.segmentInFlight = false
                if (active.pointers.isEmpty()) {
                    finish(active)
                    processQueuedGesture()
                } else {
                    dispatchNext(active)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (activeGesture !== active) return
                active.segmentInFlight = false
                finish(active)
                processQueuedGesture()
            }
        }

        val accepted = runCatching {
            dispatch(description, callback, mainHandler)
        }.getOrDefault(false)
        if (!accepted) {
            active.segmentInFlight = false
            finish(active)
            processQueuedGesture()
        }
    }

    private fun shouldDispatchNext(
        active: ActiveGesture,
        allowInitialZeroLength: Boolean,
        hasDispatchedStroke: Boolean,
    ): Boolean {
        val pointers = active.pointers.values
        if (pointers.isEmpty()) return false

        if (!hasDispatchedStroke) {
            if (pointers.none { it.pendingPoints.isNotEmpty() }) return false
            val hasMovement = pointers.any { it.pendingPoints.size > 1 }
            val anyFinishing = pointers.any { !it.willContinue }
            if (hasMovement || anyFinishing || allowInitialZeroLength) {
                return true
            }
            scheduleInitialDispatch(active)
            return false
        }

        val hasNewPointer = pointers.any { pointer ->
            pointer.stroke == null && pointer.pendingPoints.isNotEmpty()
        }
        val hasMovement = pointers.any { pointer ->
            pointer.stroke != null && pointer.pendingPoints.isNotEmpty()
        }
        val anyFinishing = pointers.any { !it.willContinue }
        return hasNewPointer || hasMovement || anyFinishing
    }

    private fun scheduleInitialDispatch(active: ActiveGesture) {
        if (pendingInitialDispatch != null) return
        val runnable = Runnable {
            pendingInitialDispatch = null
            if (activeGesture !== active || active.segmentInFlight) return@Runnable
            if (active.hasDispatchedStroke()) return@Runnable
            dispatchNext(active, allowInitialZeroLength = true)
        }
        pendingInitialDispatch = runnable
        mainHandler.postDelayed(runnable, INITIAL_DISPATCH_DELAY_MS)
    }

    private fun cancelInitialDispatch() {
        pendingInitialDispatch?.let { mainHandler.removeCallbacks(it) }
        pendingInitialDispatch = null
    }

    private fun finish(active: ActiveGesture) {
        cancelInitialDispatch()
        active.segmentInFlight = false
        if (activeGesture === active) {
            activeGesture = null
        }
    }

    private fun processQueuedGesture() {
        if (activeGesture != null) return
        val next = queuedGestures.removeFirstOrNull() ?: return
        val active = ActiveGesture(next.gestureId).also { activeGesture = it }
        merge(active, next)
        dispatchNext(active)
    }

    private class ActiveGesture(val gestureId: Long) {
        val pointers = LinkedHashMap<Int, PointerState>()
        var segmentInFlight = false
        var lastMessageTimeMs = SystemClock.uptimeMillis()

        fun hasDispatchedStroke(): Boolean = pointers.values.any { it.stroke != null }
    }

    private class PointerState {
        var stroke: GestureDescription.StrokeDescription? = null
        var lastPoint: NormalizedPoint? = null
        val pendingPoints = ArrayDeque<NormalizedPoint>()
        var willContinue: Boolean = true
        var reportedDurationMs: Long = 0L
    }

    private companion object {
        const val INITIAL_DISPATCH_DELAY_MS = 48L
        const val SEGMENT_DURATION_MS = 16L
        const val FINAL_SEGMENT_DURATION_MS = 8L
        const val MIN_SEGMENT_DURATION_MS = 1L
        const val GESTURE_IDLE_TIMEOUT_MS = 1_000L
        const val MAX_GESTURE_STROKE_DURATION_MS = 60_000L
        const val MAX_QUEUED_GESTURES = 8
    }
}
