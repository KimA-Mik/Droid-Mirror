package ru.kima.droidmirror.data.config

import android.os.Build
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AppConfig(
    val deviceId: String = "",
    val deviceName: String = defaultDeviceName(),
    val hostPort: Int = DEFAULT_HOST_PORT,
    val videoConfig: VideoConfig = VideoConfig(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
) {
    init {
        require(hostPort in 1..65535) { "hostPort must be in 1..65535, was $hostPort" }
    }

    companion object {
        const val DEFAULT_HOST_PORT = 8765
    }
}

@Serializable
enum class ThemeMode {
    @SerialName("system")
    SYSTEM,

    @SerialName("light")
    LIGHT,

    @SerialName("dark")
    DARK,
}

internal fun defaultDeviceName(): String {
    val model = runCatching { Build.MODEL }.getOrNull()?.trim().orEmpty()
    return model.ifEmpty { "Android device" }
}
