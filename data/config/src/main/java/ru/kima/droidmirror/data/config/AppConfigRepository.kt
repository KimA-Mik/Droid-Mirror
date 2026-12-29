package ru.kima.droidmirror.data.config

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppConfigRepository @Inject constructor(
    private val dataStore: DataStore<AppConfig>,
) {
    val config: Flow<AppConfig> = dataStore.data.catch { exception ->
        if (exception is IOException) {
            emit(AppConfig())
        } else {
            throw exception
        }
    }

    suspend fun getConfig(): AppConfig = config.first()

    suspend fun ensureDeviceId(): String {
        return dataStore.updateData { current ->
            if (current.deviceId.isNotBlank()) {
                current
            } else {
                current.copy(deviceId = UUID.randomUUID().toString())
            }
        }.deviceId
    }

    suspend fun update(transform: suspend (AppConfig) -> AppConfig): AppConfig {
        return dataStore.updateData(transform)
    }

    suspend fun setDeviceName(name: String) {
        val normalized = name.trim().ifEmpty { defaultDeviceName() }
        update { it.copy(deviceName = normalized) }
    }

    suspend fun setHostPort(port: Int) {
        require(port in 1..65535) { "hostPort must be in 1..65535, was $port" }
        update { it.copy(hostPort = port) }
    }

    suspend fun setVideoConfig(config: VideoConfig) {
        update { it.copy(videoConfig = config) }
    }

    suspend fun setVideoBitrate(bitrateKbps: Int) {
        require(bitrateKbps in VideoConfig.MIN_BITRATE_KBPS..VideoConfig.MAX_BITRATE_KBPS) {
            "video bitrate must be in ${VideoConfig.MIN_BITRATE_KBPS}.." +
                    "${VideoConfig.MAX_BITRATE_KBPS} kbps, was $bitrateKbps"
        }
        update { config ->
            config.copy(
                videoConfig = config.videoConfig.copy(bitrateKbps = bitrateKbps),
            )
        }
    }

    suspend fun setVideoResolution(width: Int, height: Int) {
        update { config ->
            config.copy(
                videoConfig = config.videoConfig.copy(width = width, height = height),
            )
        }
    }

    suspend fun setVideoFps(fps: Int) {
        update { config ->
            config.copy(
                videoConfig = config.videoConfig.copy(fps = fps),
            )
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        update { it.copy(themeMode = mode) }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        update { it.copy(dynamicColor = enabled) }
    }
}
