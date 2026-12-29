package ru.kima.droidmirror.feature.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.kima.droidmirror.common.network.DiscoveredService
import ru.kima.droidmirror.common.protocol.AuthFailureReason
import ru.kima.droidmirror.data.database.PairedDeviceEntity

@Composable
fun ConnectScreen(
    viewModel: ViewerViewModel = hiltViewModel(),
    onOpenViewer: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        viewModel.startDiscovery()
        onDispose {
            viewModel.stopDiscovery()
        }
    }

    LaunchedEffect(state.activeStream?.sessionId) {
        if (state.activeStream != null) {
            onOpenViewer()
        }
    }

    ConnectContent(
        state = state,
        defaultPort = config.hostPort,
        onConnectManual = viewModel::connectToHost,
        onConnectService = viewModel::connectToService,
        onConnectPaired = viewModel::connectToPairedDevice,
        onDismissError = viewModel::dismissError,
        onCancelConnection = viewModel::disconnect,
        onSubmitPin = viewModel::submitPin,
    )
}

@Composable
fun ConnectContent(
    state: ViewerUiState,
    defaultPort: Int,
    onConnectManual: (String, Int) -> Unit,
    onConnectService: (DiscoveredService) -> Unit,
    onConnectPaired: (PairedDeviceEntity) -> Unit,
    onDismissError: () -> Unit,
    onCancelConnection: () -> Unit,
    onSubmitPin: (String, String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.viewer_connect_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
        )

        state.error?.let { error ->
            ViewerErrorCard(error = error, onDismiss = onDismissError)
        }

        ManualConnectionCard(
            defaultPort = defaultPort,
            onConnect = onConnectManual,
        )

        DiscoveredHostsSection(
            hosts = state.discoveredHosts,
            isDiscovering = state.isDiscovering,
            onConnect = onConnectService,
        )

        PairedDevicesSection(
            devices = state.pairedDevices,
            onConnect = onConnectPaired,
        )
    }

    val prompt = state.authPrompt
    if (prompt != null) {
        PinDialog(
            prompt = prompt,
            onSubmit = onSubmitPin,
            onCancel = onCancelConnection,
        )
    } else if (
        state.phase == ViewerConnectionPhase.CONNECTING ||
        state.phase == ViewerConnectionPhase.AUTHENTICATING
    ) {
        ConnectingDialog(
            host = state.connectionHost,
            port = state.connectionPort,
            onCancel = onCancelConnection,
        )
    }
}

