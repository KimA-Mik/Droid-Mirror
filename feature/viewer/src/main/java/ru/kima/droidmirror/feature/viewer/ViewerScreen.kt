package ru.kima.droidmirror.feature.viewer

import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import ru.kima.droidmirror.common.network.WebRtcConnectionState
import ru.kima.droidmirror.common.network.WebRtcDataChannelState
import ru.kima.droidmirror.common.protocol.NavigationAction
import ru.kima.droidmirror.common.protocol.NavigationCommand
import ru.kima.droidmirror.common.protocol.NormalizedPoint
import ru.kima.droidmirror.common.protocol.TextInput
import ru.kima.droidmirror.common.protocol.TouchGesture
import ru.kima.droidmirror.common.protocol.TouchStroke
import java.util.concurrent.atomic.AtomicLong

@Composable
fun ViewerScreen(
    viewModel: ViewerViewModel = hiltViewModel(),
    onClose: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activeStream = state.activeStream

    LaunchedEffect(activeStream?.sessionId) {
        if (activeStream == null) {
            onClose()
        }
    }

    BackHandler(enabled = activeStream != null) {
        viewModel.disconnect()
    }

    if (activeStream == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        )
        return
    }

    var showTextInput by remember { mutableStateOf(false) }
    val gestureIdCounter = remember { AtomicLong(0L) }
    val rendererHolder = remember { mutableStateOf<SurfaceViewRenderer?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            rendererHolder.value?.let { renderer ->
                viewModel.detachRenderer(renderer)
                runCatching { renderer.release() }
            }
            rendererHolder.value = null
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val videoWidth = activeStream.videoWidth
        val videoHeight = activeStream.videoHeight
        val hasVideoSize = videoWidth > 0 && videoHeight > 0
        val videoBoundsModifier = if (
            hasVideoSize &&
            maxWidth.value.isFinite() &&
            maxHeight.value.isFinite()
        ) {
            val (fittedWidth, fittedHeight) = fitVideoSize(
                containerWidth = maxWidth.value,
                containerHeight = maxHeight.value,
                videoWidth = videoWidth,
                videoHeight = videoHeight,
            )
            Modifier.size(fittedWidth.dp, fittedHeight.dp)
        } else {
            Modifier.fillMaxSize()
        }

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .then(videoBoundsModifier),
        ) {
            AndroidView(
                factory = { context ->
                    ViewerVideoRenderer(context) { width, height ->
                        viewModel.updateVideoDimensions(width, height)
                    }.apply {
                        init(viewModel.eglBaseContext, null)
                        setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                        setEnableHardwareScaler(true)
                        setMirror(false)
                        rendererHolder.value = this
                        viewModel.attachRenderer(this)
                    }
                },
                update = { renderer ->
                    viewModel.attachRenderer(renderer)
                },
                modifier = Modifier.fillMaxSize(),
            )

            if (!activeStream.screenLocked) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            captureMultiTouchGestures(
                                nextGestureId = { gestureIdCounter.incrementAndGet() },
                                onGesture = { gesture -> viewModel.sendControl(gesture) },
                            )
                        },
                )
            }
        }

        if (activeStream.screenLocked) {
            ViewerLockedPlaceholder(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            )
        }

        ViewerTopOverlay(
            active = activeStream,
            onTextInput = { showTextInput = true },
            onDisconnect = viewModel::disconnect,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        if (!activeStream.screenLocked) {
            ViewerNavigationBar(
                onNavigation = { command ->
                    viewModel.sendControl(NavigationAction(command))
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            )
        }
    }

    if (showTextInput) {
        TextInputDialog(
            onDismiss = { showTextInput = false },
            onSend = { text ->
                viewModel.sendControl(TextInput(text))
                showTextInput = false
            },
        )
    }
}

