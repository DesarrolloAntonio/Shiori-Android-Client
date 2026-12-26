package com.desarrollodroide.pagekeeper.ui.bookmarkeditor

import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.domain.usecase.AddBookmarkUseCase
import com.desarrollodroide.model.Account
import com.desarrollodroide.model.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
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
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub

/**
 * Saving a shared link without asking. The activity closes as soon as it is done, which ends the
 * view model's scope, and a rotation runs its onCreate again with the same link.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoAddBookmarkTest {

    private val dispatcher = StandardTestDispatcher()
    private var saved = 0

    private val addBookmark = mock<AddBookmarkUseCase>().stub {
        onBlocking { invoke(any()) } doSuspendableAnswer { delay(100); saved++; Unit }
    }
    private val settings = mock<SettingsPreferenceDataSource>().stub {
        onBlocking { getUrl() } doReturn "http://test.com"
        on { makeArchivePublicFlow } doReturn flowOf(false)
        on { createEbookFlow } doReturn flowOf(false)
        on { createArchiveFlow } doReturn flowOf(false)
        on { autoAddBookmarkFlow } doReturn flowOf(true)
    }

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = BookmarkViewModel(
        bookmarkDatabase = mock<BookmarksDao>().stub { on { getAll() } doReturn flowOf(emptyList()) },
        bookmarkAdditionUseCase = addBookmark,
        bookmarksRepository = mock(),
        editBookmarkUseCase = mock(),
        userPreferences = settings,
        settingsPreferenceDataSource = settings,
    )

    /** It used to end before the save had, so the activity could close on a link not stored yet. */
    @Test
    fun `adding automatically is not over until the bookmark is saved`() = runTest(dispatcher) {
        viewModel().autoAddBookmark("https://example.com", "Example").join()

        assertEquals(1, saved)
    }

    @Test
    fun `a screen recreated while it saves does not save the link twice`() = runTest(dispatcher) {
        val viewModel = viewModel()

        viewModel.autoAddBookmark("https://example.com", "Example")
        viewModel.autoAddBookmark("https://example.com", "Example").join()
        testScheduler.advanceUntilIdle()

        assertEquals(1, saved)
    }

    private fun signedInAs(id: Int, owner: Boolean) = settings.stub {
        on { getUser() } doReturn flowOf(
            User(
                session = "s", token = "t",
                account = Account(id = id, userName = "qa", password = "", owner = owner, serverUrl = "http://test.com"),
            )
        )
    }

    /** Shiori drops the connection on it, and the link ended in a "Failed" minutes after "Bookmark saved". */
    @Test
    fun `an account that is not an administrator cannot add a bookmark`() = runTest(dispatcher) {
        signedInAs(id = 3, owner = false)

        assertEquals(false, viewModel().canAddBookmarks())
    }

    @Test
    fun `an administrator can, and so can an account that is not known`() = runTest(dispatcher) {
        listOf(1 to true, -1 to false).forEach { (id, owner) ->
            signedInAs(id, owner)

            assertEquals(true, viewModel().canAddBookmarks(), "id $id, owner $owner")
        }
    }
}
