package ru.kima.droidmirror.feature.host

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Foreground service placeholder declared in the application manifest.
 * MediaProjection hosting is implemented in a later milestone.
 */
class HostProjectionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
