package com.desarrollodroide.pagekeeper.ui.bookmarkeditor

import androidx.lifecycle.Lifecycle
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.local.room.entity.BookmarkEntity
import com.desarrollodroide.data.mapper.toProtoEntity
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.network.model.AccountDTO
import com.desarrollodroide.network.model.SessionDTO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/**
 * The defaults chosen in Settings, in the real activity.
 *
 * They were read the moment the activity opened, before the view model had loaded them, so every
 * one was still false: "Add bookmark automatically" opened the editor instead of saving, and the
 * switches came up off whatever Settings said.
 *
 * Skipped on a device where the app is signed in, because it writes a session of its own.
 */
@RunWith(AndroidJUnit4::class)
class EditorDefaultsTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val koin = GlobalContext.get()
    private val settings: SettingsPreferenceDataSource = koin.get()
    private val bookmarksDao: BookmarksDao = koin.get()
    private val syncWorks: SyncWorks = koin.get()

    private var sessionIsOurs = false

    @Before
    fun setUp() = runBlocking {
        assumeTrue("the app is signed in on this device", settings.getSession().isEmpty())
        sessionIsOurs = true
        settings.saveUser(
            session = SessionDTO(session = "qa-session", token = "qa-token", account = null).toProtoEntity(),
            // Nothing listens there: the queued create has nowhere to go.
            serverUrl = "http://127.0.0.1:9",
            password = "",
        )
        settings.setCreateArchive(true)
        settings.setCreateEbook(false)
        settings.setMakeArchivePublic(false)
    }

    @After
    fun tearDown() = runBlocking {
        if (!sessionIsOurs) return@runBlocking
        syncWorks.cancelAllSyncWorkers()
        settings.resetData()
        settings.setCreateArchive(false)
        settings.setAutoAddBookmark(false)
        bookmarksDao.deleteAll()
    }

    @Test
    fun sharingWithAutomaticAddingOnSavesTheLinkWithTheDefaults() {
        runBlocking { settings.setAutoAddBookmark(true) }

        ActivityScenario.launch<BookmarkEditorActivity>(shareIntent()).use {
            val saved = waitForSavedBookmark()

            assertNotNull("nothing was saved", saved)
            assertEquals(SHARED_URL, saved!!.url)
            assertTrue("saved without the archive Settings asks for", saved.createArchive)
        }
    }

    @Test
    fun sharingWithAutomaticAddingOffOpensTheEditorWithTheDefaults() {
        runBlocking { settings.setAutoAddBookmark(false) }

        ActivityScenario.launch<BookmarkEditorActivity>(shareIntent()).use {
            assertDefaultsShown(title = "Save to Shiori")
            assertTrue(runBlocking { bookmarksDao.getAll().first().isEmpty() })
        }
    }

    @Test
    fun addingALinkByHandStartsFromTheDefaults() {
        ActivityScenario.launch<BookmarkEditorActivity>(BookmarkEditorActivity.createManualIntent(context)).use {
            assertDefaultsShown(title = "Add a link")
        }
    }

    private fun assertDefaultsShown(title: String) {
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(title).assertExists()
        rule.onNode(isToggleable() and hasText("Create archive", substring = true)).assertIsOn()
        rule.onNode(isToggleable() and hasText("Create ebook", substring = true)).assertIsOff()
    }

    private fun waitForSavedBookmark(): BookmarkEntity? = runBlocking {
        withTimeoutOrNull(5_000) {
            while (bookmarksDao.getAll().first().isEmpty()) delay(50)
            bookmarksDao.getAll().first().single()
        }
    }

    private fun shareIntent() = Intent(context, BookmarkEditorActivity::class.java).apply {
        action = Intent.ACTION_SEND
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, SHARED_URL)
    }

    private companion object {
        const val SHARED_URL = "https://example.com/?qa=share"
    }

    /** The editor opened, and what was saved there could only fail. */
    @Test
    fun anAccountThatCannotAddGetsNoEditor() {
        runBlocking {
            settings.setAutoAddBookmark(true)
            settings.saveUser(
                session = SessionDTO(
                    session = "qa-session", token = "qa-token", account = AccountDTO(id = 3, userName = "guest", isOwner = false),
                ).toProtoEntity(),
                serverUrl = "http://127.0.0.1:9",
                password = "",
            )
        }

        listOf(shareIntent(), BookmarkEditorActivity.createManualIntent(context)).forEach { intent ->
            ActivityScenario.launch<BookmarkEditorActivity>(intent).use { scenario ->
                rule.waitUntil(5_000) { scenario.state == Lifecycle.State.DESTROYED }
            }
        }

        assertTrue("a bookmark was stored", runBlocking { bookmarksDao.getAll().first().isEmpty() })
    }
}