@Composable
private fun ViewerLockedPlaceholder(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = stringResource(R.string.viewer_screen_locked),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private class ViewerVideoRenderer(
    context: Context,
    private val onResolutionChanged: (width: Int, height: Int) -> Unit,
) : SurfaceViewRenderer(context) {
    override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {
        super.onFrameResolutionChanged(videoWidth, videoHeight, rotation)
        val (width, height) = orientedFrameSize(videoWidth, videoHeight, rotation)
        if (width > 0 && height > 0) {
            onResolutionChanged(width, height)
        }
    }
}

@Composable
private fun ViewerTopOverlay(
    active: ActiveViewerStream,
    onTextInput: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = Color.Black.copy(alpha = 0.58f),
            contentColor = Color.White,
            modifier = Modifier.weight(1f, fill = false),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = active.hostDeviceName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = connectionStateText(active.connectionState),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.8f),
                )
                when {
                    active.latencyMs != null -> Text(
                        text = stringResource(R.string.viewer_latency, active.latencyMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.8f),
                    )

                    active.connectionState == WebRtcConnectionState.CONNECTED -> Text(
                        text = stringResource(R.string.viewer_latency_measuring),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
                Text(
                    text = stringResource(
                        R.string.viewer_control_channel,
                        channelStateText(active.dataChannelState),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!active.screenLocked) {
                FilledTonalIconButton(
                    onClick = onTextInput,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.58f),
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Keyboard,
                        contentDescription = stringResource(R.string.viewer_text_input),
                    )
                }
            }
            FilledTonalIconButton(
                onClick = onDisconnect,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.58f),
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.viewer_disconnect),
                )
            }
        }
    }
}

@Composable
private fun ViewerNavigationBar(
    onNavigation: (NavigationCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = Color.Black.copy(alpha = 0.68f),
        contentColor = Color.White,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { onNavigation(NavigationCommand.BACK) },
                colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.viewer_nav_back),
                )
            }
            IconButton(
                onClick = { onNavigation(NavigationCommand.HOME) },
                colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Home,
                    contentDescription = stringResource(R.string.viewer_nav_home),
                )
            }
            IconButton(
                onClick = { onNavigation(NavigationCommand.RECENTS) },
                colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Menu,
                    contentDescription = stringResource(R.string.viewer_nav_recents),
                )
            }
        }
    }
}

@Composable
private fun TextInputDialog(
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_text_input_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.viewer_text_input_label)) },
                singleLine = false,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onSend(text) },
                enabled = text.isNotEmpty(),
            ) {
                Text(stringResource(R.string.viewer_text_input_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.viewer_text_input_cancel))
            }
        },
    )
}

private class MutableStroke(
    val pointerId: Int,
    var currentPoint: NormalizedPoint,
    val pendingPoints: MutableList<NormalizedPoint> = mutableListOf(),
    var active: Boolean = true,
)

