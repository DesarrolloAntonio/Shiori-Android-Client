package com.desarrollodroide.pagekeeper.ui.readablecontent

import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarkHtmlDao
import com.desarrollodroide.data.local.room.entity.BookmarkHtmlEntity
import com.desarrollodroide.domain.usecase.GetBookmarkReadableContentUseCase
import com.desarrollodroide.model.ReadableContent
import com.desarrollodroide.model.ReadableMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import java.io.IOException

/** Which article the reader ends up showing, and what it keeps for reading offline. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadableContentLoadTest {

    private val dispatcher = StandardTestDispatcher()

    private val preferences = mock<SettingsPreferenceDataSource>().stub {
        onBlocking { getUrl() } doReturn "http://test.com"
        onBlocking { getToken() } doReturn "token"
        on { getThemeMode() } doReturn ThemeMode.AUTO
    }

    /** The articles kept on the device, by bookmark. */
    private val saved = mutableMapOf<Int, String>()
    private val htmlDao = mock<BookmarkHtmlDao>().stub {
        onBlocking { insertOrUpdate(any()) } doAnswer {
            val row = it.getArgument<BookmarkHtmlEntity>(0)
            saved[row.id] = row.readableContentHtml
        }
        onBlocking { getBookmarkHtml(any()) } doAnswer {
            val id = it.getArgument<Int>(0)
            saved[id]?.let { html -> BookmarkHtmlEntity(id = id, url = "", readableContentHtml = html) }
        }
    }

    private val useCase = mock<GetBookmarkReadableContentUseCase>()

    private fun article(html: String): Result<ReadableContent> =
        Result.Success(ReadableContent(ok = true, message = ReadableMessage(content = "", html = html)))

    private val unreachable: Result<ReadableContent> = Result.Error(Result.ErrorType.IOError(IOException("refused")))

    private fun serverAnswers(bookmarkId: Int, answer: Result<ReadableContent>, after: Long = 0) = useCase.stub {
        on { invoke(any(), any(), eq(bookmarkId)) } doReturn flow {
            emit(Result.Loading(null))
            delay(after)
            emit(answer)
        }
    }

    private fun viewModel() = ReadableContentViewModel(
        settingsPreferenceDataSource = preferences,
        getBookmarkReadableContentUseCase = useCase,
        bookmarksDao = mock(),
        bookmarkHtmlDao = htmlDao,
    )

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    /**
     * Beside the list, on a tablet, one view model serves every bookmark. Picking a second one
     * before the first had loaded let the slower answer win: the first article, under the second's
     * title and buttons.
     */
    @Test
    fun `a slow article does not replace the one picked after it`() = runTest(dispatcher) {
        serverAnswers(1, article("first"), after = 1_000)
        serverAnswers(2, article("second"), after = 100)
        val vm = viewModel()

        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceTimeBy(50)
        vm.load(bookmarkId = 2, bookmarkUrl = "http://a.com/2")
        advanceUntilIdle()

        assertEquals("second", vm.readableContentState.value.data?.html)
    }

    @Test
    fun `a slow failure does not replace the article picked after it`() = runTest(dispatcher) {
        serverAnswers(1, unreachable, after = 1_000)
        serverAnswers(2, article("second"), after = 100)
        val vm = viewModel()

        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceTimeBy(50)
        vm.load(bookmarkId = 2, bookmarkUrl = "http://a.com/2")
        advanceUntilIdle()

        assertNull(vm.readableContentState.value.error)
        assertEquals("second", vm.readableContentState.value.data?.html)
    }

    /** The article on screen belongs to the last bookmark, so it goes as soon as another is picked. */
    @Test
    fun `picking another bookmark takes the old article away at once`() = runTest(dispatcher) {
        serverAnswers(1, article("first"))
        serverAnswers(2, article("second"), after = 100)
        val vm = viewModel()
        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceUntilIdle()

        vm.load(bookmarkId = 2, bookmarkUrl = "http://a.com/2")

        assertTrue(vm.readableContentState.value.isLoading)
        assertNull(vm.readableContentState.value.data)
    }

    /**
     * A dead link, a pdf: Shiori answers 200 with nothing in it. The reader drew a blank page, and
     * kept the blank, so offline it was blank again.
     */
    @Test
    fun `a page with no article says so and saves nothing`() = runTest(dispatcher) {
        serverAnswers(1, article(""))
        val vm = viewModel()

        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceUntilIdle()

        assertEquals("The server found no article on this page. Open the original to read it.", vm.readableContentState.value.error)
        assertTrue(saved.isEmpty(), "saved: $saved")
    }

    /** The server can lose an article it had, when "Update" finds the page gone. The copy is what is left. */
    @Test
    fun `an article the server lost is read from the saved copy`() = runTest(dispatcher) {
        saved[1] = "saved earlier"
        serverAnswers(1, article(" \n"))
        val vm = viewModel()

        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceUntilIdle()

        assertEquals("saved earlier", vm.readableContentState.value.data?.html)
        assertEquals("saved earlier", saved[1])
    }

    /** Blanks that earlier versions saved are still on the device. */
    @Test
    fun `a blank copy does not count as one`() = runTest(dispatcher) {
        saved[1] = ""
        serverAnswers(1, unreachable)
        val vm = viewModel()

        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceUntilIdle()

        assertEquals("No local content available", vm.readableContentState.value.error)
    }

    /** The pair: an article is shown, and saved for reading offline. */
    @Test
    fun `an article is shown and saved`() = runTest(dispatcher) {
        serverAnswers(1, article("<p>text</p>"))
        val vm = viewModel()

        vm.load(bookmarkId = 1, bookmarkUrl = "http://a.com/1")
        advanceUntilIdle()

        assertEquals("<p>text</p>", vm.readableContentState.value.data?.html)
        assertEquals("<p>text</p>", saved[1])
    }
}
