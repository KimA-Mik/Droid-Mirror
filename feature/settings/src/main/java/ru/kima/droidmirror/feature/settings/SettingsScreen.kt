package ru.kima.droidmirror.feature.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.kima.droidmirror.data.config.ThemeMode
import ru.kima.droidmirror.data.config.VideoConfig
import ru.kima.droidmirror.data.database.PairedDeviceEntity
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshPermissions()
    }
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshPermissions()
    }

    SettingsContent(
        state = state,
        onSaveDevice = viewModel::saveDeviceSettings,
        onVideoConfigSelected = viewModel::setVideoConfig,
        onVideoBitrateChanged = viewModel::setVideoBitrate,
        onThemeModeSelected = viewModel::setThemeMode,
        onDynamicColorChanged = viewModel::setDynamicColor,
        onRemovePairedDevice = viewModel::removePairedDevice,
        onOpenAccessibilitySettings = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
        },
        onRequestNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onRequestLocalNetwork = {
            if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_API) {
                localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
        },
    )
}

@Composable
fun SettingsContent(
    state: SettingsUiState,
    onSaveDevice: (String, Int) -> Unit,
    onVideoConfigSelected: (VideoConfig) -> Unit,
    onVideoBitrateChanged: (Int) -> Unit,
    onThemeModeSelected: (ThemeMode) -> Unit,
    onDynamicColorChanged: (Boolean) -> Unit,
    onRemovePairedDevice: (String) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestLocalNetwork: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
        )

        DeviceSettingsCard(
            config = state.config,
            onSave = onSaveDevice,
        )

        VideoSettingsCard(
            current = state.config.videoConfig,
            onSelect = onVideoConfigSelected,
            onBitrateChanged = onVideoBitrateChanged,
        )

        AppearanceSettingsCard(
            themeMode = state.config.themeMode,
            dynamicColor = state.config.dynamicColor,
            onThemeModeSelected = onThemeModeSelected,
            onDynamicColorChanged = onDynamicColorChanged,
        )

        PairedDevicesCard(
            devices = state.pairedDevices,
            onRemove = onRemovePairedDevice,
        )

        PermissionsCard(
            permissions = state.permissions,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onRequestNotifications = onRequestNotifications,
            onRequestLocalNetwork = onRequestLocalNetwork,
        )

        AboutCard(
            appVersion = state.appVersion,
            protocolVersion = state.protocolVersion,
        )
        Spacer(modifier = Modifier.size(8.dp))
    }
}

