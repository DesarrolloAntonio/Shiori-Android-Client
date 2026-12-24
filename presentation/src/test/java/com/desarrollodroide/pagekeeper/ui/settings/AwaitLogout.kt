package com.desarrollodroide.pagekeeper.ui.settings

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope

/**
 * Waits for a logout that has been started on [viewModel] to end.
 *
 * It clears the image cache on Dispatchers.IO, which the test scheduler does not drive, so
 * advanceUntilIdle returns with the logout half done. Checking there passed or failed depending on
 * which thread was first. Worse, what was left came back to Main after the test had reset it, and
 * the exception was reported against whichever test ran next.
 *
 * runTest does wait, in real time, for the test's own body: hence a suspending wait for the result,
 * which the view model publishes last.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.awaitLogout(viewModel: SettingsViewModel) {
    viewModel.logoutUiState.first { it.data != null || it.error != null }
    testScheduler.advanceUntilIdle()
}
