package com.desarrollodroide.pagekeeper.ui.login

import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.domain.usecase.RefreshTokenUseCase
import com.desarrollodroide.domain.usecase.SendLoginUseCase
import com.desarrollodroide.domain.usecase.SystemLivenessUseCase
import com.desarrollodroide.model.Account
import com.desarrollodroide.model.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify

/**
 * What happens to a login once it has been answered.
 *
 * The repository's flow goes on emitting the stored user for as long as somebody collects it, and
 * this view model lives as long as the app does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelLoginTest {

    private val dispatcher = StandardTestDispatcher()

    private val signedOut = User(session = "", token = "", account = Account())
    private val signedIn = User(session = "session", token = "token", account = Account())

    private val preferences: SettingsPreferenceDataSource = mock<SettingsPreferenceDataSource>().stub {
        on { getUser() } doReturn flowOf(signedOut)
        on { getRememberUser() } doReturn flowOf(Account())
    }

    private val storedUser = MutableStateFlow(signedIn)
    private val loginUseCase: SendLoginUseCase = mock<SendLoginUseCase>().stub {
        on { invoke(any(), any(), any()) } doReturn flow {
            emit(Result.Loading(null))
            emitAll(storedUser.map { Result.Success(it) })
        }
    }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = LoginViewModel(
        settingsPreferenceDataSource = preferences,
        loginUseCase = loginUseCase,
        refreshTokenUseCase = mock<RefreshTokenUseCase>(),
        livenessUseCase = mock<SystemLivenessUseCase>(),
    )

    /**
     * The session expires and "Log in" clears it. The login that had stored it read that as its own
     * answer: the form opened under "The server did not return a session", and everything a logout
     * erases was erased, the server's address included.
     */
    @Test
    fun `a session that ends later is not a failed login`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.sendLogin()
        testScheduler.advanceUntilIdle()
        assertEquals(signedIn, vm.userUiState.value.data)
        vm.clearState()

        storedUser.value = signedOut
        testScheduler.advanceUntilIdle()

        assertEquals(null, vm.userUiState.value.error)
        verify(preferences, never()).resetData()
    }

    /** The pair: a login that really brings no session still says so. */
    @Test
    fun `a login without a session says so`() = runTest(dispatcher) {
        storedUser.value = signedOut
        val vm = viewModel()

        vm.sendLogin()
        testScheduler.advanceUntilIdle()

        assertEquals("The server did not return a session", vm.userUiState.value.error)
        verify(preferences).resetData()
    }
}
