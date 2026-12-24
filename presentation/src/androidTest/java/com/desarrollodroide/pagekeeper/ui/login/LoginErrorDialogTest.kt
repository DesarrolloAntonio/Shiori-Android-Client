package com.desarrollodroide.pagekeeper.ui.login

import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.desarrollodroide.model.LivenessResponse
import com.desarrollodroide.model.User
import com.desarrollodroide.pagekeeper.ui.components.UiState
import com.desarrollodroide.pagekeeper.ui.theme.ShioriTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * However the error dialog is closed, the form is there afterwards.
 *
 * The form is only drawn when there is no error, and only "Accept" cleared it. Back, or a tap
 * outside, closed the dialog and left an empty screen with nothing on it to touch.
 */
@RunWith(AndroidJUnit4::class)
class LoginErrorDialogTest {

    @get:Rule
    val rule = createComposeRule()

    private var login by mutableStateOf(UiState<User>(idle = false))
    private var liveness by mutableStateOf(UiState<LivenessResponse>(idle = false))

    private fun host() = rule.setContent {
        ShioriTheme {
            LoginContent(
                user = mutableStateOf("qa"),
                password = mutableStateOf("wrong"),
                serverUrl = mutableStateOf("http://test.com"),
                checked = mutableStateOf(false),
                urlErrorState = mutableStateOf(false),
                userErrorState = mutableStateOf(false),
                passwordErrorState = mutableStateOf(false),
                onSuccess = {},
                onClickLoginButton = {},
                onClickTestButton = {},
                // What the view model's clearState does.
                onClearError = {
                    login = UiState(idle = false)
                    liveness = UiState(idle = false)
                },
                onCheckedRememberSessionChange = {},
                loginUiState = login,
                livenessUiState = liveness,
                serverAvailabilityUiState = UiState(idle = true),
                resetServerAvailabilityState = {},
            )
        }
    }

    @Test
    fun goingBackFromALoginErrorReturnsToTheForm() {
        login = UiState(error = WRONG_PASSWORD, idle = false)
        host()
        rule.onNodeWithText(WRONG_PASSWORD).assertExists()

        goBackFromTheDialog()

        rule.onNodeWithText(WRONG_PASSWORD).assertDoesNotExist()
        rule.onNodeWithText("Sign in").assertExists()
    }

    /** This one left the form drawn, but the error stayed set and came back on a rotation. */
    @Test
    fun goingBackFromAServerErrorForgetsIt() {
        liveness = UiState(error = "Can't reach the server", idle = false)
        host()

        goBackFromTheDialog()

        rule.onNodeWithText("Sign in").assertExists()
        rule.runOnIdle { assertNull(liveness.error) }
    }

    /** The pair: "Accept" still does the same. */
    @Test
    fun acceptingALoginErrorReturnsToTheForm() {
        login = UiState(error = WRONG_PASSWORD, idle = false)
        host()

        rule.onNodeWithText("Accept").performClick()

        rule.onNodeWithText(WRONG_PASSWORD).assertDoesNotExist()
        rule.onNodeWithText("Sign in").assertExists()
    }

    /**
     * Back, given to the dialog itself. Espresso's pressBack needs the window to have focus, which
     * a dialog that has just opened does not always have yet: it failed one run in two.
     */
    private fun goBackFromTheDialog() {
        val dialog = (rule.onNode(isDialog()).fetchSemanticsNode().root as ViewRootForTest).view
        rule.runOnUiThread { dialog.findViewTreeOnBackPressedDispatcherOwner()!!.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private companion object {
        const val WRONG_PASSWORD = "username or password do not match"
    }
}
