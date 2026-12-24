package com.desarrollodroide.pagekeeper.ui.feed

import androidx.compose.ui.test.junit4.createComposeRule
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
        onClickTag = { log += "tag ${it.name}" },
    )

    private val tagged = Bookmark.mock().copy(id = 42, title = "Kotlin docs", tags = listOf(Tag(id = 7, name = "kotlin")))

    private fun showFeed(
        bookmark: Bookmark,
        selectedIds: Set<Int> = emptySet(),
    ) {
        val pages = flowOf(PagingData.from(listOf(bookmark)))
        rule.setContent {
            ShioriTheme {
                FeedView(
                    actions = actions,
                    viewType = BookmarkViewType.FULL,
                    serverURL = "",
                    xSessionId = "",
                    token = "",
                    bookmarksPagingItems = pages.collectAsLazyPagingItems(),
                    tagToHide = null,
                    showOnlyHiddenTag = false,
                    selectedIds = selectedIds,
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
}
