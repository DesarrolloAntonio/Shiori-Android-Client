package com.desarrollodroide.pagekeeper.ui.feed

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.desarrollodroide.data.helpers.BookmarkViewType
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.Tag
import com.desarrollodroide.pagekeeper.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What a tap on a card does, through the feed itself: the callbacks were wired to nothing there. */
@RunWith(AndroidJUnit4::class)
class FeedCardActionsTest {

    @get:Rule
    val rule = createComposeRule()

    private val log = mutableListOf<String>()

    private val actions = FeedActions(
        goToLogin = {},
        onBookmarkSelect = { log += "open" },
        onRefreshFeed = {},
        onEditBookmark = {},
        onDeleteBookmark = {},
        onShareBookmark = {},
        onBookmarkEpub = {},
        onClickSync = {},
        onClearError = {},
        onToggleSelection = { log += "select ${it.id}" },
        onRefreshBookmark = { log += "check ${it.id}" },
        onClickTag = { log += "tag ${it.name}" },
    )

    private val tagged = Bookmark.mock().copy(id = 42, title = "Kotlin docs", tags = listOf(Tag(id = 7, name = "kotlin")))

    /** On the server, with nothing scraped: a dead link, a pdf. */
    private val unscraped = tagged.copy(excerpt = "", imageURL = "", hasContent = false, tags = emptyList())

    private fun showFeed(
        bookmark: Bookmark,
        viewType: BookmarkViewType = BookmarkViewType.FULL,
        selectedIds: Set<Int> = emptySet(),
        settledIds: Set<Int> = emptySet(),
        actions: FeedActions = this.actions,
    ) {
        val pages = flowOf(PagingData.from(listOf(bookmark)))
        rule.setContent {
            ShioriTheme {
                FeedView(
                    actions = actions,
                    viewType = viewType,
                    serverURL = "",
                    xSessionId = "",
                    token = "",
                    bookmarksPagingItems = pages.collectAsLazyPagingItems(),
                    tagToHide = null,
                    showOnlyHiddenTag = false,
                    selectedIds = selectedIds,
                    settledIds = settledIds,
                )
            }
        }
    }

    @Test
    fun tappingATagOnACardFiltersByIt() {
        showFeed(tagged)

        rule.onNodeWithText("kotlin").performClick()

        assertEquals(listOf("tag kotlin"), log)
    }

    /** While picking, every tap on a card picks it. Filtering would take the picked ones away. */
    @Test
    fun tappingATagWhilePickingPicksTheCard() {
        showFeed(tagged, selectedIds = setOf(1))

        rule.onNodeWithText("kotlin").performClick()

        assertEquals(listOf("select 42"), log)
    }

    /** A tag typed offline has no id until it uploads, so there is nothing to filter by yet. */
    @Test
    fun aTagTheServerDoesNotKnowYetDoesNotFilter() {
        showFeed(tagged.copy(tags = listOf(Tag(id = -1, name = "typed"))))

        rule.onNodeWithText("typed").performClick()

        assertEquals(emptyList<String>(), log.filter { it.startsWith("tag") })
    }

    @Test
    fun aCompactCardOffersCheck() {
        showFeed(unscraped, viewType = BookmarkViewType.SMALL)

        rule.onNodeWithText("Check").performClick()

        assertEquals(listOf("check 42"), log)
    }

    /** Once asked, and the server had nothing, the banner has nothing left to say. */
    @Test
    fun aCompactCardStopsSayingItIsPendingOnceChecked() {
        showFeed(unscraped, viewType = BookmarkViewType.SMALL, settledIds = setOf(42))

        rule.onNodeWithText("Kotlin docs").assertExists()
        rule.onNodeWithText("Pending server processing").assertDoesNotExist()
    }