@Composable
private fun DeviceSettingsCard(
    config: ru.kima.droidmirror.data.config.AppConfig,
    onSave: (String, Int) -> Unit,
) {
    var deviceNameInput by rememberSaveable { mutableStateOf<String?>(null) }
    var portInput by rememberSaveable { mutableStateOf<String?>(null) }

    val deviceName = deviceNameInput ?: config.deviceName
    val portText = portInput ?: config.hostPort.toString()
    val port = portText.toIntOrNull()
    val portValid = port != null && port in 1..65535
    val normalizedName = deviceName.trim()
    val canSave = normalizedName.isNotEmpty() && portValid &&
            (normalizedName != config.deviceName || port != config.hostPort)

    SettingsCard(
        icon = Icons.Rounded.Settings,
        title = stringResource(R.string.settings_device_title),
    ) {
        OutlinedTextField(
            value = deviceName,
            onValueChange = { deviceNameInput = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_device_name_label)) },
            singleLine = true,
        )
        OutlinedTextField(
            value = portText,
            onValueChange = { value ->
                if (value.length <= 5 && value.all { it.isDigit() }) {
                    portInput = value
                }
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_host_port_label)) },
            singleLine = true,
            isError = portText.isNotEmpty() && !portValid,
            supportingText = if (portText.isNotEmpty() && !portValid) {
                { Text(stringResource(R.string.settings_host_port_invalid)) }
            } else {
                null
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Button(
            onClick = {
                if (canSave && port != null) {
                    onSave(normalizedName, port)
                    deviceNameInput = normalizedName
                    portInput = port.toString()
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            enabled = canSave,
        ) {
            Text(text = stringResource(R.string.settings_save_device))
        }
    }
}

@Composable
private fun VideoSettingsCard(
    current: VideoConfig,
    onSelect: (VideoConfig) -> Unit,
    onBitrateChanged: (Int) -> Unit,
) {
    val options = remember(current.width, current.height, current.fps) {
        if (VideoConfig.presets.any { it.matchesResolution(current) }) {
            VideoConfig.presets
        } else {
            listOf(current) + VideoConfig.presets
        }
    }
    val selectedPreset = VideoConfig.presets.firstOrNull { it.matchesResolution(current) }
    val bitrateCustomized =
        selectedPreset == null || current.bitrateKbps != selectedPreset.bitrateKbps
    val sliderState = rememberSliderState(
        value = current.bitrateKbps.toFloat(),
        steps = BITRATE_SLIDER_STEPS,
        trackRange = VideoConfig.MIN_BITRATE_KBPS.toFloat()..
                VideoConfig.MAX_BITRATE_KBPS.toFloat(),
    )
    LaunchedEffect(current.bitrateKbps) {
        val target = current.bitrateKbps.toFloat()
        if (sliderState.value != target) {
            sliderState.value = target
        }
    }
    val sliderBitrate = snapBitrateKbps(sliderState.value)

    SettingsCard(
        icon = Icons.Rounded.Videocam,
        title = stringResource(R.string.settings_video_title),
    ) {
        options.forEach { option ->
            SelectableRow(
                selected = option.matchesResolution(current),
                title = stringResource(
                    R.string.settings_video_option,
                    option.width,
                    option.height,
                    option.fps,
                ),
                onClick = {
                    val bitrateKbps = if (bitrateCustomized) {
                        current.bitrateKbps
                    } else {
                        option.bitrateKbps
                    }
                    onSelect(
                        VideoConfig(
                            width = option.width,
                            height = option.height,
                            fps = option.fps,
                            bitrateKbps = bitrateKbps,
                        ),
                    )
                },
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_bitrate_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.settings_bitrate_value, sliderBitrate),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            state = sliderState,
            onValueChange = { value ->
                sliderState.value = snapBitrateKbps(value).toFloat()
            },
            onValueChangeFinished = {
                onBitrateChanged(snapBitrateKbps(sliderState.value))
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun snapBitrateKbps(rawValue: Float): Int {
    val clamped = rawValue.roundToInt()
        .coerceIn(VideoConfig.MIN_BITRATE_KBPS, VideoConfig.MAX_BITRATE_KBPS)
    val offset = clamped - VideoConfig.MIN_BITRATE_KBPS
    val snappedOffset = ((offset + VideoConfig.BITRATE_STEP_KBPS / 2) /
            VideoConfig.BITRATE_STEP_KBPS) * VideoConfig.BITRATE_STEP_KBPS
    return (VideoConfig.MIN_BITRATE_KBPS + snappedOffset)
        .coerceIn(VideoConfig.MIN_BITRATE_KBPS, VideoConfig.MAX_BITRATE_KBPS)
}

@Composable
private fun AppearanceSettingsCard(
    themeMode: ThemeMode,
    dynamicColor: Boolean,
    onThemeModeSelected: (ThemeMode) -> Unit,
    onDynamicColorChanged: (Boolean) -> Unit,
) {
    SettingsCard(
        icon = Icons.Rounded.Palette,
        title = stringResource(R.string.settings_appearance_title),
    ) {
        Text(
            text = stringResource(R.string.settings_theme_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ThemeMode.entries.forEach { mode ->
            SelectableRow(
                selected = themeMode == mode,
                title = themeModeTitle(mode),
                onClick = { onThemeModeSelected(mode) },
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onDynamicColorChanged(!dynamicColor) }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_dynamic_color_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.settings_dynamic_color_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = dynamicColor,
                onCheckedChange = onDynamicColorChanged,
            )
        }
    }
}

@Composable
private fun PairedDevicesCard(
    devices: List<PairedDeviceEntity>,
    onRemove: (String) -> Unit,
) {
    var pendingRemoval by remember { mutableStateOf<PairedDeviceEntity?>(null) }

    SettingsCard(
        icon = Icons.Rounded.Devices,
        title = stringResource(R.string.settings_paired_title),
    ) {
        if (devices.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_paired_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            devices.forEach { device ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhoneAndroid,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = device.deviceName,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.settings_paired_device_id,
                                device.deviceId,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val address = device.lastHostAddress
                        val port = device.lastHostPort
                        if (!address.isNullOrBlank() && port != null) {
                            Text(
                                text = stringResource(
                                    R.string.settings_paired_address,
                                    address,
                                    port,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = { pendingRemoval = device }) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = stringResource(
                                R.string.settings_paired_remove,
                            ),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    val deviceToRemove = pendingRemoval
    if (deviceToRemove != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(stringResource(R.string.settings_remove_dialog_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.settings_remove_dialog_message,
                        deviceToRemove.deviceName,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemove(deviceToRemove.deviceId)
                        pendingRemoval = null
                    },
                ) {
                    Text(stringResource(R.string.settings_remove_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
}

@Composable
private fun PermissionsCard(
    permissions: SettingsPermissionState,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestLocalNetwork: () -> Unit,
) {
    SettingsCard(
        icon = Icons.Rounded.Security,
        title = stringResource(R.string.settings_permissions_title),
    ) {
        PermissionRow(
            title = stringResource(R.string.settings_permission_accessibility),
            description = stringResource(R.string.settings_permission_accessibility_description),
            granted = permissions.accessibilityEnabled,
            actionText = stringResource(R.string.settings_open_accessibility),
            onAction = onOpenAccessibilitySettings,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            HorizontalDivider()
            PermissionRow(
                title = stringResource(R.string.settings_permission_notifications),
                description = stringResource(
                    R.string.settings_permission_notifications_description,
                ),
                granted = permissions.notificationsGranted,
                actionText = stringResource(R.string.settings_allow),
                onAction = onRequestNotifications,
            )
        }
        if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_API) {
            HorizontalDivider()
            PermissionRow(
                title = stringResource(R.string.settings_permission_local_network),
                description = stringResource(
                    R.string.settings_permission_local_network_description,
                ),
                granted = permissions.localNetworkGranted,
                actionText = stringResource(R.string.settings_allow),
                onAction = onRequestLocalNetwork,
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    actionText: String,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (granted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(
                    if (granted) R.string.settings_permission_granted
                    else R.string.settings_permission_denied,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = if (granted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error,
            )
            if (!granted) {
                TextButton(onClick = onAction) {
                    Text(text = actionText)
                }
            }
        }
    }
}

@Composable
private fun AboutCard(
    appVersion: String,
    protocolVersion: String,
) {
    SettingsCard(
        icon = Icons.Rounded.Info,
        title = stringResource(R.string.settings_about_title),
    ) {
        InfoRow(
            label = stringResource(R.string.settings_app_version),
            value = appVersion.ifBlank { stringResource(R.string.settings_version_unknown) },
        )
        InfoRow(
            label = stringResource(R.string.settings_protocol_version),
            value = protocolVersion.ifBlank { stringResource(R.string.settings_version_unknown) },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SelectableRow(
    selected: Boolean,
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun SettingsCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
            content()
        }
    }
}

@Composable
private fun themeModeTitle(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
    ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
    ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
}

private const val LOCAL_NETWORK_PERMISSION_API = 37

private val BITRATE_SLIDER_STEPS =
    (VideoConfig.MAX_BITRATE_KBPS - VideoConfig.MIN_BITRATE_KBPS) /
            VideoConfig.BITRATE_STEP_KBPS - 1
