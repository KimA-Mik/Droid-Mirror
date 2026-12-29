package ru.kima.droidmirror.feature.host

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.kima.droidmirror.common.protocol.ControlMessage
import ru.kima.droidmirror.common.protocol.NavigationAction
import ru.kima.droidmirror.common.protocol.NavigationCommand
import ru.kima.droidmirror.common.protocol.TextInput
import ru.kima.droidmirror.common.protocol.TouchGesture

/**
 * Executes remote control messages using Android accessibility APIs:
 * gestures via GestureDescription, text via ACTION_SET_TEXT and navigation via performGlobalAction.
 */
class RemoteControlAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gestureDispatcher = StreamingGestureDispatcher(
        mainHandler = mainHandler,
        screenSizeProvider = { screenSize() },
        dispatch = { description, callback, handler ->
            dispatchGesture(description, callback, handler)
        },
    )
    private var lastScreenWidth = 0
    private var lastScreenHeight = 0
    private var lastConfigurationKey: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshScreenSize()
    }

    override fun onDestroy() {
        gestureDispatcher.cancelActiveGestures()
        if (instance === this) {
            instance = null
        }
        _connected.value = false
        super.onDestroy()
    }

    private fun execute(message: ControlMessage): Boolean {
        return when (message) {
            is TouchGesture -> gestureDispatcher.handleGesture(message)
            is TextInput -> executeTextInput(message.text)
            is NavigationAction -> executeNavigation(message)
            else -> false
        }
    }

    private fun executeTextInput(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findFocusedEditable(root) ?: findFirstEditable(root) ?: return false
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text,
            )
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun executeNavigation(action: NavigationAction): Boolean {
        val globalAction = when (action.command) {
            NavigationCommand.BACK -> GLOBAL_ACTION_BACK
            NavigationCommand.HOME -> GLOBAL_ACTION_HOME
            NavigationCommand.RECENTS -> GLOBAL_ACTION_RECENTS
        }
        return performGlobalAction(globalAction)
    }

    private fun findFocusedEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODE_VISIT) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable) {
                if (node.isFocused) return node
                // Prefer an editable node; keep it as a fallback only if no focused node is found.
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> queue.add(child) }
            }
        }
        return null
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODE_VISIT) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> queue.add(child) }
            }
        }
        return null
    }

    private fun screenSize(): Pair<Int, Int> {
        val configKey =
            "${resources.configuration.orientation}-${resources.configuration.screenWidthDp}x${resources.configuration.screenHeightDp}"
        if (configKey != lastConfigurationKey || lastScreenWidth <= 0 || lastScreenHeight <= 0) {
            refreshScreenSize()
            lastConfigurationKey = configKey
        }
        return lastScreenWidth to lastScreenHeight
    }

    private fun refreshScreenSize() {
        val metrics = DisplayMetrics()
        val display = runCatching {
            getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
        if (display != null) {
            @Suppress("DEPRECATION")
            runCatching { display.getRealMetrics(metrics) }
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                lastScreenWidth = metrics.widthPixels
                lastScreenHeight = metrics.heightPixels
                return
            }
        }
        val fallback = resources.displayMetrics
        lastScreenWidth = fallback.widthPixels
        lastScreenHeight = fallback.heightPixels
    }

    companion object {
        private const val MAX_NODE_VISIT = 512

        @Volatile
        private var instance: RemoteControlAccessibilityService? = null

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        fun dispatch(message: ControlMessage): Boolean {
            val service = instance ?: return false
            val executeSafely = {
                runCatching { service.execute(message) }.getOrDefault(false)
            }
            return if (Looper.myLooper() == Looper.getMainLooper()) {
                executeSafely()
            } else {
                service.mainHandler.post { executeSafely() }
                true
            }
        }

        fun cancelActiveGestures() {
            val service = instance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.gestureDispatcher.cancelActiveGestures()
            } else {
                service.mainHandler.post { service.gestureDispatcher.cancelActiveGestures() }
            }
        }

        fun isServiceEnabled(context: Context): Boolean {
            val expected = android.content.ComponentName(
                context.applicationContext,
                RemoteControlAccessibilityService::class.java,
            )
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':').any { entry ->
                android.content.ComponentName.unflattenFromString(entry) == expected
            }
        }
    }
}