    /** The server only updates for an administrator, so nobody else is offered it. */
    @Test
    fun aFullCardHasNoUpdateForAnAccountThatCannot() {
        showFeed(tagged, actions = actions.copy(onClickSync = null))

        rule.onNodeWithContentDescription("Edit").assertExists()
        rule.onNodeWithContentDescription("Update").assertDoesNotExist()
    }

    @Test
    fun aCompactCardHasNoUpdateForAnAccountThatCannot() {
        showFeed(tagged, viewType = BookmarkViewType.SMALL, actions = actions.copy(onClickSync = null))

        rule.onNodeWithContentDescription("More actions").performClick()

        rule.onNodeWithText("Edit").assertExists()
        rule.onNodeWithText("Update").assertDoesNotExist()
    }

    /** The pair: with the right to it, it is there. */
    @Test
    fun aCardOffersUpdateToWhoCan() {
        showFeed(tagged)

        rule.onNodeWithContentDescription("Update").assertExists()
    }

    @Test
    fun theSelectionHasNoUpdateForAnAccountThatCannot() {
        rule.setContent { ShioriTheme { SelectionToolbar(onAddTags = {}, onUpdate = null, onDelete = {}) } }

        rule.onNodeWithText("Add tags").assertExists()
        rule.onNodeWithText("Update").assertDoesNotExist()
    }

    /** What an account that is not an administrator gets: the server refuses it all three. */
    private val readOnly = actions.copy(onEditBookmark = null, onDeleteBookmark = null, onClickSync = null)

    @Test
    fun aFullCardOnlySharesForAnAccountThatCannotChangeIt() {
        showFeed(tagged, actions = readOnly)

        rule.onNodeWithContentDescription("Share").assertExists()
        rule.onNodeWithContentDescription("Edit").assertDoesNotExist()
        rule.onNodeWithContentDescription("Delete").assertDoesNotExist()
    }

    @Test
    fun aCompactCardOnlySharesForAnAccountThatCannotChangeIt() {
        showFeed(tagged, viewType = BookmarkViewType.SMALL, actions = readOnly)

        rule.onNodeWithContentDescription("More actions").performClick()

        rule.onNodeWithText("Share").assertExists()
        rule.onNodeWithText("Edit").assertDoesNotExist()
        rule.onNodeWithText("Delete").assertDoesNotExist()
    }

    /** Tags can still be added: that one the server takes from every account. */
    @Test
    fun theSelectionOnlyAddsTagsForAnAccountThatCannotChangeIt() {
        rule.setContent { ShioriTheme { SelectionToolbar(onAddTags = {}, onUpdate = null, onDelete = null) } }

        rule.onNodeWithText("Add tags").assertExists()
        rule.onNodeWithText("Delete").assertDoesNotExist()
    }

    private fun showToolbar(onAddClick: (() -> Unit)?) = rule.setContent {
        ShioriTheme {
            LibraryToolbar(
                onAddClick = onAddClick, onTagsClick = {}, onSyncClick = {}, onSettingsClick = {}, pendingJobs = emptyList(),
            )
        }
    }

    @Test
    fun theLibraryHasNoAddButtonForAnAccountThatCannotAdd() {
        showToolbar(onAddClick = null)

        rule.onNodeWithContentDescription("Settings").assertExists()
        rule.onNodeWithContentDescription("Add bookmark").assertDoesNotExist()
    }

    @Test
    fun theLibraryHasTheAddButtonForWhoCan() {
        showToolbar(onAddClick = { log += "add" })

        rule.onNodeWithContentDescription("Add bookmark").performClick()

        assertEquals(listOf("add"), log)
    }

    /** It pointed at a button that is not there for them. */
    @Test
    fun anEmptyLibraryDoesNotSuggestAddingToWhoCannot() {
        rule.setContent { ShioriTheme { NoContentView(canAdd = false, onRefresh = {}) } }

        rule.onNodeWithText("No bookmarks yet").assertExists()
        rule.onNodeWithText("+ button", substring = true).assertDoesNotExist()
    }
}
