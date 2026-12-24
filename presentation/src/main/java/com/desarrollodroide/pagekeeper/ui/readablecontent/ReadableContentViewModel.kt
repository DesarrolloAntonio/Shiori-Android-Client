package com.desarrollodroide.pagekeeper.ui.readablecontent

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarkHtmlDao
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.local.room.entity.BookmarkHtmlEntity
import com.desarrollodroide.domain.usecase.GetBookmarkReadableContentUseCase
import com.desarrollodroide.model.ReadableMessage
import com.desarrollodroide.pagekeeper.ui.components.UiState
import com.desarrollodroide.pagekeeper.ui.components.error
import com.desarrollodroide.pagekeeper.ui.components.isLoading
import com.desarrollodroide.pagekeeper.ui.components.success
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class ReadableContentViewModel(
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource,
    private val getBookmarkReadableContentUseCase: GetBookmarkReadableContentUseCase,
    private val bookmarksDao: BookmarksDao,
    private val bookmarkHtmlDao: BookmarkHtmlDao
) : ViewModel() {

    private val _readableContentState = MutableStateFlow(UiState<ReadableMessage>(idle = true))
    val readableContentState = _readableContentState.asStateFlow()

    val themeMode = MutableStateFlow<ThemeMode>(ThemeMode.AUTO)

    private var loading: Job? = null

    /**
     * Reads the preferences and then asks for the article, in that order, in one coroutine.
     *
     * This used to be two functions, and the screen called them one after the other: the first
     * launched a coroutine that read the server url into a field, the second launched another that
     * read the field back. `launch` dispatches rather than running inline, so the first one
     * suspended on the DataStore read before the second ever ran, and the second always found the
     * field still empty. Not a flaky race — it lost every single time.
     *
     * Retrofit is built with a placeholder base url because every endpoint passes an absolute
     * `@Url`, so an empty server url did not fail. It resolved against the placeholder, and every
     * article request in the app went to google.com and came back a 404 page. The error path then
     * fell through to the local html cache and reported "No local content available", which reads
     * like an empty cache rather than a request that never reached the server.
     *
     * Keeping the url and the token as locals is the point: there is no field left for a second
     * coroutine to read before it has been written.
     *
     * Beside the list one view model serves every bookmark, so a load still running for another
     * one is stopped, and its article is gone at once: a slow answer would otherwise put it under
     * this bookmark's title.
     */
    fun load(
        bookmarkId: Int,
        bookmarkUrl: String,
    ) {
        loading?.cancel()
        _readableContentState.isLoading(true)
        loading = viewModelScope.launch {
            val serverUrl = settingsPreferenceDataSource.getUrl()
            val token = settingsPreferenceDataSource.getToken()
            themeMode.value = settingsPreferenceDataSource.getThemeMode()

            getBookmarkReadableContentUseCase.invoke(
                serverUrl = serverUrl,
                token = token,
                bookmarkId = bookmarkId
            )
                .distinctUntilChanged()
                .collect() { result ->
                    when (result) {
                        is Result.Error -> {
                            Log.v(TAG, "Error getting bookmark readable content: ${result.error?.message}")
                            showSavedArticle(bookmarkId, otherwise = "No local content available")
                        }
                        is Result.Loading -> {
                            Log.v(TAG, "Loading, getting bookmark readable content...")
                            _readableContentState.isLoading(true)
                        }

                        is Result.Success -> {
                            Log.v(TAG, "Get bookmark readable content successfully.")
                            result.data?.let {
                                // For a page it could not read, a dead link or a pdf, Shiori
                                // answers 200 with nothing in it. That is no article to show, nor
                                // one to save over a copy from when there was.
                                if (it.message.html.isBlank()) {
                                    showSavedArticle(
                                        bookmarkId,
                                        otherwise = "The server found no article on this page. Open the original to read it.",
                                    )
                                } else {
                                    _readableContentState.success(it.message)
                                    saveHtmlContent(
                                        bookmarkId = bookmarkId,
                                        url = bookmarkUrl,
                                        html = it.message.html)
                                }
                            }
                        }
                        else -> {}
                    }
                }
        }
    }
    // On its own, so picking another bookmark does not cost this one its copy.
    private fun saveHtmlContent(bookmarkId: Int, url: String, html: String) {
        viewModelScope.launch {
            val bookmarkHtml = BookmarkHtmlEntity(id = bookmarkId, url = url, readableContentHtml = html)
            bookmarkHtmlDao.insertOrUpdate(bookmarkHtml)
        }
    }

    /** The copy kept on the device, or [otherwise]. A blank one, from earlier versions, is no copy. */
    private suspend fun showSavedArticle(bookmarkId: Int, otherwise: String) {
        val html = bookmarkHtmlDao.getBookmarkHtml(bookmarkId)?.readableContentHtml
        if (html.isNullOrBlank()) {
            _readableContentState.error(errorMessage = otherwise)
        } else {
            _readableContentState.success(ReadableMessage(content = "", html = html))
        }
    }

    private companion object {
        const val TAG = "ReadableContentViewModel"
    }
}
