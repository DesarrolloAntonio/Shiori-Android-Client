package com.desarrollodroide.pagekeeper.ui.bookmarkeditor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.desarrollodroide.pagekeeper.ui.components.TagListSaver
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.EditedField
import com.desarrollodroide.model.Tag
import org.koin.androidx.compose.koinViewModel

@Composable
fun BookmarkEditorScreen(
    pageTitle: String,
    bookmarkEditorType: BookmarkEditorType,
    bookmark: Bookmark,
    onBack: () -> Unit,
    windowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
) {
    val bookmarkViewModel = koinViewModel<BookmarkViewModel>()
    // Rotating or unfolding recreates the activity. Without rememberSaveable the user loses
    // the url they pasted and every tag they picked, which is most of the work on this screen.
    val newTag = rememberSaveable { mutableStateOf("") }
    val availableTags = bookmarkViewModel.availableTags.collectAsState()
    var currentUrl by rememberSaveable { mutableStateOf(bookmark.url) }
    // Only shown when editing. Compared with what the screen opened with, not with the stored row,
    // to tell which of them the user changed: see EditBookmarkUseCase.
    var currentTitle by rememberSaveable { mutableStateOf(bookmark.title) }
    var currentExcerpt by rememberSaveable { mutableStateOf(bookmark.excerpt) }

    // No need to update values in settings
    var localCreateEbook by rememberSaveable { mutableStateOf(bookmarkViewModel.createEbook) }
    var localCreateArchive by rememberSaveable { mutableStateOf(bookmarkViewModel.createArchive) }
    val assignedTags: MutableState<List<Tag>> =
        rememberSaveable(stateSaver = TagListSaver) { mutableStateOf(bookmark.tags) }
    var localMakeArchivePublic by rememberSaveable {
        mutableStateOf(
            when (bookmarkEditorType) {
                BookmarkEditorType.ADD, BookmarkEditorType.ADD_MANUALLY -> bookmarkViewModel.makeArchivePublic
                BookmarkEditorType.EDIT -> bookmark.public == 1
            }
        )
    }
    BackHandler {
        onBack()
    }

    BookmarkEditorView(
        windowInsets = windowInsets,
        title = pageTitle,
        url = currentUrl,
        bookmarkEditorType = bookmarkEditorType,
        newTag = newTag,
        assignedTags = assignedTags,
        availableTags = availableTags,
        saveBookmark = {
            when (bookmarkEditorType) {
                BookmarkEditorType.ADD, BookmarkEditorType.ADD_MANUALLY -> {
                    bookmarkViewModel.saveBookmark(
                        // google.es is not something the server can fetch; https://google.es is.
                        url = normalizeBookmarkUrl(currentUrl),
                        title = bookmark.title,
                        tags = assignedTags.value,
                        createArchive = localCreateArchive,
                        makeArchivePublic = localMakeArchivePublic,
                        createEbook = localCreateEbook
                    )
                }
                BookmarkEditorType.EDIT -> {
                    val editedFields = buildSet {
                        if (currentTitle != bookmark.title) add(EditedField.TITLE)
                        if (currentExcerpt != bookmark.excerpt) add(EditedField.EXCERPT)
                    }
                    bookmarkViewModel.editBookmark(
                        bookmark = bookmark.copy(
                            title = currentTitle.trim(),
                            excerpt = currentExcerpt.trim(),
                            tags = assignedTags.value,
                            createEbook = bookmark.hasEbook,
                            createArchive = bookmark.hasArchive,
                            public = if (localMakeArchivePublic) 1 else 0,
                        ),
                        editedFields = editedFields,
                    )
                }
            }
            onBack()
        },
        onBackClick = onBack,
        createArchive = localCreateArchive,
        makeArchivePublic = localMakeArchivePublic,
        onMakeArchivePublicChanged = { localMakeArchivePublic = it },
        createEbook = localCreateEbook,
        onCreateEbookChanged = { localCreateEbook = it },
        onCreateArchiveChanged = { localCreateArchive = it },
        onUrlChange = { currentUrl = it },
        bookmarkTitle = currentTitle,
        onBookmarkTitleChange = { currentTitle = it },
        excerpt = currentExcerpt,
        onExcerptChange = { currentExcerpt = it },
        titleRequired = bookmark.title.isNotBlank(),
    )
}