@Composable
private fun ManualConnectionCard(
    defaultPort: Int,
    onConnect: (String, Int) -> Unit,
) {
    var host by rememberSaveable { mutableStateOf("") }
    var portText by rememberSaveable(defaultPort) { mutableStateOf(defaultPort.toString()) }
    val port = portText.toIntOrNull()
    val canConnect = host.isNotBlank() && port != null && port in 1..65535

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
                    imageVector = Icons.Rounded.Computer,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.viewer_manual_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    modifier = Modifier.weight(1f),
                    label = { Text(stringResource(R.string.viewer_host_label)) },
                    placeholder = { Text(stringResource(R.string.viewer_host_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { value ->
                        if (value.length <= 5 && value.all { it.isDigit() }) {
                            portText = value
                        }
                    },
                    modifier = Modifier.width(100.dp),
                    label = { Text(stringResource(R.string.viewer_port_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            Button(
                onClick = {
                    if (canConnect && port != null) {
                        onConnect(host.trim(), port)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                enabled = canConnect,
            ) {
                Text(text = stringResource(R.string.viewer_connect_button))
            }
        }
    }
}

@Composable
private fun DiscoveredHostsSection(
    hosts: List<DiscoveredService>,
    isDiscovering: Boolean,
    onConnect: (DiscoveredService) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.viewer_discovered_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
            )
            if (isDiscovering) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        if (hosts.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
            ) {
                Text(
                    text = stringResource(
                        if (isDiscovering) R.string.viewer_discovering
                        else R.string.viewer_no_hosts,
                    ),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            hosts.forEach { host ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onConnect(host) },
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = host.serviceName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = stringResource(
                                    R.string.viewer_discovered_subtitle,
                                    host.host,
                                    host.port,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = stringResource(R.string.viewer_connect_button),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PairedDevicesSection(
    devices: List<PairedDeviceEntity>,
    onConnect: (PairedDeviceEntity) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.viewer_paired_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Medium,
        )
        if (devices.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
            ) {
                Text(
                    text = stringResource(R.string.viewer_no_paired),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            devices.forEach { device ->
                val address = device.lastHostAddress
                val port = device.lastHostPort
                val hasAddress = !address.isNullOrBlank() && port != null
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = hasAddress) { onConnect(device) },
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhoneAndroid,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = if (hasAddress) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = device.deviceName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = if (hasAddress && address != null && port != null) {
                                    stringResource(
                                        R.string.viewer_paired_subtitle,
                                        address,
                                        port,
                                    )
                                } else {
                                    stringResource(R.string.viewer_paired_no_address)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (hasAddress) {
                            Text(
                                text = stringResource(R.string.viewer_connect_button),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinDialog(
    prompt: AuthPrompt,
    onSubmit: (String, String) -> Unit,
    onCancel: () -> Unit,
) {
    var pin by remember(prompt.sessionId) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.viewer_pin_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(
                        R.string.viewer_pin_message,
                        prompt.hostDeviceName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { value ->
                        if (value.length <= 6 && value.all { it.isDigit() }) {
                            pin = value
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.viewer_pin_label)) },
                    singleLine = true,
                    enabled = !prompt.isSubmitting,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    isError = prompt.error == AuthFailureReason.INVALID_PIN,
                )
                prompt.error?.let { error ->
                    Text(
                        text = pinErrorText(error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (prompt.isSubmitting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.viewer_pin_waiting),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(prompt.sessionId, pin) },
                enabled = pin.isNotBlank() && !prompt.isSubmitting,
            ) {
                Text(text = stringResource(R.string.viewer_pin_submit))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(text = stringResource(R.string.viewer_cancel))
            }
        },
    )
}

@Composable
private fun ConnectingDialog(
    host: String?,
    port: Int?,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.viewer_connecting_title)) },
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = if (host != null && port != null) {
                        stringResource(R.string.viewer_connecting_message, host, port)
                    } else {
                        stringResource(R.string.viewer_connecting_unknown)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text(text = stringResource(R.string.viewer_cancel))
            }
        },
    )
}

@Composable
private fun ViewerErrorCard(
    error: ViewerError,
    onDismiss: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.viewer_error_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = viewerErrorText(error),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(text = stringResource(R.string.viewer_dismiss))
            }
        }
    }
}

@Composable
private fun pinErrorText(error: AuthFailureReason): String = when (error) {
    AuthFailureReason.INVALID_PIN -> stringResource(R.string.viewer_pin_invalid)
    else -> stringResource(R.string.viewer_pin_error_generic)
}

@Composable
internal fun viewerErrorText(error: ViewerError): String = when (error) {
    ViewerError.CONFIG_FAILED -> stringResource(R.string.viewer_error_config)
    ViewerError.INVALID_ADDRESS -> stringResource(R.string.viewer_error_invalid_address)
    ViewerError.CONNECTION_FAILED -> stringResource(R.string.viewer_error_connection_failed)
    ViewerError.CONNECTION_LOST -> stringResource(R.string.viewer_error_connection_lost)
    ViewerError.AUTH_FAILED -> stringResource(R.string.viewer_error_auth_failed)
    ViewerError.INVALID_PIN -> stringResource(R.string.viewer_error_invalid_pin)
    ViewerError.INVALID_TOKEN -> stringResource(R.string.viewer_error_invalid_token)
    ViewerError.ACCESS_DENIED -> stringResource(R.string.viewer_error_access_denied)
    ViewerError.TOO_MANY_ATTEMPTS -> stringResource(R.string.viewer_error_too_many_attempts)
    ViewerError.HOST_BUSY -> stringResource(R.string.viewer_error_host_busy)
    ViewerError.HOST_DISCONNECTED -> stringResource(R.string.viewer_error_host_disconnected)
    ViewerError.PROTOCOL_ERROR -> stringResource(R.string.viewer_error_protocol_error)
    ViewerError.SESSION_FAILED -> stringResource(R.string.viewer_error_session_failed)
    ViewerError.DISCOVERY_FAILED -> stringResource(R.string.viewer_error_discovery_failed)
    ViewerError.PAIRED_DEVICE_ADDRESS_MISSING ->
        stringResource(R.string.viewer_error_paired_address_missing)

    ViewerError.STORAGE_ERROR -> stringResource(R.string.viewer_error_storage)
}
