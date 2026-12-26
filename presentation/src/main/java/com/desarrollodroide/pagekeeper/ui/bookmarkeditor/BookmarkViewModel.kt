package com.desarrollodroide.pagekeeper.ui.bookmarkeditor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.domain.usecase.AddBookmarkUseCase
import com.desarrollodroide.domain.usecase.EditBookmarkUseCase
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.EditedField
import com.desarrollodroide.model.Tag
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class BookmarkViewModel(
    bookmarkDatabase: BookmarksDao,
    private val bookmarkAdditionUseCase: AddBookmarkUseCase,
    private val editBookmarkUseCase: EditBookmarkUseCase,
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource,
) : ViewModel() {

    var autoAddBookmark: Boolean = false
        private set

    var makeArchivePublic: Boolean = false
    var createEbook: Boolean = false
    var createArchive: Boolean = false

    private val defaultsLoaded: Job = viewModelScope.launch { initializePreferences() }

    /**
     * Waits for the defaults chosen in Settings. [autoAddBookmark], [createArchive], [createEbook]
     * and [makeArchivePublic] are false until then, whatever Settings says, so the activity has to
     * call this before it decides anything from them or draws the editor.
     */
    suspend fun awaitDefaults() = defaultsLoaded.join()

    private suspend fun initializePreferences() {
        makeArchivePublic = settingsPreferenceDataSource.makeArchivePublicFlow.first()
        createEbook = settingsPreferenceDataSource.createEbookFlow.first()
        createArchive = settingsPreferenceDataSource.createArchiveFlow.first()
        autoAddBookmark = settingsPreferenceDataSource.autoAddBookmarkFlow.first()
    }

    val availableTags: StateFlow<List<Tag>> = bookmarkDatabase.getAll()
        .map { bookmarks ->
            bookmarks.flatMap { it.tags }.distinct()
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = listOf()
        )

    private var autoAddJob: Job? = null

    /**
     * Saves the shared link with the defaults. The job ends once it is stored and queued.
     *
     * Only once per share: a rotation while it saves recreates the activity, which asks again with
     * the same link, and this view model is still the same one.
     */
    fun autoAddBookmark(
        url: String,
        title: String,
    ): Job = autoAddJob ?: saveBookmark(
        url = url,
        title = title,
        tags = emptyList(),
        createArchive = createArchive,
        makeArchivePublic = makeArchivePublic,
        createEbook = createEbook
    ).also { autoAddJob = it }

    fun saveBookmark(
        url: String,
        title: String,
        tags: List<Tag>,
        createArchive: Boolean,
        makeArchivePublic: Boolean,
        createEbook: Boolean
    ) = viewModelScope.launch {
        bookmarkAdditionUseCase.invoke(
            bookmark = Bookmark(
                url = url,
                title = title,
                tags = tags,
                createArchive = createArchive,
                createEbook = createEbook,
                public = if (makeArchivePublic) 1 else 0
            )
        )
    }

    fun editBookmark(bookmark: Bookmark, editedFields: Set<EditedField>) = viewModelScope.launch {
        editBookmarkUseCase.invoke(
            bookmark = bookmark,
            editedFields = editedFields,
        )
    }

    /** Shiori takes a new bookmark from an administrator only, and drops the connection on anybody else. */
    suspend fun canAddBookmarks(): Boolean = !settingsPreferenceDataSource.getUser().first().account.isKnownNotAdmin

    fun userHasSession() = runBlocking {
        settingsPreferenceDataSource.getUser().first().hasSession()
    }
}
