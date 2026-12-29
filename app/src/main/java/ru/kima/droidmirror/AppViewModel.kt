package ru.kima.droidmirror

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import ru.kima.droidmirror.data.config.AppConfig
import ru.kima.droidmirror.data.config.AppConfigRepository
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(
    configRepository: AppConfigRepository,
) : ViewModel() {
    val config: StateFlow<AppConfig> = configRepository.config.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppConfig(),
    )
}
