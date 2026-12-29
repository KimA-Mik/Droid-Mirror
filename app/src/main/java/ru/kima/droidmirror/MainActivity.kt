package ru.kima.droidmirror

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import ru.kima.droidmirror.ui.theme.DroidMirrorTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: AppViewModel = hiltViewModel()
            val config by viewModel.config.collectAsStateWithLifecycle()
            DroidMirrorTheme(
                themeMode = config.themeMode,
                dynamicColor = config.dynamicColor,
            ) {
                ApplicationScreen()
            }
        }
    }
}
