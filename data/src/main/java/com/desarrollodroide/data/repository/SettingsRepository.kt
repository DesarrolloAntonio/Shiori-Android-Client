package com.desarrollodroide.data.repository

import com.desarrollodroide.data.helpers.ThemeMode

interface SettingsRepository {
    fun getThemeMode(): ThemeMode

    fun getUseDynamicColors(): Boolean
}
