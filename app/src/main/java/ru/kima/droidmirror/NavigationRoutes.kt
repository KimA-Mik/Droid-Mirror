package ru.kima.droidmirror

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data object ConnectRoute : NavKey

@Serializable
data object HostRoute : NavKey

@Serializable
data object SettingsRoute : NavKey

@Serializable
data object ViewerRoute : NavKey
