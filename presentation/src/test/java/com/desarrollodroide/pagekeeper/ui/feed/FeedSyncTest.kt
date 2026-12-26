package com.desarrollodroide.pagekeeper.ui.feed

import com.desarrollodroide.common.result.Result as NetworkResult
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.helpers.SESSION_HAS_BEEN_EXPIRED
import com.desarrollodroide.data.repository.BookmarkRefresh
import com.desarrollodroide.data.repository.BookmarksRepository
import com.desarrollodroide.data.repository.RequestRefusedException
import com.desarrollodroide.data.repository.SyncStatus
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.data.repository.TagsRepository
import com.desarrollodroide.domain.usecase.DeleteBookmarkUseCase
import com.desarrollodroide.domain.usecase.DeleteLocalBookmarkUseCase
import com.desarrollodroide.domain.usecase.DownloadFileUseCase
import com.desarrollodroide.domain.usecase.GetAllRemoteBookmarksUseCase
import com.desarrollodroide.domain.usecase.GetLocalPagingBookmarksUseCase
import com.desarrollodroide.domain.usecase.GetTagsUseCase
import com.desarrollodroide.domain.usecase.UpdateBookmarkCacheUseCase
import com.desarrollodroide.model.Account
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.Tag
import com.desarrollodroide.model.User
import androidx.paging.PagingData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.check
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

