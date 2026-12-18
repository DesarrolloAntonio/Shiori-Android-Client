package com.desarrollodroide.pagekeeper.helpers

import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.data.repository.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ThemeManagerImplTest {

    @Test
    fun `loads theme preferences asynchronously without calling blocking getters`() = runTest {
        val themeFlow = MutableSharedFlow<ThemeMode>(replay = 1)
        val dynamicFlow = MutableSharedFlow<Boolean>(replay = 1)
        val repository: SettingsRepository = mock()
        whenever(repository.themeModeFlow).thenReturn(themeFlow)
        whenever(repository.useDynamicColorsFlow).thenReturn(dynamicFlow)

        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val themeManager = ThemeManagerImpl(repository, scope)

        assertFalse(themeManager.isLoaded.value)
        assertEquals(ThemeMode.AUTO, themeManager.themeMode.value)
        assertFalse(themeManager.useDynamicColors.value)

        themeFlow.emit(ThemeMode.DARK)
        dynamicFlow.emit(true)
        scope.advanceUntilIdle()

        assertTrue(themeManager.isLoaded.value)
        assertEquals(ThemeMode.DARK, themeManager.themeMode.value)
        assertTrue(themeManager.useDynamicColors.value)

        verify(repository, never()).getThemeMode()
        verify(repository, never()).getUseDynamicColors()
    }

    @Test
    fun `updates theme state when preferences emit new values`() = runTest {
        val themeFlow = MutableSharedFlow<ThemeMode>(replay = 1)
        val dynamicFlow = MutableSharedFlow<Boolean>(replay = 1)
        val repository: SettingsRepository = mock()
        whenever(repository.themeModeFlow).thenReturn(themeFlow)
        whenever(repository.useDynamicColorsFlow).thenReturn(dynamicFlow)

        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val themeManager = ThemeManagerImpl(repository, scope)

        themeFlow.emit(ThemeMode.LIGHT)
        dynamicFlow.emit(false)
        scope.advanceUntilIdle()

        assertEquals(ThemeMode.LIGHT, themeManager.themeMode.value)
        assertFalse(themeManager.useDynamicColors.value)

        themeFlow.emit(ThemeMode.DARK)
        dynamicFlow.emit(true)
        scope.advanceUntilIdle()

        assertEquals(ThemeMode.DARK, themeManager.themeMode.value)
        assertTrue(themeManager.useDynamicColors.value)
    }

    @Test
    fun `marks isLoaded true even if preference flow fails`() = runTest {
        val repository: SettingsRepository = mock()
        whenever(repository.themeModeFlow).thenReturn(flow { throw IOException("disk error") })
        whenever(repository.useDynamicColorsFlow).thenReturn(flow { emit(false) })

        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val themeManager = ThemeManagerImpl(repository, scope)
        scope.advanceUntilIdle()

        assertTrue(themeManager.isLoaded.value)
        assertEquals(ThemeMode.AUTO, themeManager.themeMode.value)
    }
}
