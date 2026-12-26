package com.desarrollodroide.pagekeeper.ui.feed

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.LoadState
import com.desarrollodroide.pagekeeper.ui.components.UiState
import com.desarrollodroide.pagekeeper.ui.components.error
import com.desarrollodroide.pagekeeper.ui.components.idle
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.mapper.toProtoEntity
import com.desarrollodroide.network.model.SessionDTO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.extensions.removeTrailingSlash
import com.desarrollodroide.domain.usecase.DeleteBookmarkUseCase
import com.desarrollodroide.domain.usecase.DownloadFileUseCase
import com.desarrollodroide.domain.usecase.GetLocalPagingBookmarksUseCase
import com.desarrollodroide.domain.usecase.UpdateBookmarkCacheUseCase
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.Tag
import com.desarrollodroide.model.UpdateCachePayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException
import androidx.paging.cachedIn
import androidx.paging.PagingData
import com.desarrollodroide.data.helpers.SESSION_HAS_BEEN_EXPIRED
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.mapper.toDomainModel
import com.desarrollodroide.data.repository.BookmarkRefresh
import com.desarrollodroide.data.repository.BookmarksRepository
import com.desarrollodroide.data.repository.RequestRefusedException
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.data.repository.TagsRepository
import com.desarrollodroide.data.repository.SyncStatus
import com.desarrollodroide.domain.usecase.DeleteLocalBookmarkUseCase
import com.desarrollodroide.domain.usecase.GetTagsUseCase
import com.desarrollodroide.domain.usecase.GetAllRemoteBookmarksUseCase
import com.desarrollodroide.pagekeeper.ui.components.success
import com.desarrollodroide.pagekeeper.ui.login.NEEDS_SHIORI_1_8
import com.desarrollodroide.pagekeeper.ui.login.messageForUser
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