/**
 * How often the app walks the whole server.
 *
 * Every sync entry point — the initial load, pull to refresh, saving an edit, adding tags to a
 * selection — runs the same full paginated walk of every page. Overlapping them means duplicate
 * requests and two writers on the same tables, and the initial load used to do exactly that.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedSyncTest {

    private val dispatcher = StandardTestDispatcher()

    private var syncCount = 0
    private var databaseEmpty = true

    private val bookmarksDao: BookmarksDao = mock<BookmarksDao>().stub {
        onBlocking { isEmpty() } doAnswer { databaseEmpty }
    }

    private val preferences: SettingsPreferenceDataSource = mock<SettingsPreferenceDataSource>().stub {
        onBlocking { getUrl() } doReturn "http://test.com"
        onBlocking { getToken() } doReturn "token"
        onBlocking { getSession() } doReturn "session"
        on { getUser() } doReturn flowOf(
            User(
                session = "session", token = "token",
                account = Account(userName = "qa", password = "", owner = false, serverUrl = "http://test.com"),
            )
        )
        on { useTwoPaneLayoutFlow } doReturn flowOf(false)
        on { compactViewFlow } doReturn flowOf(false)
        on { hideTagFlow } doReturn flowOf(null)
        on { selectedCategoriesFlow } doReturn flowOf(emptyList())
    }

    private val getTagsUseCase: GetTagsUseCase = mock<GetTagsUseCase>().stub {
        on { getLocalTags() } doReturn flowOf(emptyList())
        on { invoke(any(), any()) } doReturn emptyFlow()
    }

    private val getLocalPagingBookmarksUseCase: GetLocalPagingBookmarksUseCase =
        mock<GetLocalPagingBookmarksUseCase>().stub {
            // tagToHide is nullable and null here, and any() does not match null.
            on { invoke(any(), any(), any(), any(), any(), anyOrNull()) } doReturn flowOf(PagingData.empty())
        }

    /**
     * Counts calls, and takes long enough that a second call made while it runs would overlap
     * rather than tidily follow.
     */
    private val getAllRemoteBookmarksUseCase: GetAllRemoteBookmarksUseCase =
        mock<GetAllRemoteBookmarksUseCase>().stub {
            onBlocking { invoke(any(), any()) } doReturn flow {
                syncCount++
                delay(1_000)
                emit(Result.success(SyncStatus.Completed(0) as SyncStatus))
            }
        }

    private val bookmarksRepository: BookmarksRepository = mock()
    private val downloadFileUseCase: DownloadFileUseCase = mock()
    private val tagsRepository: TagsRepository = mock()
    private val updateBookmarkCacheUseCase: UpdateBookmarkCacheUseCase = mock()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        syncCount = 0
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = FeedViewModel(
        bookmarkDatabase = bookmarksDao,
        settingsPreferenceDataSource = preferences,
        getTagsUseCase = getTagsUseCase,
        getLocalPagingBookmarksUseCase = getLocalPagingBookmarksUseCase,
        deleteBookmarkUseCase = mock<DeleteBookmarkUseCase>(),
        updateBookmarkCacheUseCase = updateBookmarkCacheUseCase,
        downloadFileUseCase = downloadFileUseCase,
        getAllRemoteBookmarksUseCase = getAllRemoteBookmarksUseCase,
        deleteLocalBookmarkUseCase = mock<DeleteLocalBookmarkUseCase>(),
        syncManager = mock<SyncWorks>(),
        bookmarksRepository = bookmarksRepository,
        tagsRepository = tagsRepository,
    )

    /**
     * The regression. An empty database is what first login looks like, and that branch used to
     * start a sync of its own before the shared one below it ran, so the very first start — with
     * the most to download — issued every request twice.
     */
    @Test
    fun `first login syncs once, not twice`() = runTest(dispatcher) {
        databaseEmpty = true

        viewModel().initializeIfNeeded()
        testScheduler.advanceUntilIdle()

        assertEquals(1, syncCount, "first login must walk the server once")
    }

    /**
     * The view model outlives a logout (it sits above the NavHost), and resetData forgot the search.
     * Seen on a device (QA campaign, process 05, A-03): the next account's feed opened with the
     * previous account's search typed in and said "No bookmarks yet" over its library.
     */
    @Test
    fun `logging out forgets what the previous account searched for`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.updateSearchQuery("QA_Acc01")

        vm.resetData()
        testScheduler.advanceUntilIdle()

        assertEquals("", vm.searchQuery.value)
    }

    /**
     * Only one sync runs at a time, so one the previous account left running kept the next
     * account's first sync from starting at all.
     */
    @Test
    fun `the next account's first sync starts although the previous one was still running`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.initializeIfNeeded()
        testScheduler.advanceTimeBy(100)
        assertEquals(1, syncCount)

        vm.resetData()
        vm.initializeIfNeeded()
        testScheduler.advanceUntilIdle()

        assertEquals(2, syncCount)
    }

    /** The pair (R7): a refresh leaves the search as it is. */
    @Test
    fun `refreshing keeps the search`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.updateSearchQuery("QA_Acc01")

        vm.refreshFeed()
        testScheduler.advanceUntilIdle()

        assertEquals("QA_Acc01", vm.searchQuery.value)
    }

    @Test
    fun `a later start also syncs once`() = runTest(dispatcher) {
        databaseEmpty = false

        viewModel().initializeIfNeeded()
        testScheduler.advanceUntilIdle()

        assertEquals(1, syncCount, "a start with a populated cache must still sync once")
    }

    /**
     * Pull to refresh while a sync is running should not start a second walk. Different cause from
     * the first-login bug, same cost.
     */
    @Test
    fun `refreshing while a sync runs does not start another`() = runTest(dispatcher) {
        databaseEmpty = false
        val viewModel = viewModel()

        viewModel.refreshFeed()
        testScheduler.advanceTimeBy(100)
        viewModel.refreshFeed()
        viewModel.refreshFeed()
        testScheduler.advanceUntilIdle()

        assertEquals(1, syncCount, "overlapping refreshes must collapse into the running sync")
    }

    /** Once it has finished, refreshing has to work again. */
    @Test
    fun `refreshing after a sync finishes starts a new one`() = runTest(dispatcher) {
        databaseEmpty = false
        val viewModel = viewModel()

        viewModel.refreshFeed()
        testScheduler.advanceUntilIdle()
        viewModel.refreshFeed()
        testScheduler.advanceUntilIdle()

        assertEquals(2, syncCount, "the guard must not wedge refresh shut once the sync is done")
    }

    /**
     * A refresh that could not reach the server stopped its spinner and said nothing, so it read as
     * a refresh that worked. Seen on a device: the first sync against the test server failed with
     * "unexpected end of stream" and the feed stayed empty without a word.
     */
    @Test
    fun `a refresh that fails says so`() = runTest(dispatcher) {
        getAllRemoteBookmarksUseCase.stub {
            onBlocking { invoke(any(), any()) } doReturn flowOf(
                Result.success(SyncStatus.Error(com.desarrollodroide.common.result.Result.ErrorType.IOError(java.io.IOException("unexpected end of stream"))) as SyncStatus)
            )
        }
        val viewModel = viewModel()

        viewModel.refreshFeed()
        testScheduler.advanceUntilIdle()

        assertEquals("Could not refresh: the server could not be reached", viewModel.transientMessage.value)
    }

    /** The pair (R7): a refresh that completes says nothing. */
    @Test
    fun `a refresh that completes says nothing`() = runTest(dispatcher) {
        val viewModel = viewModel()

        viewModel.refreshFeed()
        testScheduler.advanceUntilIdle()

        assertEquals(null, viewModel.transientMessage.value)
    }

    private fun checkAnswers(answer: BookmarkRefresh) = bookmarksRepository.stub {
        onBlocking { refreshBookmark(any(), any(), any()) } doReturn answer
    }

    /** "Check" said "Could not reach the server" to someone who only had to log in again. */
    @Test
    fun `checking a bookmark with an expired session offers the login`() = runTest(dispatcher) {
        checkAnswers(BookmarkRefresh.SessionExpired)
        val vm = viewModel()

        vm.refreshBookmark(Bookmark.mock())
        testScheduler.advanceUntilIdle()

        assertEquals(SESSION_HAS_BEEN_EXPIRED, vm.bookmarksUiState.value.error)
        assertEquals(null, vm.transientMessage.value)
    }

    /** The pair: a proxy's error is told as one, and asks for no login. */
    @Test
    fun `checking a bookmark the server refuses gives the status`() = runTest(dispatcher) {
        checkAnswers(BookmarkRefresh.Refused(502))
        val vm = viewModel()

        vm.refreshBookmark(Bookmark.mock())
        testScheduler.advanceUntilIdle()

        assertEquals("Could not check: the server answered HTTP 502", vm.transientMessage.value)
        assertEquals(null, vm.bookmarksUiState.value.error)
    }

    /**
     * The sync worker signs in again on its own and stores the new session. With the one read when
     * the list opened, Check would ask for a login that nobody needs.
     */
    @Test
    fun `checking a bookmark uses the session stored now`() = runTest(dispatcher) {
        checkAnswers(BookmarkRefresh.NotOnServer)
        val vm = viewModel()
        vm.initializeIfNeeded()
        testScheduler.advanceUntilIdle()
        preferences.stub { onBlocking { getSession() } doReturn "renewed" }

        vm.refreshBookmark(Bookmark.mock())
        testScheduler.advanceUntilIdle()

        verify(bookmarksRepository).refreshBookmark(eq("renewed"), any(), any())
    }

    /** Closing the dialog left the error set, so it came back on every rotation. */
    @Test
    fun `a failed download is forgotten once its message is closed`() = runTest(dispatcher) {
        downloadFileUseCase.stub { onBlocking { execute(any(), any(), any()) } doAnswer { error("no ebook") } }
        val vm = viewModel()
        vm.downloadFile(Bookmark.mock())
        assertEquals("no ebook", vm.downloadUiState.first { it.error != null }.error)

        vm.clearDownloadError()

        assertEquals(null, vm.downloadUiState.value.error)
    }

    /** The filter goes through the list of tags, so a tag that came in with a sync has to be fetched. */
    @Test
    fun `filtering by a tag that is not in the list yet asks for the list`() = runTest(dispatcher) {
        val vm = viewModel()
        testScheduler.advanceUntilIdle()

        vm.showOnlyTag(Tag(id = 31, name = "from the web"))
        testScheduler.advanceUntilIdle()

        verify(preferences).setSelectedCategories(listOf("31"))
        verify(getTagsUseCase).invoke(any(), any())
    }

    private fun userWith(token: String) = User(
        session = token, token = token,
        account = Account(userName = "qa", password = "", owner = false, serverUrl = "http://test.com"),
    )

    /**
     * The sync worker signs in again on its own while the list is open. The thumbnails went on
     * asking with the session read at the start, and stayed blank until the app was relaunched.
     */
    @Test
    fun `the thumbnails follow the stored session`() = runTest(dispatcher) {
        val stored = MutableStateFlow(userWith("first"))
        preferences.stub { on { getUser() } doReturn stored }
        val vm = viewModel()
        testScheduler.advanceUntilIdle()

        stored.value = userWith("renewed")
        testScheduler.advanceUntilIdle()

        assertEquals("renewed", vm.token.value)
        assertEquals("renewed", vm.xSessionId.value)
    }

    @Test
    fun `the tags are asked for with the session stored now`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.initializeIfNeeded()
        testScheduler.advanceUntilIdle()
        preferences.stub { onBlocking { getToken() } doReturn "renewed" }

        vm.getRemoteTags()
        testScheduler.advanceUntilIdle()

        verify(getTagsUseCase).invoke(any(), eq("renewed"))
    }

    @Test
    fun `tags are added to a selection with the session stored now`() = runTest(dispatcher) {
        tagsRepository.stub {
            on { createTag(any(), any(), any()) } doReturn flowOf(NetworkResult.Success(Tag(id = 7, name = "new")))
        }
        val vm = viewModel()
        vm.initializeIfNeeded()
        testScheduler.advanceUntilIdle()
        preferences.stub { onBlocking { getToken() } doReturn "renewed" }

        vm.toggleSelection(Bookmark.mock())
        vm.addTagsToSelected(listOf("new"))
        testScheduler.advanceUntilIdle()

        verify(tagsRepository).createTag(eq("renewed"), any(), any())
        verify(bookmarksRepository).addTagsToBookmarks(eq("renewed"), any(), any(), any())
    }

    /**
     * The next account has no hidden tag, and "Hidden tag" was still chosen: it opened on an empty
     * list over a full library.
     */
    @Test
    fun `logging out leaves the hidden tag view`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.showOnlyHiddenTag.value = true
        vm.selectedOptionIndex.value = 1

        vm.resetData()
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.showOnlyHiddenTag.value)
        assertEquals(0, vm.selectedOptionIndex.value)
    }

    /** It said the ebook "may not have been generated yet" to someone who had to log in again. */
    @Test
    fun `an ebook asked for with an expired session offers the login`() = runTest(dispatcher) {
        downloadFileUseCase.stub {
            onBlocking { execute(any(), any(), any()) } doAnswer { throw java.io.IOException(SESSION_HAS_BEEN_EXPIRED) }
        }
        val vm = viewModel()

        vm.downloadFile(Bookmark.mock())

        // The download runs on Dispatchers.IO, so either state can be the first to arrive.
        val error = combine(vm.bookmarksUiState, vm.downloadUiState) { feed, download -> feed.error to download }
            .first { (feedError, download) -> !download.isLoading && (feedError != null || download.error != null) }
        assertEquals(SESSION_HAS_BEEN_EXPIRED, error.first)
        assertEquals(null, error.second.error)
    }

    private fun bookmark(id: Int, tags: List<Tag> = emptyList()) = Bookmark.mock().copy(id = id, tags = tags)

    /** Adds the tag "known", id 7, to [bookmarks]. [answer] is what the server does with each id. */
    private fun kotlinx.coroutines.test.TestScope.addTagTo(
        vararg bookmarks: Bookmark,
        answer: (Int) -> Unit = {},
    ): FeedViewModel {
        getTagsUseCase.stub { on { getLocalTags() } doReturn flowOf(listOf(Tag(id = 7, name = "known"))) }
        bookmarksRepository.stub {
            onBlocking { addTagsToBookmarks(any(), any(), any(), any()) } doAnswer {
                answer(it.getArgument<List<Int>>(2).single())
                emptyList()
            }
        }
        val vm = viewModel()
        testScheduler.advanceUntilIdle()
        bookmarks.forEach(vm::toggleSelection)
        vm.addTagsToSelected(listOf("known"))
        testScheduler.advanceUntilIdle()
        return vm
    }

    private val refusal = RequestRefusedException(500, """{"ok":false,"message":{"error":"Failed to update bookmarks"}}""")

    /**
     * It stopped at the first bookmark the server refused and showed the raw answer: the ones after
     * it never got the tag, and nothing told which had.
     */
    @Test
    fun `a bookmark that cannot be tagged does not stop the rest`() = runTest(dispatcher) {
        val vm = addTagTo(bookmark(1), bookmark(2), bookmark(3)) { id -> if (id == 2) throw refusal }

        verify(bookmarksRepository).addTagsToBookmarks(any(), any(), eq(listOf(3)), eq(listOf(7)))
        assertEquals(
            "Tags added to 2 of 3 bookmarks. Failed to update bookmarks. The ones left are still selected.",
            vm.bookmarksUiState.value.error,
        )
        assertEquals(listOf(2), vm.selectedBookmarks.value.map { it.id })
    }

    /** The server does not know its temporary id, and refused it. */
    @Test
    fun `a bookmark still waiting to upload is left out and said`() = runTest(dispatcher) {
        val vm = addTagTo(bookmark(1), bookmark(1_789_385_079))

        verify(bookmarksRepository, never()).addTagsToBookmarks(any(), any(), eq(listOf(1_789_385_079)), any())
        assertEquals(
            "Tags added to 1 of 2 bookmarks. 1 has not been uploaded yet, try it again later.",
            vm.bookmarksUiState.value.error,
        )
        // Its id changes when it uploads: left selected, it would match no card.
        assertEquals(emptyList<Bookmark>(), vm.selectedBookmarks.value)
    }

    /** A tag typed offline has no id of the server's, and one unknown id has the whole set refused. */
    @Test
    fun `a tag that has not been uploaded is not sent`() = runTest(dispatcher) {
        addTagTo(bookmark(1, tags = listOf(Tag(id = 4, name = "a"), Tag(id = -1, name = "typed"))))

        verify(bookmarksRepository).addTagsToBookmarks(any(), any(), any(), eq(listOf(4, 7)))
    }

    /** Every one of them would wait for the same timeout. */
    @Test
    fun `an unreachable server is asked only once`() = runTest(dispatcher) {
        val asked = mutableListOf<Int>()
        val vm = addTagTo(bookmark(1), bookmark(2)) { id -> asked += id; throw java.io.IOException("refused") }

        assertEquals(listOf(1), asked)
        assertEquals(listOf(1, 2), vm.selectedBookmarks.value.map { it.id })
        assertEquals(
            "Tags added to 0 of 2 bookmarks. Can't reach the server. Check the address and your connection. " +
                "The ones left are still selected.",
            vm.bookmarksUiState.value.error,
        )
    }

    @Test
    fun `adding tags with an expired session offers the login`() = runTest(dispatcher) {
        val vm = addTagTo(bookmark(1)) { throw RequestRefusedException(401, SESSION_HAS_BEEN_EXPIRED) }

        assertEquals(SESSION_HAS_BEEN_EXPIRED, vm.bookmarksUiState.value.error)
    }

    /** The pair: when all of them take the tag, nothing is said and the selection ends. */
    @Test
    fun `tags added to every bookmark say nothing`() = runTest(dispatcher) {
        val vm = addTagTo(bookmark(1), bookmark(2))

        assertEquals(null, vm.bookmarksUiState.value.error)
        assertEquals(emptyList<Bookmark>(), vm.selectedBookmarks.value)
    }

    /** Without the tag there is nothing to add, and the reason was not given. */
    @Test
    fun `a tag that cannot be created says why`() = runTest(dispatcher) {
        tagsRepository.stub {
            on { createTag(any(), any(), any()) } doReturn
                flowOf(NetworkResult.Error(NetworkResult.ErrorType.HttpError(statusCode = 502, message = "<html>")))
        }
        val vm = viewModel()
        vm.toggleSelection(bookmark(1))

        vm.addTagsToSelected(listOf("new"))
        testScheduler.advanceUntilIdle()

        assertEquals(
            "Could not create the tag \"new\". The server answered HTTP 502. No bookmark was changed.",
            vm.bookmarksUiState.value.error,
        )
        assertEquals(listOf(1), vm.selectedBookmarks.value.map { it.id })
    }

    /** What is left selected belongs to the account that is leaving. */
    @Test
    fun `logging out ends the selection`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggleSelection(bookmark(1))

        vm.resetData()

        assertEquals(emptyList<Bookmark>(), vm.selectedBookmarks.value)
    }

    private fun signedInAs(id: Int, owner: Boolean) = preferences.stub {
        on { getUser() } doReturn flowOf(
            User(
                session = "session", token = "token",
                account = Account(id = id, userName = "qa", password = "", owner = owner, serverUrl = "http://test.com"),
            )
        )
    }

    /** The server takes "Update" from an administrator only, and it ended in a "Failed" with no reason. */
    @Test
    fun `updating is not offered to an account that is not an administrator`() = runTest(dispatcher) {
        signedInAs(id = 3, owner = false)

        val vm = viewModel()
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.canChangeBookmarks.value)
    }

    @Test
    fun `updating is offered to an administrator, and when the account is not known`() = runTest(dispatcher) {
        listOf(1 to true, -1 to false).forEach { (id, owner) ->
            signedInAs(id, owner)
            val vm = viewModel()
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.canChangeBookmarks.value, "id $id, owner $owner")
        }
    }

    /** A card has no "Update" until it uploads, but the selection sent it, and it could only fail. */
    @Test
    fun `updating a selection leaves out what has not been uploaded`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggleSelection(bookmark(5))
        vm.toggleSelection(bookmark(1_789_385_079))

        vm.updateCacheForSelected(keepOldTitle = true, updateArchive = false, updateEbook = false)
        testScheduler.advanceUntilIdle()

        verify(updateBookmarkCacheUseCase, times(1)).invoke(any(), any())
        verify(updateBookmarkCacheUseCase).invoke(any(), check<Bookmark> { assertEquals(5, it.id) })
        assertEquals("1 not uploaded yet, so it was not updated", vm.transientMessage.value)
    }

    /** Servers before 1.8.0 have no such route, and answer it with a page of their own. */
    @Test
    fun `adding tags on an older server says which one it needs`() = runTest(dispatcher) {
        val vm = addTagTo(bookmark(1)) { throw RequestRefusedException(404, "404 page not found") }

        assertEquals(
            "Tags added to 0 of 1 bookmarks. This needs Shiori 1.8.0 or newer on the server. " +
                "The ones left are still selected.",
            vm.bookmarksUiState.value.error,
        )
    }

    /**
     * Rows stored by an earlier version carry id 0 for a tag the server does have. "Add tags" sets
     * the whole list, so sending it without that tag took it off on the server.
     */
    @Test
    fun `a tag stored without its id is looked up, never dropped`() = runTest(dispatcher) {
        addTagTo(bookmark(1, tags = listOf(Tag(id = 0, name = "Known"), Tag(id = 4, name = "a"))))

        verify(bookmarksRepository).addTagsToBookmarks(any(), any(), any(), eq(listOf(7, 4)))
    }

    @Test
    fun `a bookmark with a tag nobody knows is left alone`() = runTest(dispatcher) {
        val vm = addTagTo(bookmark(1, tags = listOf(Tag(id = 0, name = "made on the web"))))

        verify(bookmarksRepository, never()).addTagsToBookmarks(any(), any(), any(), any())
        assertEquals(
            "Tags added to 0 of 1 bookmarks. Refresh the library first: the tag \"made on the web\" is not on this " +
                "device yet. The ones left are still selected.",
            vm.bookmarksUiState.value.error,
        )
    }
}
