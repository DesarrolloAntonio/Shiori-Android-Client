package com.desarrollodroide.pagekeeper.ui.feed

import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Delete
import com.desarrollodroide.pagekeeper.ui.components.DialogTone
import android.media.MediaScannerConnection
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.desarrollodroide.data.helpers.BookmarkViewType
import com.desarrollodroide.data.helpers.SESSION_HAS_BEEN_EXPIRED
import com.desarrollodroide.pagekeeper.extensions.shareText
import com.desarrollodroide.pagekeeper.ui.components.ConfirmDialog
import com.desarrollodroide.pagekeeper.ui.components.InfiniteProgressDialog
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.Tag
import com.desarrollodroide.pagekeeper.ui.components.EpubOptionsDialog
import com.desarrollodroide.pagekeeper.ui.components.UpdateCacheDialog
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    feedViewModel: FeedViewModel,
    goToLogin: () -> Unit,
    goToReadableContent: (Bookmark) -> Unit,
    openUrlInBrowser: (String) -> Unit,
    shareEpubFile: (File) -> Unit,
    isCategoriesVisible: MutableState<Boolean>,
) {
    val context = LocalContext.current
    val transientMessage by feedViewModel.transientMessage.collectAsStateWithLifecycle()
    LaunchedEffect(transientMessage) {
        transientMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            feedViewModel.consumeTransientMessage()
        }
    }
    val tagsState by feedViewModel.tagsState.collectAsState()
    val tagToHide by feedViewModel.tagToHide.collectAsState()
    val showOnlyHiddenTag by feedViewModel.showOnlyHiddenTag.collectAsState()
    val searchQuery by feedViewModel.searchQuery.collectAsState()
    val selectedTags by feedViewModel.selectedTags.collectAsState()
    // An empty list under a search or a filter means nothing matched, not that there is nothing.
    val isFiltered = searchQuery.isNotBlank() || selectedTags.isNotEmpty() || showOnlyHiddenTag

    LaunchedEffect(feedViewModel) {
        feedViewModel.initializeIfNeeded()
    }

    val bookmarksPagingItems: LazyPagingItems<Bookmark> =
        feedViewModel.bookmarksState.collectAsLazyPagingItems()

    val bookmarksUiState = feedViewModel.bookmarksUiState.collectAsState().value
    val downloadUiState = feedViewModel.downloadUiState.collectAsState()
    val isCompactView by feedViewModel.compactView.collectAsState()

    val sheetStateCategories = rememberModalBottomSheetState(
        skipPartiallyExpanded = false
    )

    val selectedBookmarks by feedViewModel.selectedBookmarks.collectAsStateWithLifecycle()
    val refreshingIds by feedViewModel.refreshingBookmarks.collectAsStateWithLifecycle()
    val settledIds by feedViewModel.settledEmptyBookmarks.collectAsStateWithLifecycle()

    val canChangeBookmarks by feedViewModel.canChangeBookmarks.collectAsStateWithLifecycle()

    val actions = FeedActions(
        goToLogin = {
            goToLogin()
        },
        onToggleSelection = { bookmark -> feedViewModel.toggleSelection(bookmark) },
        onBookmarkSelect = { bookmark ->
            goToReadableContent(bookmark)
        },
        onRefreshFeed = {
            feedViewModel.refreshFeed()
        },
        onEditBookmark = whenAllowed(canChangeBookmarks) { bookmark ->
            feedViewModel.bookmarkSelected.value = bookmark
            feedViewModel.showBookmarkEditorScreen.value = true
        },
        onDeleteBookmark = whenAllowed(canChangeBookmarks) { bookmark ->
            feedViewModel.bookmarkToDelete.value = bookmark
            feedViewModel.showDeleteConfirmationDialog.value = true
        },
        onShareBookmark = { bookmark ->
            context.shareText(bookmark.url)
        },
        onBookmarkEpub = { bookmark ->
            feedViewModel.downloadFile(bookmark)
        },
        onClickSync = whenAllowed(canChangeBookmarks) { bookmark ->
            feedViewModel.bookmarkToUpdateCache.value = bookmark
            feedViewModel.showSyncDialog.value = true
        },
        onRefreshBookmark = { bookmark ->
            feedViewModel.refreshBookmark(bookmark)
        },
        onClearError = {
            feedViewModel.resetData()
        },
        onClickTag = feedViewModel::showOnlyTag,
    )

    LaunchedEffect(bookmarksPagingItems.loadState) {
        val loadState = bookmarksPagingItems.loadState.refresh
        if (loadState is LoadState.Error) {
            val error = loadState.error
            if (error.message == SESSION_HAS_BEEN_EXPIRED) {
                feedViewModel.handleLoadState(loadState)
            }
        }
    }

    val serverUrl by feedViewModel.serverUrl.collectAsStateWithLifecycle()
    val xSessionId by feedViewModel.xSessionId.collectAsStateWithLifecycle()
    val token by feedViewModel.token.collectAsStateWithLifecycle()

    FeedView(
        actions = actions,
        serverURL = serverUrl,
        xSessionId = xSessionId,
        token = token,
        viewType = if (isCompactView) BookmarkViewType.SMALL else BookmarkViewType.FULL,
        bookmarksPagingItems = bookmarksPagingItems,
        selectedIds = selectedBookmarks.map { it.id }.toSet(),
        refreshingIds = refreshingIds,
        settledIds = settledIds,
        tagToHide = tagToHide,
        showOnlyHiddenTag = showOnlyHiddenTag,
        isFiltered = isFiltered,
        onClearFilters = feedViewModel::clearFilters,
    )
    if (feedViewModel.showDeleteConfirmationDialog.value && feedViewModel.bookmarkToDelete.value != null) {
        ConfirmDialog(
            icon = Icons.Outlined.Delete,
            tone = DialogTone.Danger,
            destructive = true,
            title = "Delete bookmark?",
            content = "It is removed from this device and from the server. This can't be undone.",
            confirmButton = "Delete",
            dismissButton = "Cancel",
            onConfirm = {
                feedViewModel.bookmarkToDelete.value?.let {
                    feedViewModel.deleteLocalBookmark(it)
                    feedViewModel.showDeleteConfirmationDialog.value = false
                }
            },
            openDialog = feedViewModel.showDeleteConfirmationDialog,
            properties = DialogProperties(
                dismissOnClickOutside = true,
                dismissOnBackPress = true
            )
        )
    }
    if (bookmarksUiState.isLoading || downloadUiState.value.isLoading) {
        InfiniteProgressDialog(onDismissRequest = {})
    }
    FeedErrorDialog(
        error = bookmarksUiState.error,
        onAccept = { feedViewModel.clearError() },
        onSessionExpired = {
            actions.onClearError()
            actions.goToLogin.invoke()
        },
    )
    val isUpdating = feedViewModel.bookmarksUiState.collectAsState().value.isUpdating
    UpdateCacheDialog(
        isLoading = isUpdating,
        showDialog = feedViewModel.showSyncDialog
    ) { keepOldTitle, updateArchive, updateEbook ->
        feedViewModel.updateBookmarkCache(
            keepOldTitle = keepOldTitle,
            updateEbook = updateEbook,
            updateArchive = updateArchive,
        )
        feedViewModel.showSyncDialog.value = false
    }
    DownloadErrorDialog(
        error = downloadUiState.value.error,
        onClose = feedViewModel::clearDownloadError,
    )

    if (downloadUiState.value.data != null && feedViewModel.showEpubOptionsDialog.value) {
        MediaScannerConnection.scanFile(
            context,
            arrayOf(downloadUiState.value.data?.absolutePath),
            null
        ) { path, uri -> }
        EpubOptionsDialog(
            // It was the error icon, on a dialog that says the download worked.
            icon = Icons.Outlined.MenuBook,
            title = "Epub ready",
            content = "The epub file is downloaded. Would you like to share it?",
            onClickOption = { index ->
                when (index) {
                    2 -> {
                        shareEpubFile.invoke(downloadUiState.value.data!!)
                    }
                }
            },
            properties = DialogProperties(
                dismissOnClickOutside = true,
                dismissOnBackPress = true
            ),
            showDialog = feedViewModel.showEpubOptionsDialog
        )
    }

    if (isCategoriesVisible.value) {
        val scope = rememberCoroutineScope()
        ModalBottomSheet(
            shape = BottomSheetDefaults.ExpandedShape,
            onDismissRequest = {
                isCategoriesVisible.value = false
            },
            sheetState = sheetStateCategories,
        ) {
            val selectedTags by feedViewModel.selectedTags.collectAsState()
            CategoriesView(
                onDismiss = {
                    scope.launch {
                        sheetStateCategories.hide()
                        isCategoriesVisible.value = false
                    }
                },
                uniqueCategories = tagsState.data ?: emptyList(),
                tagToHide = tagToHide,
                onFilterHiddenTag = { value ->
                    feedViewModel.showOnlyHiddenTag.value = value
                },
                selectedOptionIndex = feedViewModel.selectedOptionIndex.value,
                onSelectedOptionIndexChanged = { newIndex ->
                    feedViewModel.selectedOptionIndex.value = newIndex
                },
                selectedTags = selectedTags,
                onCategoryDeselected = { tag ->
                    feedViewModel.removeSelectedTag(tag)
                },
                onCategorySelected = { tag ->
                    feedViewModel.addSelectedTag(tag)
                },
                onResetAll = {
                    feedViewModel.resetTags()
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FeedView(
    actions: FeedActions,
    viewType: BookmarkViewType,
    serverURL: String,
    xSessionId: String,
    token: String,
    bookmarksPagingItems: LazyPagingItems<Bookmark>,
    tagToHide: Tag?,
    showOnlyHiddenTag: Boolean,
    selectedIds: Set<Int> = emptySet(),
    refreshingIds: Set<Int> = emptySet(),
    settledIds: Set<Int> = emptySet(),
    isFiltered: Boolean = false,
    onClearFilters: () -> Unit = {},
) {
    // itemCount alone is not enough to decide the screen is empty. On a cold start the pager has
    // not emitted yet, so the count is 0 while the first load is still running, and the feed used
    // to greet every launch with "No bookmarks yet" and a Refresh button before the rows appeared.
    val isLoadingFirstPage = bookmarksPagingItems.loadState.refresh is LoadState.Loading

    if (bookmarksPagingItems.itemCount > 0) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(rememberNestedScrollInteropConnection()),
            ) {
                FeedContent(
                    actions = actions,
                    serverURL = serverURL,
                    xSessionId = xSessionId,
                    token = token,
                    viewType = viewType,
                    bookmarksPagingItems = bookmarksPagingItems,
                    tagToHide = tagToHide,
                    showOnlyHiddenTag = showOnlyHiddenTag,
                    selectedIds = selectedIds,
                    refreshingIds = refreshingIds,
                    settledIds = settledIds,
                )
            }
        }
    } else if (isLoadingFirstPage) {
        Box(modifier = Modifier.fillMaxSize()) {
            ContainedLoadingIndicator(modifier = Modifier.align(Alignment.Center))
        }
    } else {
        EmptyView(actions = actions, isFiltered = isFiltered, onClearFilters = onClearFilters)
    }
}

@Composable
private fun EmptyView(actions: FeedActions, isFiltered: Boolean, onClearFilters: () -> Unit) {
    // Centred in what is left under the header and above the floating toolbar, and scrollable for
    // when that is not much: a phone on its side, or the keyboard up during a search.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 16.dp, bottom = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (isFiltered) {
            NoMatchesView(onClearFilters = onClearFilters)
        } else {
            NoContentView(canAdd = actions.onEditBookmark != null, onRefresh = actions.onRefreshFeed)
        }
    }
}

/** An action, or null for an account that is not allowed it. */
private fun whenAllowed(allowed: Boolean, action: (Bookmark) -> Unit): ((Bookmark) -> Unit)? = action.takeIf { allowed }

data class FeedActions(
    val goToLogin: () -> Unit,
    val onBookmarkSelect: (Bookmark) -> Unit,
    val onRefreshFeed: () -> Unit,
    /** Edit, delete and update are null when the account cannot, and then nothing offers them. */
    val onEditBookmark: ((Bookmark) -> Unit)?,
    val onDeleteBookmark: ((Bookmark) -> Unit)?,
    val onShareBookmark: (Bookmark) -> Unit,
    val onBookmarkEpub: (Bookmark) -> Unit,
    val onClickSync: ((Bookmark) -> Unit)?,
    val onClearError: () -> Unit,
    val onToggleSelection: (Bookmark) -> Unit = {},
    /** Re-fetch one bookmark rather than the whole library; the pending banner's action. */
    val onRefreshBookmark: (Bookmark) -> Unit = {},
    /** A tag on a card: the library narrowed to it. */
    val onClickTag: (Tag) -> Unit = {},
)