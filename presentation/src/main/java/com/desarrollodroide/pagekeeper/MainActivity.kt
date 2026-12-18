package com.desarrollodroide.pagekeeper

import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import com.desarrollodroide.pagekeeper.extensions.openUrlInBrowser
import com.desarrollodroide.pagekeeper.extensions.shareEpubFile
import com.desarrollodroide.pagekeeper.extensions.shareText
import com.desarrollodroide.pagekeeper.helpers.ThemeManager
import com.desarrollodroide.pagekeeper.navigation.Navigation
import com.desarrollodroide.pagekeeper.ui.bookmarkeditor.BookmarkEditorActivity
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {

    private val themeManager: ThemeManager by inject()

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Draw behind the system bars and let them take their colour from the content underneath.
        // This replaces the old `window.statusBarColor` write in ShioriTheme, which is deprecated
        // and a no-op from Android 15 onwards.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Hold the first frame briefly while DataStore delivers the user's saved theme so the UI
        // doesn't flash the default theme before applying light/dark/dynamic colors.
        val contentView: View = findViewById(android.R.id.content)
        contentView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (themeManager.isLoaded.value) {
                        contentView.viewTreeObserver.removeOnPreDrawListener(this)
                        return true
                    }
                    return false
                }
            },
        )

        setContent {
            ComposeSetup(themeManager = themeManager) {
                Navigation(
                    onFinish = {
                        finish()
                    },
                    openUrlInBrowser = {
                        openUrlInBrowser(it)
                    },
                    shareEpubFile = {
                        shareEpubFile(it)
                    },
                    shareText = {
                        shareText(it)
                    },
                    onAddManuallyClick = {
                        startActivity(BookmarkEditorActivity.createManualIntent(this))
                    }
                )
            }
        }
    }
}


