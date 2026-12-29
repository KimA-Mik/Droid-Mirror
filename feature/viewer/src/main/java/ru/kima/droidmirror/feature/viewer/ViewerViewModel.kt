package ru.kima.droidmirror.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.webrtc.EglBase
import org.webrtc.SurfaceViewRenderer
import ru.kima.droidmirror.common.network.DiscoveredService
import ru.kima.droidmirror.common.protocol.ControlMessage
import ru.kima.droidmirror.data.config.AppConfig
import ru.kima.droidmirror.data.config.AppConfigRepository
import ru.kima.droidmirror.data.database.PairedDeviceEntity
import javax.inject.Inject

@HiltViewModel
class ViewerViewModel @Inject constructor(
    private val viewerController: ViewerController,
    configRepository: AppConfigRepository,
) : ViewModel() {
    val state: StateFlow<ViewerUiState> = viewerController.state

    val config: StateFlow<AppConfig> = configRepository.config.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppConfig(),
    )

    val eglBaseContext: EglBase.Context
        get() = viewerController.eglBaseContext

    fun startDiscovery() {
        viewerController.startDiscovery()
    }

    fun stopDiscovery() {
        viewerController.stopDiscovery()
    }

    fun connectToHost(host: String, port: Int) {
        viewerController.connectToHost(host, port)
    }

    fun connectToService(service: DiscoveredService) {
        viewerController.connectToService(service)
    }

    fun connectToPairedDevice(device: PairedDeviceEntity) {
        viewerController.connectToPairedDevice(device)
    }

    fun submitPin(sessionId: String, pin: String) {
        viewerController.submitPin(sessionId, pin)
    }

    fun disconnect() {
        viewerController.disconnect()
    }

    fun dismissError() {
        viewerController.dismissError()
    }

    fun sendControl(message: ControlMessage): Boolean {
        return viewerController.sendControl(message)
    }

    fun attachRenderer(renderer: SurfaceViewRenderer) {
        viewerController.attachRenderer(renderer)
    }

    fun detachRenderer(renderer: SurfaceViewRenderer) {
        viewerController.detachRenderer(renderer)
    }

    fun updateVideoDimensions(width: Int, height: Int) {
        viewerController.updateVideoDimensions(width, height)
    }
}
