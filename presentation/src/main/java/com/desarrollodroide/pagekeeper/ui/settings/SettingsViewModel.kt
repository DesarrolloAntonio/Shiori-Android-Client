package com.desarrollodroide.pagekeeper.ui.settings

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import com.desarrollodroide.pagekeeper.helpers.ThemeManager
import com.desarrollodroide.pagekeeper.ui.feed.namedAsIn
import com.desarrollodroide.pagekeeper.ui.login.messageForUser
import com.desarrollodroide.pagekeeper.ui.components.UiState
import com.desarrollodroide.pagekeeper.ui.components.error
import com.desarrollodroide.pagekeeper.ui.components.isLoading
import com.desarrollodroide.pagekeeper.ui.components.success
import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.repository.BookmarksRepository
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.data.repository.SessionCheck
import com.desarrollodroide.domain.usecase.ChangeServerUrlUseCase
import com.desarrollodroide.domain.usecase.GetTagsUseCase
import com.desarrollodroide.domain.usecase.SendLogoutUseCase
import com.desarrollodroide.model.Tag
import com.desarrollodroide.network.retrofit.NetworkLoggerInterceptor
import com.desarrollodroide.pagekeeper.extensions.bytesToDisplaySize
import com.desarrollodroide.pagekeeper.extensions.clearCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val sendLogoutUseCase: SendLogoutUseCase,
    private val bookmarksRepository: BookmarksRepository,
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource,
    private val themeManager: ThemeManager,
    private val getTagsUseCase: GetTagsUseCase,
    private val imageLoader: ImageLoader,
    private val syncWorks: SyncWorks,
    private val networkLogger: NetworkLoggerInterceptor,
    private val changeServerUrlUseCase: ChangeServerUrlUseCase,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ) : ViewModel() {

    private val _logoutUiState = MutableStateFlow(UiState<String>(isLoading = false))
    val logoutUiState = _logoutUiState.asStateFlow()

    private val _tagsState = MutableStateFlow(UiState<List<Tag>>(idle = true))
    val tagsState = _tagsState.asStateFlow()

    private val _cacheSize = MutableStateFlow("Calculating...")
    val cacheSize: StateFlow<String> = _cacheSize.asStateFlow()

    val useDynamicColors = MutableStateFlow(false)
    val themeMode = MutableStateFlow(ThemeMode.AUTO)
    // These were plain vars written from a coroutine and read straight from composition. Compose
    // never saw them change, so the server url and the version footer stayed blank unless some
    // other state happened to force a recomposition after loadSettings() had finished.
    private val _serverVersion = MutableStateFlow("")
    val serverVersion: StateFlow<String> = _serverVersion.asStateFlow()
    private val _serverUrl = MutableStateFlow("")
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    val compactView: StateFlow<Boolean> = settingsPreferenceDataSource.compactViewFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val useTwoPaneLayout: StateFlow<Boolean> = settingsPreferenceDataSource.useTwoPaneLayoutFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val makeArchivePublic: StateFlow<Boolean> = settingsPreferenceDataSource.makeArchivePublicFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val createEbook: StateFlow<Boolean> = settingsPreferenceDataSource.createEbookFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val autoAddBookmark: StateFlow<Boolean> = settingsPreferenceDataSource.autoAddBookmarkFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val createArchive: StateFlow<Boolean> = settingsPreferenceDataSource.createArchiveFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // The setting keeps the name the tag had when it was hidden, so a rename has to be looked up.
    val tagToHide: StateFlow<Tag?> = combine(
        settingsPreferenceDataSource.hideTagFlow,
        getTagsUseCase.getLocalTags(),
    ) { hidden, tags -> hidden?.namedAsIn(tags) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)


    fun setAutoAddBookmark(value: Boolean) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setAutoAddBookmark(value)
        }
    }

    fun setCompactView(isCompact: Boolean) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setCompactView(isCompact)
        }
    }

    fun setUseTwoPaneLayout(useTwoPane: Boolean) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setUseTwoPaneLayout(useTwoPane)
        }
    }

    fun setMakeArchivePublic(isPublic: Boolean) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setMakeArchivePublic(isPublic)
        }
    }

    fun setCreateEbook(ebook: Boolean) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setCreateEbook(ebook)
        }
    }

    fun setCreateArchive(archive: Boolean) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setCreateArchive(archive)
        }
    }

    fun setHideTag(tag: Tag?) {
        viewModelScope.launch {
            settingsPreferenceDataSource.setHideTag(tag)
        }
    }

    init {
        loadSettings()
        observeDefaultsSettings()
        updateCacheSize()
    }

    // Logout wipes the local database and cancels the sync queue, so anything not yet sent to the
    // server is lost with it. Null means no confirmation is on screen; otherwise it holds how many
    // changes are still waiting, so the dialog can say what will be discarded.
    // In the saved state, so a confirmation left open survives Android killing the app.
    val logoutConfirmation: StateFlow<Int?> = savedStateHandle.getStateFlow(KEY_LOGOUT_CONFIRMATION, null)

    fun requestLogout() {
        viewModelScope.launch {
            savedStateHandle[KEY_LOGOUT_CONFIRMATION] = syncWorks.getPendingJobs().first().size
        }
    }

    fun cancelLogout() {
        savedStateHandle[KEY_LOGOUT_CONFIRMATION] = null
    }

    fun confirmLogout() {
        savedStateHandle[KEY_LOGOUT_CONFIRMATION] = null
        logout()
    }

    fun logout() {
        viewModelScope.launch {
            sendLogoutUseCase(
                serverUrl = settingsPreferenceDataSource.getUrl(),
                xSession = settingsPreferenceDataSource.getSession()
            ).collect { result ->
                when (result) {
                    is Result.Error -> {
                        clearImageCachesOnLogout()
                        // Never empty: an empty message showed no dialog and left a signed-out user on
                        // Settings. The session is already gone whatever the server answered.
                        _logoutUiState.error(errorMessage = result.error.messageForUser(unreachable = "Signed out on this device. The server could not be reached."))
                    }
                    is Result.Loading -> {
                        _logoutUiState.isLoading(true)
                    }
                    is Result.Success -> {
                        clearImageCachesOnLogout()
                        _logoutUiState.success(result.data)
                    }
                }
            }
        }
    }

    /**
     * Thumbnails belong to whoever was signed in. The database is cleared on the way out, so
     * leaving these means the next account inherits the previous one's pictures, and they are
     * keyed by url rather than by account.
     *
     * Runs on the error branch as well, because the use case wipes local data whether or not the
     * server could be reached: a logout that fails to call the server still signs you out here.
     * It runs before the state is published, since success is what sends the app to the login
     * screen.
     */
    private suspend fun clearImageCachesOnLogout() {
        imageLoader.clearCache()
        updateCacheSize()
        // The network log keeps the last responses, bookmark titles and urls included, for the life
        // of the process: the next account to sign in could read the previous one's library in it.
        networkLogger.clearLogs()
    }

    private fun loadSettings() {
        viewModelScope.launch {
            useDynamicColors.value = settingsPreferenceDataSource.getUseDynamicColors()
            themeMode.value = settingsPreferenceDataSource.getThemeMode()
            _serverVersion.value = settingsPreferenceDataSource.getServerVersion()
            _serverUrl.value = settingsPreferenceDataSource.getUrl()
        }
    }

    fun getTags() {
        // Before anything is asked, or the error of the last attempt shows again meanwhile.
        _tagsState.isLoading(true)
        viewModelScope.launch {
            // Every way out of the request has to end the loading state. Hiding a tag is a local setting: when the
            // server cannot be reached, the tags already stored on the device are enough.
            var storedTags: List<Tag>? = null
            getTagsUseCase.invoke(
                serverUrl = settingsPreferenceDataSource.getUrl(),
                token = settingsPreferenceDataSource.getToken(),
            )
                .distinctUntilChanged()
                .collect { result ->
                    when (result) {
                        is Result.Error -> {
                            Log.v(TAG, "Error getting tags: ${result.error?.message}")
                            val fallback = storedTags
                            if (!fallback.isNullOrEmpty()) {
                                _tagsState.success(fallback)
                            } else {
                                _tagsState.error(
                                    errorMessage = result.error.messageForUser()
                                )
                            }
                        }
                        is Result.Loading -> {
                            Log.v(TAG, "Loading, updating tags from cache...")
                            result.data?.let { storedTags = it }
                            _tagsState.isLoading(true)
                        }
                        is Result.Success -> {
                            Log.v(TAG, "Tags loaded successfully.")
                            _tagsState.success(result.data)
                        }
                    }
                }
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    private fun updateCacheSize() {
        viewModelScope.launch {
            val size = imageLoader.diskCache?.size ?: 0L
            _cacheSize.value = size.bytesToDisplaySize()
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    fun clearImageCache() {
        viewModelScope.launch {
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
            updateCacheSize()
        }
    }

    private fun observeDefaultsSettings() {
        viewModelScope.launch {
            useDynamicColors.collect { newValue ->
                settingsPreferenceDataSource.setUseDynamicColors(newValue)
                themeManager.useDynamicColors.value = newValue
            }
        }
        viewModelScope.launch {
            themeMode.collect { newValue ->
                settingsPreferenceDataSource.setTheme(newValue)
                themeManager.themeMode.value = newValue
            }
        }
    }

    private val _serverChange = MutableStateFlow<ServerChange>(ServerChange.Idle)
    val serverChange: StateFlow<ServerChange> = _serverChange.asStateFlow()

    /** Issue #64: a new address for the same server, without logging out and losing the queue. */
    fun changeServerUrl(url: String) {
        viewModelScope.launch {
            _serverChange.value = ServerChange.Checking
            _serverChange.value = when (val check = changeServerUrlUseCase(url)) {
                SessionCheck.Accepted -> {
                    _serverUrl.value = settingsPreferenceDataSource.getUrl()
                    ServerChange.Done
                }
                SessionCheck.Refused -> ServerChange.Failed(
                    "That server doesn't accept your session. If it is a different server, or your " +
                        "session has expired, you need to log out and sign in there."
                )
                SessionCheck.NotShiori -> ServerChange.Failed("That address answered, but not like a Shiori server.")
                is SessionCheck.Unreachable -> ServerChange.Failed("Couldn't check that address: ${check.reason}")
            }
        }
    }

    fun resetServerChange() {
        _serverChange.value = ServerChange.Idle
    }

    fun getServerUrl(): String = _serverUrl.value

    fun getServerVersion(): String = _serverVersion.value

    private companion object {
        const val TAG = "SettingsViewModel"
        const val KEY_LOGOUT_CONFIRMATION = "logout_confirmation_pending"
    }
}


/** Where a change of server address stands. */
sealed interface ServerChange {
    data object Idle : ServerChange
    data object Checking : ServerChange
    data object Done : ServerChange
    data class Failed(val message: String) : ServerChange
}
