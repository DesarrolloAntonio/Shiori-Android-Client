package com.desarrollodroide.data.repository

import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource

class SettingsRepositoryImpl(
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource
): SettingsRepository {
    override fun getThemeMode() = settingsPreferenceDataSource.getThemeMode()

    override fun getUseDynamicColors() = settingsPreferenceDataSource.getUseDynamicColors()
}
