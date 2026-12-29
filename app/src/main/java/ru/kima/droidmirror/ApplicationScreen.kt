package ru.kima.droidmirror

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import ru.kima.droidmirror.ui.theme.DroidMirrorTheme

@Composable
fun ApplicationScreen() {
    DroidMirrorTheme {
        Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->

        }
    }
}