private suspend fun PointerInputScope.captureMultiTouchGestures(
    nextGestureId: () -> Long,
    onGesture: (TouchGesture) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        if (width <= 0f || height <= 0f) {
            down.consume()
            return@awaitEachGesture
        }

        val gestureId = nextGestureId()
        val gestureStartTime = down.uptimeMillis
        val strokes = LinkedHashMap<PointerId, MutableStroke>()
        var lastFlushTime = gestureStartTime

        fun normalize(position: Offset): NormalizedPoint = NormalizedPoint(
            x = (position.x / width).coerceIn(0f, 1f),
            y = (position.y / height).coerceIn(0f, 1f),
        )

        fun startStroke(change: PointerInputChange) {
            val point = normalize(change.position)
            strokes[change.id] = MutableStroke(
                pointerId = change.id.value.toInt(),
                currentPoint = point,
                pendingPoints = mutableListOf(point),
            )
        }

        fun appendPoint(change: PointerInputChange, force: Boolean) {
            val stroke = strokes[change.id] ?: return
            val point = normalize(change.position)
            val last = stroke.currentPoint
            val farEnough = squaredDistance(last, point) >=
                    MIN_POINT_DISTANCE * MIN_POINT_DISTANCE
            if (force || farEnough) {
                stroke.currentPoint = point
                if (stroke.pendingPoints.lastOrNull() != point) {
                    stroke.pendingPoints.add(point)
                }
            }
        }

        fun flushSegment() {
            if (strokes.isEmpty()) return
            val now = SystemClock.uptimeMillis()
            val segmentStartMs = (lastFlushTime - gestureStartTime).coerceAtLeast(0L)
            val segmentDurationMs = (now - lastFlushTime).coerceAtLeast(1L)
            val protocolStrokes = strokes.values.mapNotNull { stroke ->
                // A stationary pointer needs no update: the host keeps its pointer down in
                // the continuation stroke until movement or pointer-up arrives. Sending the
                // same point again would look like a zero-length tap segment.
                if (stroke.pendingPoints.isEmpty()) {
                    return@mapNotNull null
                }
                val path = stroke.pendingPoints.toList().also { stroke.pendingPoints.clear() }
                TouchStroke(
                    pointerId = stroke.pointerId,
                    startTimeMs = segmentStartMs,
                    durationMs = segmentDurationMs,
                    path = path,
                    willContinue = stroke.active,
                )
            }
            if (protocolStrokes.isNotEmpty()) {
                onGesture(
                    TouchGesture(
                        gestureId = gestureId,
                        strokes = protocolStrokes,
                    ),
                )
            }
            val iterator = strokes.entries.iterator()
            while (iterator.hasNext()) {
                if (!iterator.next().value.active) {
                    iterator.remove()
                }
            }
            lastFlushTime = now
        }

        startStroke(down)
        down.consume()
        flushSegment()

        try {
            while (strokes.isNotEmpty()) {
                val event = withTimeoutOrNull(SEGMENT_INTERVAL_MS) { awaitPointerEvent() }
                if (event == null) {
                    flushSegment()
                    continue
                }
                var flushNow = false
                for (change in event.changes) {
                    if (change.changedToDownIgnoreConsumed()) {
                        startStroke(change)
                        flushNow = true
                    }
                    if (change.changedToUpIgnoreConsumed()) {
                        appendPoint(change, force = true)
                        strokes[change.id]?.let { stroke ->
                            stroke.active = false
                            flushNow = true
                        }
                    } else if (change.pressed) {
                        appendPoint(change, force = false)
                    }
                    change.consume()
                }
                val now = SystemClock.uptimeMillis()
                if (flushNow || now - lastFlushTime >= SEGMENT_INTERVAL_MS) {
                    flushSegment()
                }
            }
        } finally {
            if (strokes.isNotEmpty()) {
                strokes.values.forEach { it.active = false }
                flushSegment()
            }
        }
    }
}

private fun squaredDistance(a: NormalizedPoint, b: NormalizedPoint): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return dx * dx + dy * dy
}

@Composable
private fun connectionStateText(state: WebRtcConnectionState): String = when (state) {
    WebRtcConnectionState.CONNECTED -> stringResource(R.string.viewer_connection_connected)
    WebRtcConnectionState.CONNECTING,
    WebRtcConnectionState.NEW,
        -> stringResource(R.string.viewer_connection_connecting)

    WebRtcConnectionState.FAILED -> stringResource(R.string.viewer_connection_failed)
    WebRtcConnectionState.DISCONNECTED,
    WebRtcConnectionState.CLOSED,
        -> stringResource(R.string.viewer_connection_disconnected)
}

@Composable
private fun channelStateText(state: WebRtcDataChannelState): String = when (state) {
    WebRtcDataChannelState.OPEN -> stringResource(R.string.viewer_channel_open)
    WebRtcDataChannelState.CONNECTING -> stringResource(R.string.viewer_channel_connecting)
    WebRtcDataChannelState.CLOSING -> stringResource(R.string.viewer_channel_closing)
    WebRtcDataChannelState.CLOSED -> stringResource(R.string.viewer_channel_closed)
}

private const val MIN_POINT_DISTANCE = 0.004f
private const val SEGMENT_INTERVAL_MS = 16L
