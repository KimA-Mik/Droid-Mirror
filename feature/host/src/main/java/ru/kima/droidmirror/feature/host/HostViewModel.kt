package ru.kima.droidmirror.feature.host

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import ru.kima.droidmirror.data.config.AppConfig
import ru.kima.droidmirror.data.config.AppConfigRepository
import javax.inject.Inject

data class HostPermissionsState(
    val accessibilityEnabled: Boolean = false,
    val notificationsGranted: Boolean = true,
)

@HiltViewModel
class HostViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hostController: HostController,
    configRepository: AppConfigRepository,
) : ViewModel() {
    val hostState: StateFlow<HostUiState> = hostController.state

    val config: StateFlow<AppConfig> = configRepository.config.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppConfig(),
    )

    private val _permissions = MutableStateFlow(readPermissions())
    val permissions: StateFlow<HostPermissionsState> = _permissions.asStateFlow()

    fun refreshPermissions() {
        _permissions.value = readPermissions()
    }

    fun startHosting(consentData: Intent) {
        hostController.startHosting(consentData)
    }

    fun restartProjection(consentData: Intent) {
        hostController.restartProjection(consentData)
    }

    fun stopHosting() {
        hostController.stopHosting()
    }

    fun approveRequest(sessionId: String) {
        hostController.approveRequest(sessionId)
    }

    fun denyRequest(sessionId: String) {
        hostController.denyRequest(sessionId)
    }

    fun disconnectActiveViewer() {
        hostController.disconnectActiveViewer()
    }

    fun clearError() {
        hostController.clearError()
    }

    private fun readPermissions(): HostPermissionsState = HostPermissionsState(
        accessibilityEnabled = RemoteControlAccessibilityService.isServiceEnabled(context),
        notificationsGranted = areNotificationsGranted(),
    )

    private fun areNotificationsGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
    }
}
