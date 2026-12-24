package com.desarrollodroide.pagekeeper.ui.feed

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
import com.desarrollodroide.pagekeeper.ui.theme.ShioriTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Closing the "Download failed" dialog forgets the failure. It used to stay set and come back. */
@RunWith(AndroidJUnit4::class)
class DownloadErrorDialogTest {

    @get:Rule
    val rule = createComposeRule()

    /** Closed with Back as much as with "Accept", or it is there again after a rotation. */
    @Test
    fun goingBackFromAFailedDownloadForgetsIt() {
        var error by mutableStateOf<String?>("no ebook")
        rule.setContent { ShioriTheme { DownloadErrorDialog(error = error, onClose = { error = null }) } }

        val dialog = (rule.onNode(isDialog()).fetchSemanticsNode().root as ViewRootForTest).view
        rule.runOnUiThread { dialog.findViewTreeOnBackPressedDispatcherOwner()!!.onBackPressedDispatcher.onBackPressed() }

        rule.runOnIdle { assertNull(error) }
    }

    @Test
    fun acceptingAFailedDownloadForgetsIt() {
        var error by mutableStateOf<String?>("no ebook")
        rule.setContent { ShioriTheme { DownloadErrorDialog(error = error, onClose = { error = null }) } }

        rule.onNodeWithText("Accept").performClick()

        rule.runOnIdle { assertNull(error) }
    }
}
