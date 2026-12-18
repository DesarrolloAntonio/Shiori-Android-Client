package com.desarrollodroide.pagekeeper.helpers

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class ThemeManagerImpl(
    settingsRepository: SettingsRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ThemeManager {
    override var themeMode = mutableStateOf(ThemeMode.AUTO)
    override var useDynamicColors = mutableStateOf(false)

    private val _isLoaded = mutableStateOf(false)
    override val isLoaded: State<Boolean> = _isLoaded

    init {
        scope.launch {
            combine(
                settingsRepository.themeModeFlow,
                settingsRepository.useDynamicColorsFlow,
            ) { mode, dynamicColors ->
                mode to dynamicColors
            }
                .catch { _isLoaded.value = true }
                .collect { (mode, dynamicColors) ->
                    themeMode.value = mode
                    useDynamicColors.value = dynamicColors
                    _isLoaded.value = true
                }
        }
    }
}