class FeedViewModel(
    private val bookmarkDatabase: BookmarksDao,
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource,
    private val getTagsUseCase: GetTagsUseCase,
    private val getLocalPagingBookmarksUseCase: GetLocalPagingBookmarksUseCase,
    private val deleteBookmarkUseCase: DeleteBookmarkUseCase,
    private val updateBookmarkCacheUseCase: UpdateBookmarkCacheUseCase,
    private val downloadFileUseCase: DownloadFileUseCase,
    private val getAllRemoteBookmarksUseCase: GetAllRemoteBookmarksUseCase,
    private val deleteLocalBookmarkUseCase: DeleteLocalBookmarkUseCase,
    private val syncManager: SyncWorks,
    private val bookmarksRepository: BookmarksRepository,
    private val tagsRepository: TagsRepository,

    ) : ViewModel() {

    private val _bookmarksUiState = MutableStateFlow(UiState<List<Bookmark>>(idle = true))
    val bookmarksUiState = _bookmarksUiState.asStateFlow()
    private val _downloadUiState = MutableStateFlow(UiState<File>(idle = true))
    val downloadUiState = _downloadUiState.asStateFlow()

    private val _tagsState = MutableStateFlow(UiState<List<Tag>>(idle = true))
    val tagsState = _tagsState.asStateFlow()

    private val _currentBookmark = MutableStateFlow<Bookmark?>(null)
    val currentBookmark = _currentBookmark.asStateFlow()

    private var tagsJob: Job? = null
    private var syncJob: Job? = null
    // Read from DataStore in a coroutine but consumed from composition, so these have to be
    // observable. As plain vars the first frame saw empty strings and never recomposed: the feed's
    // images are built from serverUrl and carry the bearer token, so a cold start that rendered
    // cached rows before the preferences arrived requested them unauthenticated against no host.
    private val _serverUrl = MutableStateFlow("")
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()
    private val _xSessionId = MutableStateFlow("")
    val xSessionId: StateFlow<String> = _xSessionId.asStateFlow()
    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()
    val showBookmarkEditorScreen = mutableStateOf(false)
    // Batch edit. The web calls it that; here it starts on a long press and ends when nothing is
    // selected any more, which is what Android users expect from a list.
    private val _selectedBookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val selectedBookmarks: StateFlow<List<Bookmark>> = _selectedBookmarks.asStateFlow()

    val showDeleteConfirmationDialog = mutableStateOf(false)
    val showEpubOptionsDialog = mutableStateOf(false)
    val showSyncDialog = mutableStateOf(false)
    val bookmarkSelected = mutableStateOf<Bookmark?>(null)
    val bookmarkToDelete = mutableStateOf<Bookmark?>(null)
    val bookmarkToUpdateCache = mutableStateOf<Bookmark?>(null)
    val showOnlyHiddenTag = MutableStateFlow<Boolean>(false)
    val selectedOptionIndex = mutableStateOf(0)

    // The app bar's field writes straight into this and the feed below it re-queries, the way the
    // web does it. There is no separate search screen any more.
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearSearch() {
        _searchQuery.value = ""
    }

    /**
     * Waits for a pause in typing before re-querying, but clears immediately.
     *
     * A uniform debounce would leave the filtered feed on screen for another second after the
     * field is emptied, which reads as the clear button having missed.
     */
    @OptIn(FlowPreview::class)
    private fun debouncedSearchQuery() = _searchQuery
        .debounce { query -> if (query.isEmpty()) 0L else SEARCH_DEBOUNCE_MS }
        .distinctUntilChanged()
    private var isInitialized = false

    /**
     * Whether this account can add, edit, delete or update bookmarks. Shiori takes all of it from an
     * administrator only, and refuses the rest by dropping the connection: the change was retried
     * for minutes and ended in a "Failed" with no reason.
     */
    val canChangeBookmarks: StateFlow<Boolean> = settingsPreferenceDataSource.getUser()
        .map { !it.account.isKnownNotAdmin }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val useTwoPaneLayout: StateFlow<Boolean> = settingsPreferenceDataSource.useTwoPaneLayoutFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val compactView: StateFlow<Boolean> = settingsPreferenceDataSource.compactViewFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val tagToHide: StateFlow<Tag?> = settingsPreferenceDataSource.hideTagFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val selectedTags: StateFlow<List<Tag>> = combine(
        settingsPreferenceDataSource.selectedCategoriesFlow,
        _tagsState
    ) { selectedIds, tagsState ->
        val allTags = tagsState.data ?: emptyList()
        allTags.filter { it.id.toString() in selectedIds }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * How many bookmarks the list is showing, for the header's large count: the same search, tags
     * and hidden tag as [bookmarksState], so a filtered library says how much it filtered down to
     * rather than the total. Null until Room has answered, so the header never flashes a zero on a
     * full library.
     *
     * The repository is only asked once something collects, which keeps view model tests that
     * never draw the header from needing an answer for it.
     */
    val bookmarkCount: StateFlow<Int?> = combine(
        selectedTags,
        showOnlyHiddenTag,
        tagToHide,
        debouncedSearchQuery(),
    ) { selectedTags, showOnlyHidden, hiddenTag, query ->
        CountQuery(selectedTags, showOnlyHidden, hiddenTag, query)
    }.flatMapLatest { (selectedTags, showOnlyHidden, hiddenTag, query) ->
        bookmarksRepository.countBookmarks(
            tags = if (showOnlyHidden) emptyList() else selectedTags,
            searchText = query,
            showOnlyHiddenTag = showOnlyHidden,
            tagToHide = hiddenTag,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The feed, straight from Room.
     *
     * A cold flow, not a MutableStateFlow that a collector pushes into. PagingData is a single
     * shot stream: parked in a StateFlow, the copy the screen is presenting is the one it keeps,
     * and a later one never takes over. That is what left a bookmark showing "pending server
     * processing" after its create had already succeeded and the row had been replaced with the
     * server's real id. Pull to refresh did not clear it either; only relaunching did, because
     * that built a new collector.
     *
     * serverUrl is part of the query rather than read inside it: the images are built from it and
     * it arrives from DataStore after the first frame, so the query has to run again when it does.
     */
    val bookmarksState: Flow<PagingData<Bookmark>> = combine(
        selectedTags,
        showOnlyHiddenTag,
        tagToHide,
        debouncedSearchQuery(),
        _serverUrl,
    ) { selectedTags, showOnlyHidden, hiddenTag, query, serverUrl ->
        FeedQuery(selectedTags, showOnlyHidden, hiddenTag, query, serverUrl)
    }.flatMapLatest { (selectedTags, showOnlyHidden, hiddenTag, query, serverUrl) ->
        getLocalPagingBookmarksUseCase.invoke(
            serverUrl = serverUrl,
            xSession = settingsPreferenceDataSource.getSession(),
            searchText = query,
            tags = if (showOnlyHidden) emptyList() else selectedTags,
            showOnlyHiddenTag = showOnlyHidden,
            tagToHide = hiddenTag
        )
    }.cachedIn(viewModelScope)



    suspend fun initializeIfNeeded() {
        if (!isInitialized) {
            isInitialized = true
            loadInitialData()
        }
    }

    init {
        viewModelScope.launch {
            // Settings can move the session to a new address of the same server (#64). Read only
            // once at start, the feed went on asking the old address for every sync and thumbnail
            // until the app was relaunched. The sync worker can renew the session too, and with the
            // old one every thumbnail came back blank. Empty is a logout, which the login screen
            // handles. The url goes last: it is what makes the images ask.
            settingsPreferenceDataSource.getUser()
                .distinctUntilChanged()
                .collect { user ->
                    if (user.token.isNotEmpty()) _token.value = user.token
                    if (user.session.isNotEmpty()) _xSessionId.value = user.session
                    if (user.account.serverUrl.isNotEmpty()) _serverUrl.value = user.account.serverUrl
                }
        }
        viewModelScope.launch {
            getTagsUseCase.getLocalTags()
                .distinctUntilChanged()
                .collect { localTags ->
                    Log.d(TAG, "Tags updated: ${localTags.size}")
                    if (localTags.isNotEmpty()) {
                        _tagsState.success(localTags)
                    } else {
                        _tagsState.success(emptyList())
                    }
                }
        }
    }

    fun loadInitialData() {
        viewModelScope.launch {
            _serverUrl.value = settingsPreferenceDataSource.getUrl()
            //getLocalTags()
            if (_tagsState.value.data.isNullOrEmpty()) {
                getRemoteTags()
            }
            // An empty database means this is the first run against this account. Only the
            // timestamp is special about it: the sync itself is the same one every later start
            // does, so it is started once, below. Calling it here as well started a second full
            // paginated walk of the server, concurrently with the first, at the exact moment the
            // library is largest to fetch.
            if (bookmarkDatabase.isEmpty()) {
                settingsPreferenceDataSource.setCurrentTimeStamp()
            }
            refreshFeed()
        }
    }

    fun getLocalTags() {
        tagsJob?.cancel()
        tagsJob = viewModelScope.launch {
            getTagsUseCase.getLocalTags()
                .distinctUntilChanged()
                .collect { localTags ->
                    Log.d(TAG, "Tags updated: ${localTags.size}")
                    if (localTags.isNotEmpty()) {
                        _tagsState.success(localTags)
                    } else {
                        _tagsState.success(emptyList())
                    }
                }
        }
    }

    /**
     * Walks every page of the server and writes them as they arrive.
     *
     * A sync already in flight is left to finish rather than joined by a second one. Pull to
     * refresh, editing a bookmark, adding tags to a selection and the initial load all land here,
     * and each one walks the whole library, so overlapping calls mean duplicate requests and two
     * writers on the same tables.
     */
    private fun retrieveAllRemoteBookmarks() {
        if (syncJob?.isActive == true) {
            Log.v(TAG, "Sync already running, not starting another")
            return
        }
        Log.v(TAG, "Syncing bookmarks")
        syncJob = viewModelScope.launch {
            getAllRemoteBookmarksUseCase.invoke(
                serverUrl = _serverUrl.value,
                xSession = settingsPreferenceDataSource.getSession()
            ).collect { result ->
                result.fold(
                    onSuccess = { status ->
                        when (status) {
                            is SyncStatus.Started -> {
                                Log.v(TAG, "Sync started")
                            }
                            is SyncStatus.InProgress -> {
                                Log.v(TAG, "Sync in progress")
                            }
                            is SyncStatus.Completed -> {
                                Log.v(TAG, "Sync completed")
                            }
                            is SyncStatus.Error -> {
                                Log.v(TAG, "Sync error")
                                if (status.error is Result.ErrorType.SessionExpired) {
                                    Log.v(TAG, "Session expired")
                                }
                                handleSyncError(status.error)
                            }
                            SyncStatus.Started -> { }
                        }
                    },
                    onFailure = { throwable ->
                        _bookmarksUiState.error(errorMessage = throwable.message.toString())
                    }
                )
            }
        }
    }

    private fun handleSyncError(error: Result.ErrorType) {
        if (error is Result.ErrorType.SessionExpired) {
            _bookmarksUiState.error(errorMessage = SESSION_HAS_BEEN_EXPIRED)
        } else {
            Log.e(TAG, "Sync failed: ${error.throwable?.message ?: error.message}")
            // Said out loud: the refresh spinner stops on a timer either way, so a failure that
            // only logged read as a refresh that had worked.
            _transientMessage.value = when (error) {
                is Result.ErrorType.IOError -> "Could not refresh: the server could not be reached"
                is Result.ErrorType.HttpError -> "Could not refresh: the server answered HTTP ${error.statusCode}"
                else -> "Could not refresh: ${error.throwable?.message ?: "unknown error"}"
            }
        }
    }

    fun refreshFeed() {
        retrieveAllRemoteBookmarks()
    }

    /**
     * Brings one bookmark up to date without touching the rest.
     *
     * What the pending banner offers. A full sync would walk every page of the server to learn
     * about a single card; this is one request. Room is the source of truth for the feed, so
     * writing the fresh row is all that is needed for the card to redraw.
     */
    fun refreshBookmark(bookmark: Bookmark) {
        if (bookmark.id in _refreshingBookmarks.value) return
        viewModelScope.launch {
            _refreshingBookmarks.update { it + bookmark.id }
            try {
                // An outcome that changes nothing on screen has to say so, or the button reads as
                // dead. Only a stored copy goes without a message: the card updates from Room.
                runCatching {
                    bookmarksRepository.refreshBookmark(
                        // Read now: the sync worker may have signed in again since the list opened,
                        // and with the old session this would ask for a login nobody needs.
                        xSession = settingsPreferenceDataSource.getSession(),
                        serverUrl = _serverUrl.value,
                        bookmark = bookmark,
                    )
                }.onSuccess { refreshed ->
                    when (refreshed) {
                        // The dialog a sync shows, with its way to the login.
                        BookmarkRefresh.SessionExpired ->
                            _bookmarksUiState.error(errorMessage = SESSION_HAS_BEEN_EXPIRED)

                        is BookmarkRefresh.Refused ->
                            _transientMessage.value = "Could not check: the server answered HTTP ${refreshed.statusCode}"

                        BookmarkRefresh.NotOnServer ->
                            _transientMessage.value = "The server does not have this bookmark yet"

                        // Nothing was written over the edit, and the card updates once it uploads.
                        BookmarkRefresh.WaitingForUpload ->
                            _transientMessage.value = "This bookmark has an edit waiting to upload. It updates once that is sent"

                        // Asked, and the server has it with nothing on it. That is as much as can
                        // ever be learned: it may be mid scrape or it may be a page it can never
                        // read, and nothing in the response distinguishes them. Stop offering to
                        // ask again, so the banner cannot sit there for ever the way it did on
                        // https://aaaa.pd. A sync that later brings real metadata clears the card
                        // on its own.
                        is BookmarkRefresh.Stored -> if (refreshed.bookmark.isPendingServerProcessing) {
                            _settledEmptyBookmarks.update { it + bookmark.id }
                            _transientMessage.value = "The server has nothing for this one"
                        }
                    }
                }.onFailure {
                    Log.e(TAG, "Could not refresh bookmark ${bookmark.id}", it)
                    _transientMessage.value = "Could not reach the server"
                }
            } finally {
                _refreshingBookmarks.update { it - bookmark.id }
            }
        }
    }

    /** Bookmarks with a check in flight, so their banner can show it is doing something. */
    private val _refreshingBookmarks = MutableStateFlow<Set<Int>>(emptySet())
    val refreshingBookmarks: StateFlow<Set<Int>> = _refreshingBookmarks.asStateFlow()

    /**
     * Bookmarks the server has already been asked about and had nothing for.
     *
     * Their banner comes down: there is nothing more to ask. Kept for the session rather than
     * stored, because a later sync that brings real metadata settles it properly and a restart
     * costs one more tap at worst.
     */
    private val _settledEmptyBookmarks = MutableStateFlow<Set<Int>>(emptySet())
    val settledEmptyBookmarks: StateFlow<Set<Int>> = _settledEmptyBookmarks.asStateFlow()

    private val _transientMessage = MutableStateFlow<String?>(null)
    val transientMessage: StateFlow<String?> = _transientMessage.asStateFlow()

    fun consumeTransientMessage() {
        _transientMessage.value = null
    }

    fun getRemoteTags() {
        tagsJob?.cancel()
        tagsJob =  viewModelScope.launch {
            getTagsUseCase.invoke(
                serverUrl = _serverUrl.value,
                token = settingsPreferenceDataSource.getToken(),
            )
                .distinctUntilChanged()
                .collect() { result ->
                when (result) {
                    is Result.Error -> {
                        Log.v(TAG, "Error getting tags: ${result.error?.message}")
                    }
                    is Result.Loading -> {
                        Log.v(TAG, "Loading, updating tags from cache...")
                        _tagsState.success(result.data)
                    }
                    is Result.Success -> {
                        Log.v(TAG, "Tags loaded successfully.")
                        _tagsState.success(result.data)
                    }
                }
            }
        }
    }

    fun handleLoadState(loadState: LoadState) {
        if (loadState is LoadState.Error) {
            _bookmarksUiState.update { currentState ->
                currentState.copy(isLoading = false, error = loadState.error.message)
            }
        }
    }

    fun updateBookmarkCache(
        keepOldTitle: Boolean,
        updateArchive: Boolean,
        updateEbook: Boolean,
    ) {
        val updateCachePayload = UpdateCachePayload(
            ids = listOf(bookmarkToUpdateCache.value?.id ?: -1),
            createArchive = updateArchive,
            createEbook = updateEbook,
            keepMetadata = keepOldTitle,
            skipExist = false
        )

        viewModelScope.launch {
            updateBookmarkCacheUseCase.invoke(
                bookmark = bookmarkToUpdateCache.value ?: return@launch,
                updateCachePayload = updateCachePayload
            )
        }
    }

    /** Dismisses an ordinary feed error, so the next failure can show its own dialog. */
    fun clearError() {
        _bookmarksUiState.value = _bookmarksUiState.value.copy(error = null)
    }

    fun resetData() {
        isInitialized = false
        // Left running, it kept the next account's first sync from starting: only one runs at a time.
        syncJob?.cancel()
        _bookmarksUiState.idle(true)
        // This view model outlives a logout, so the next account opened the feed with the
        // previous one's search still typed in, and read "No bookmarks yet" over its library.
        clearSearch()
        // The same with "Hidden tag" chosen: an account that hides none has nothing to show there.
        showOnlyHiddenTag.value = false
        selectedOptionIndex.value = 0
        clearSelection()
        viewModelScope.launch {
            settingsPreferenceDataSource.saveUser(
                password = "",
                session = SessionDTO(null, null, null).toProtoEntity(),
                serverUrl = ""
            )
        }
    }

    fun getUrl(bookmark: Bookmark) =
        if (bookmark.public == 1) "${_serverUrl.value.removeTrailingSlash()}/bookmark/${bookmark.id}/content" else {
            bookmark.url
        }

    fun getEpubUrl(bookmark: Bookmark) =
        "${_serverUrl.value.removeTrailingSlash()}/bookmark/${bookmark.id}/ebook"

    fun deleteBookmark(bookmark: Bookmark) {
        viewModelScope.launch {
            deleteBookmarkUseCase.invoke(bookmark = bookmark)
        }
    }

    fun toggleSelection(bookmark: Bookmark) {
        _selectedBookmarks.update { current ->
            if (current.any { it.id == bookmark.id }) {
                current.filterNot { it.id == bookmark.id }
            } else {
                current + bookmark
            }
        }
    }

    fun clearSelection() {
        _selectedBookmarks.value = emptyList()
    }

    /**
     * Adds tags to everything selected.
     *
     * Two things about the endpoint. It links tag ids rather than names, so a tag the user typed
     * that does not exist yet has to be created first. And it *sets* a bookmark's tags rather than
     * adding to them, so each bookmark is sent the union of what it already has and what was asked
     * for. Sending only the new ids is how this was first written, and it stripped three tags off a
     * bookmark on the live server before it was caught.
     *
     * One bookmark that fails does not stop the rest. Those left without the tags stay selected,
     * so the user can see which they are and try again.
     */
    fun addTagsToSelected(tagNames: List<String>) {
        val selected = _selectedBookmarks.value
        if (selected.isEmpty() || tagNames.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            // The server does not know a temporary id. These do not stay selected either: the upload
            // gives the card another id, and what was left selected would match nothing on screen.
            val (waiting, uploaded) = selected.partition { it.isTemporaryId }

            val known = _tagsState.value.data.orEmpty().filter { it.id > 0 }.associateBy { it.name.lowercase() }
            val newTagIds = if (uploaded.isEmpty()) emptyList() else tagNames.map { name ->
                known[name]?.id ?: createTag(name).let { result ->
                    result.data?.id ?: run {
                        reportUntagged(uploaded, result.error) { reason ->
                            "Could not create the tag \"$name\". $reason No bookmark was changed."
                        }
                        return@launch
                    }
                }
            }

            val failed = mutableListOf<Bookmark>()
            var error: Result.ErrorType? = null
            for ((index, bookmark) in uploaded.withIndex()) {
                val failure = addTags(bookmark, newTagIds, known) ?: continue
                failed += bookmark
                error = error ?: failure
                if (failure is Result.ErrorType.IOError || failure is Result.ErrorType.SessionExpired) {
                    // The rest would get the same answer, after the same wait.
                    error = failure
                    failed += uploaded.drop(index + 1)
                    break
                }
            }

            val added = uploaded.size - failed.size
            // The tag list still has to come back from the server, because tags typed here
            // may not have existed before. The bookmarks themselves do not: the repository
            // writes each one to Room as it is tagged.
            if (added > 0) getRemoteTags()
            if (added == selected.size) return@launch
            reportUntagged(failed, error) { reason ->
                listOf(
                    "Tags added to $added of ${selected.size} bookmarks.",
                    when (waiting.size) {
                        0 -> ""
                        1 -> "1 has not been uploaded yet, try it again later."
                        else -> "${waiting.size} have not been uploaded yet, try them again later."
                    },
                    if (failed.isEmpty()) "" else "$reason The ones left are still selected.",
                ).filter { it.isNotEmpty() }.joinToString(" ")
            }
        }
    }

    /** What went wrong, or null once the server has the tags. */
    private suspend fun addTags(
        bookmark: Bookmark,
        newTagIds: List<Int>,
        known: Map<String, Tag>,
    ): Result.ErrorType? = try {
        // The endpoint sets the whole list, so a tag left out of it is taken off on the server. One
        // typed offline (-1) is not there yet, and the edit waiting to upload takes it. One with 0 is:
        // earlier versions stored it without its id, so it is looked up or the bookmark is left alone.
        val currentTagIds = bookmark.tags.filter { it.id >= 0 }.map { tag ->
            tag.id.takeIf { it > 0 } ?: known[tag.name.lowercase()]?.id
                ?: error("Refresh the library first: the tag \"${tag.name}\" is not on this device yet")
        }
        bookmarksRepository.addTagsToBookmarks(
            token = settingsPreferenceDataSource.getToken(),
            serverUrl = _serverUrl.value,
            bookmarkIds = listOf(bookmark.id),
            tagIds = (currentTagIds + newTagIds).distinct(),
        )
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Could not add tags to bookmark ${bookmark.id}", e)
        when {
            e.message == SESSION_HAS_BEEN_EXPIRED -> Result.ErrorType.SessionExpired(e, e.message)
            e is RequestRefusedException -> Result.ErrorType.HttpError(e, e.statusCode, e.message)
            e is IOException -> Result.ErrorType.IOError(e)
            else -> Result.ErrorType.Unknown(e)
        }
    }

    /** Leaves [bookmarks] selected again and says why, or offers the login if that is what it takes. */
    private fun reportUntagged(
        bookmarks: List<Bookmark>,
        error: Result.ErrorType?,
        message: (reason: String) -> String,
    ) {
        // Something selected meanwhile is what the user is doing now.
        _selectedBookmarks.update { current -> current.ifEmpty { bookmarks } }
        _bookmarksUiState.error(
            errorMessage = if (error is Result.ErrorType.SessionExpired) {
                SESSION_HAS_BEEN_EXPIRED
            } else {
                message(error.messageForUser(missingRoute = NEEDS_SHIORI_1_8).trimEnd('.') + ".")
            }
        )
    }

    private suspend fun createTag(name: String): Result<Tag?> =
        tagsRepository.createTag(
            token = settingsPreferenceDataSource.getToken(),
            serverUrl = _serverUrl.value,
            name = name,
        ).last()

    /**
     * Deletes everything selected, one call each.
     *
     * The API takes a list of ids, but the local side of a delete is per bookmark, so this reuses
     * the single delete rather than growing a second path that would have to be kept in step.
     */
    fun deleteSelected() {
        val selected = _selectedBookmarks.value
        clearSelection()
        selected.forEach { deleteLocalBookmark(it) }
    }

    /** Same reasoning as deleteSelected: reuse the single bookmark path once per selection. */
    fun updateCacheForSelected(
        keepOldTitle: Boolean,
        updateArchive: Boolean,
        updateEbook: Boolean,
    ) {
        // The server does not know a temporary id, which is why a card has no "Update" until then.
        val (waiting, uploaded) = _selectedBookmarks.value.partition { it.isTemporaryId }
        clearSelection()
        if (waiting.isNotEmpty()) {
            _transientMessage.value = if (waiting.size == 1) {
                "1 not uploaded yet, so it was not updated"
            } else {
                "${waiting.size} not uploaded yet, so they were not updated"
            }
        }
        uploaded.forEach { bookmark ->
            viewModelScope.launch {
                updateBookmarkCacheUseCase.invoke(
                    bookmark = bookmark,
                    updateCachePayload = UpdateCachePayload(
                        ids = listOf(bookmark.id),
                        createArchive = updateArchive,
                        createEbook = updateEbook,
                        keepMetadata = keepOldTitle,
                        skipExist = false,
                    ),
                )
            }
        }
    }

    fun deleteLocalBookmark(bookmark: Bookmark) {
        viewModelScope.launch {
            deleteLocalBookmarkUseCase(bookmark).collect { result ->
                if (result is Result.Success) {
                    deleteBookmark(bookmark = bookmark)
                    // TODO
                } else if (result is Result.Error){
                    Log.v(TAG, "Error deleting local bookmark: ${result.error?.message}")
                    _bookmarksUiState.error(
                        errorMessage = result.error?.message ?: "Unknown error"
                    )
                }
            }
        }
    }

    fun downloadFile(
        bookmark: Bookmark,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val sessionId = settingsPreferenceDataSource.getSession()
            _downloadUiState.value = UiState(isLoading = true)
            try {
                val downloadedFile =
                    downloadFileUseCase.execute(getEpubUrl(bookmark), bookmark.title, sessionId)
                _downloadUiState.value = UiState(data = downloadedFile)
                showEpubOptionsDialog.value = true
            } catch (e: Exception) {
                if (e.message == SESSION_HAS_BEEN_EXPIRED) {
                    // The dialog a sync shows, with its way to the login.
                    _downloadUiState.value = UiState()
                    _bookmarksUiState.error(errorMessage = SESSION_HAS_BEEN_EXPIRED)
                } else {
                    _downloadUiState.value = UiState(error = e.message)
                }
            }
        }
    }

    /** Left set, the dialog came back on every rotation and every return to the list. */
    fun clearDownloadError() {
        _downloadUiState.value = _downloadUiState.value.copy(error = null)
    }

    fun getServerUrl(): String = _serverUrl.value

    fun addSelectedTag(tag: Tag) {
        viewModelScope.launch {
            val currentTags = selectedTags.value
            if (tag !in currentTags) {
                settingsPreferenceDataSource.addSelectedCategory(tag)
            }
        }
    }

    fun removeSelectedTag(tag: Tag) {
        viewModelScope.launch {
            settingsPreferenceDataSource.removeSelectedCategory(tag)
        }
    }

    /**
     * The library narrowed to this one tag, whatever was applied before. What tapping a tag means,
     * in the Tags screen and on a card.
     *
     * Writes the selection outright rather than going through [addSelectedTag]: that one reads
     * [selectedTags], which is not being collected while the Tags screen is up, and so can be stale.
     * The hidden-tag view ignores the selection, so it is turned off too.
     */
    fun showOnlyTag(tag: Tag) {
        showOnlyHiddenTag.value = false
        viewModelScope.launch {
            settingsPreferenceDataSource.setSelectedCategories(listOf(tag.id.toString()))
        }
        // [selectedTags] looks the id up in the list of tags. A sync brings bookmarks, not that
        // list, so a card can carry a tag made elsewhere that is not in it yet.
        if (_tagsState.value.data.orEmpty().none { it.id == tag.id }) getRemoteTags()
    }

    /** Back to the whole library: no search, no tags, out of the hidden tag view. */
    fun clearFilters() {
        clearSearch()
        showOnlyHiddenTag.value = false
        resetTags()
    }

    fun resetTags() {
        viewModelScope.launch {
            settingsPreferenceDataSource.setSelectedCategories(emptyList())
        }
    }

    fun getPendingWorks() =
        syncManager.getPendingJobs()

    fun retryAllPendingJobs() {
        viewModelScope.launch {
            syncManager.retryAllPendingJobs()
        }
    }

    fun loadBookmarkById(id: Int) {
        viewModelScope.launch {
            _currentBookmark.value = bookmarkDatabase.getBookmarkById(id)?.toDomainModel()
        }
    }

    private companion object {
        const val TAG = "FeedViewModel"
        const val SEARCH_DEBOUNCE_MS = 300L
    }
}

/** The four things that decide which bookmarks the feed shows. */
private data class CountQuery(
    val selectedTags: List<Tag>,
    val showOnlyHiddenTag: Boolean,
    val tagToHide: Tag?,
    val query: String,
)

private data class FeedQuery(
    val selectedTags: List<Tag>,
    val showOnlyHiddenTag: Boolean,
    val tagToHide: Tag?,
    val searchText: String,
    val serverUrl: String,
)
