package com.desarrollodroide.data.local.room

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.desarrollodroide.data.local.room.dao.TagDao
import com.desarrollodroide.data.local.room.database.BookmarksDatabase
import com.desarrollodroide.data.local.room.entity.BookmarkEntity
import com.desarrollodroide.data.local.room.entity.TagEntity
import com.desarrollodroide.model.Tag
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

class TagDaoTest {

    private lateinit var database: BookmarksDatabase
    private lateinit var tagDao: TagDao

    private val tag = TagEntity(
        id = 1,
        name = "Test Tag",
        nBookmarks = 5
    )

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            BookmarksDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()

        tagDao = database.tagDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun testInsertAndFetchTags() = runBlocking {
        tagDao.insertTag(tag)
        val retrievedTags = tagDao.getAllTags().first()
        assertTrue(retrievedTags.contains(tag))
        tagDao.deleteAllTags()
        assertTrue(tagDao.getAllTags().first().isEmpty())
    }

    @Test
    fun testDeleteTag() = runBlocking {
        tagDao.insertTag(tag)
        tagDao.deleteTag(tag)
        val retrievedTags = tagDao.getAllTags().first()
        assertFalse(retrievedTags.contains(tag))
    }

    @Test
    fun testInsertAndFetchMultipleTags() = runBlocking {
        val tags = listOf(
            TagEntity(1, "Tag1", 2),
            TagEntity(2, "Tag2", 3)
        )
        tagDao.insertAllTags(tags)
        val retrievedTags = tagDao.getAllTags().first()
        assertTrue(retrievedTags.containsAll(tags))
    }

    /**
     * A bookmark carries its own copy of its tags, which the card draws and an edit uploads by
     * name. Renaming only the tags table left the old name there, and the next edit of that
     * bookmark created the old tag again on the server.
     */
    @Test
    fun renamingATagRenamesItOnTheBookmarksThatCarryIt() = runBlocking {
        tagDao.insertAllTags(listOf(TagEntity(1, "android", 2), TagEntity(12, "news", 1)))
        database.bookmarksDao().insertPageWithTags(
            listOf(bookmark(1, Tag(1, "android"), Tag(12, "news")), bookmark(2, Tag(12, "news")))
        )

        tagDao.renameTag(1, "android-dev")

        assertEquals(listOf("android-dev", "news"), tagNamesOf(1))
        // 12 also starts with a 1: only the tag asked for changes.
        assertEquals(listOf("news"), tagNamesOf(2))
        assertEquals(TagEntity(1, "android-dev", 2), tagDao.getAllTags().first().single { it.id == 1 })
    }

    /** A bookmark not uploaded yet has no cross references, and carries the tag all the same. */
    @Test
    fun renamingATagReachesABookmarkNotUploadedYet() = runBlocking {
        database.bookmarksDao().insertAll(listOf(bookmark(1_789_385_079, Tag(1, "android"))))

        tagDao.renameTag(1, "android-dev")

        assertEquals(listOf("android-dev"), tagNamesOf(1_789_385_079))
    }

    @Test
    fun deletingATagTakesItOffTheBookmarksThatCarryIt() = runBlocking {
        tagDao.insertAllTags(listOf(TagEntity(1, "android", 1), TagEntity(12, "news", 1)))
        database.bookmarksDao().insertPageWithTags(listOf(bookmark(1, Tag(1, "android"), Tag(12, "news"))))

        tagDao.deleteTagById(1)

        assertEquals(listOf("news"), tagNamesOf(1))
        assertEquals(listOf(12), tagDao.getAllTags().first().map { it.id })
        assertEquals(0, countWithTag(1))
        assertEquals(1, countWithTag(12))
    }

    /**
     * The tags inside a bookmark never carry a count: the server only sends one in the tag list.
     * Stored over the row the list had filled in, they emptied the counter on the chip.
     */
    @Test
    fun aTagAlreadyKnownKeepsItsCount() = runBlocking {
        tagDao.insertTag(TagEntity(1, "android", 214))
        database.bookmarksDao().insertPageWithTags(listOf(bookmark(1, Tag(1, "android"))))

        tagDao.addMissingTags(listOf(TagEntity(1, "android", 0)))

        assertEquals(listOf(TagEntity(1, "android", 214)), tagDao.getAllTags().first())
    }

    /** A tag typed in the editor gets its id when the bookmark uploads, and its chip then. */
    @Test
    fun aNewTagIsAddedWithTheBookmarksThatCarryIt() = runBlocking {
        // What earlier versions left behind for a tag that had no id yet.
        tagDao.insertTag(TagEntity(-1, "pending", 0))
        database.bookmarksDao().insertPageWithTags(listOf(bookmark(1, Tag(31, "pending")), bookmark(2, Tag(31, "pending"))))

        tagDao.addMissingTags(listOf(TagEntity(31, "pending", 0)))

        assertEquals(listOf(TagEntity(31, "pending", 2)), tagDao.getAllTags().first())
        assertEquals(2, countWithTag(31))
    }

    private suspend fun tagNamesOf(bookmarkId: Int) =
        database.bookmarksDao().getBookmarkById(bookmarkId)!!.tags.map { it.name }

    /** Counted through the cross references, as the feed's tag filter does. */
    private suspend fun countWithTag(tagId: Int) = database.bookmarksDao().countShown(
        searchText = "", tagIds = listOf(tagId), filterByTags = true, onlyHiddenTag = false, hiddenTagId = null,
    ).first()

    private fun bookmark(id: Int, vararg tags: Tag) = BookmarkEntity(
        id = id, url = "http://example.com/$id", title = "Bookmark $id", excerpt = "", author = "", isPublic = 0,
        createdAt = "2020-01-01", modified = "2020-01-01", imageURL = "", hasContent = false, hasArchive = false,
        hasEbook = false, tags = tags.toList(), createArchive = false, createEbook = false,
    )
}
