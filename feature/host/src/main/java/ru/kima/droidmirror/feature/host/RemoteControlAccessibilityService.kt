package ru.kima.droidmirror.feature.host

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service placeholder declared in the application manifest.
 * Remote gesture dispatch and navigation are implemented in a later milestone.
 */
class RemoteControlAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit
}
