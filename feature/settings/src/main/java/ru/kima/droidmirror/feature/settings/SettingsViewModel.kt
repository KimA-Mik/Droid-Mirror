package ru.kima.droidmirror.feature.settings

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.kima.droidmirror.common.protocol.ProtocolVersion
import ru.kima.droidmirror.data.config.AppConfigRepository
import ru.kima.droidmirror.data.config.ThemeMode
import ru.kima.droidmirror.data.config.VideoConfig
import ru.kima.droidmirror.data.database.PairedDeviceRepository
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val configRepository: AppConfigRepository,
    private val pairedDeviceRepository: PairedDeviceRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        SettingsUiState(
            permissions = readPermissions(),
            appVersion = readAppVersion(),
            protocolVersion = ProtocolVersion.CURRENT.value.toString(),
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            configRepository.config.collect { config ->
                _uiState.update { it.copy(config = config) }
            }
        }
        viewModelScope.launch {
            pairedDeviceRepository.observeAll().collect { devices ->
                _uiState.update { it.copy(pairedDevices = devices) }
            }
        }
    }

    fun saveDeviceSettings(deviceName: String, hostPort: Int) {
        if (hostPort !in 1..65535) return
        viewModelScope.launch {
            configRepository.setDeviceName(deviceName)
            configRepository.setHostPort(hostPort)
        }
    }

    fun setVideoConfig(videoConfig: VideoConfig) {
        viewModelScope.launch {
            configRepository.setVideoConfig(videoConfig)
        }
    }

    fun setVideoBitrate(bitrateKbps: Int) {
        viewModelScope.launch {
            configRepository.setVideoBitrate(bitrateKbps)
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            configRepository.setThemeMode(mode)
        }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            configRepository.setDynamicColor(enabled)
        }
    }

    fun removePairedDevice(deviceId: String) {
        viewModelScope.launch {
            pairedDeviceRepository.delete(deviceId)
        }
    }

    fun refreshPermissions() {
        _uiState.update { it.copy(permissions = readPermissions()) }
    }

    private fun readPermissions(): SettingsPermissionState = SettingsPermissionState(
        accessibilityEnabled = isAccessibilityServiceEnabled(),
        notificationsGranted = areNotificationsGranted(),
        localNetworkGranted = isLocalNetworkGranted(),
    )

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(context.packageName, REMOTE_CONTROL_SERVICE_CLASS)
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return enabledServices.split(':').any { entry ->
            ComponentName.unflattenFromString(entry) == expected
        }
    }

    private fun areNotificationsGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun isLocalNetworkGranted(): Boolean {
        return Build.VERSION.SDK_INT < LOCAL_NETWORK_PERMISSION_API || context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun readAppVersion(): String {
        return runCatching {
            val packageManager = context.packageManager
            val versionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0),
                ).versionName
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(context.packageName, 0).versionName
            }
            versionName.orEmpty()
        }.getOrDefault("")
    }

    companion object {
        private const val REMOTE_CONTROL_SERVICE_CLASS =
            "ru.kima.droidmirror.feature.host.RemoteControlAccessibilityService"

        // Android 17 (API 37) introduces the local network runtime permission.
        private const val LOCAL_NETWORK_PERMISSION_API = 37
    }
}
