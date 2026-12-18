package com.desarrollodroide.pagekeeper.helpers

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.desarrollodroide.data.helpers.ThemeMode

private val DefaultLoadedState: State<Boolean> = mutableStateOf(true)

interface ThemeManager {
    var themeMode: MutableState<ThemeMode>
    var useDynamicColors: MutableState<Boolean>
    val isLoaded: State<Boolean>
        get() = DefaultLoadedState
}