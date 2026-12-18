package com.desarrollodroide.data.repository

import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.model.User
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    suspend fun getUser(): User
    suspend fun getUserName(): Flow<String>

    val userDataStream: Flow<User>
    val themeModeFlow: Flow<ThemeMode>
    val useDynamicColorsFlow: Flow<Boolean>
    fun getThemeMode(): ThemeMode
    suspend fun setThemeMode(themeMode: ThemeMode)

    fun getUseDynamicColors(): Boolean
    suspend fun setUseDynamicColors(useDynamicColors: Boolean)
}