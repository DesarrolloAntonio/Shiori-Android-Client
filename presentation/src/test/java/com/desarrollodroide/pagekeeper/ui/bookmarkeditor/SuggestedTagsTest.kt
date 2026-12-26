package com.desarrollodroide.pagekeeper.ui.bookmarkeditor

import com.desarrollodroide.model.Tag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The tags the editor offers under the ones the bookmark has. */
class SuggestedTagsTest {

    /** A bookmark's own tags carry no count and the list's do, so the two were never equal. */
    @Test
    fun `a tag the bookmark already has is not suggested`() {
        val list = listOf(Tag(id = 1, name = "kotlin", selected = false, nBookmarks = 4), Tag(id = 2, name = "reading", selected = false, nBookmarks = 3))

        assertEquals(listOf("reading"), suggestedTags(list, assigned = listOf(Tag(id = 1, name = "kotlin"))).map { it.name })
    }
}
