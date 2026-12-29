package ru.kima.droidmirror.feature.settings

import ru.kima.droidmirror.data.config.AppConfig
import ru.kima.droidmirror.data.database.PairedDeviceEntity

data class SettingsPermissionState(
    val accessibilityEnabled: Boolean = false,
    val notificationsGranted: Boolean = true,
    val localNetworkGranted: Boolean = true,
)

data class SettingsUiState(
    val config: AppConfig = AppConfig(),
    val pairedDevices: List<PairedDeviceEntity> = emptyList(),
    val permissions: SettingsPermissionState = SettingsPermissionState(),
    val appVersion: String = "",
    val protocolVersion: String = "",
)
