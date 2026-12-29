package ru.kima.droidmirror

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.kima.droidmirror.data.config.AppConfigRepository
import javax.inject.Inject

@HiltAndroidApp
class DroidMirrorApplication : Application() {
    @Inject
    lateinit var appConfigRepository: AppConfigRepository

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            runCatching { appConfigRepository.ensureDeviceId() }
        }
    }
}
