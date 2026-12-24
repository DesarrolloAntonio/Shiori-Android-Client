package com.desarrollodroide.data.local.room.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.desarrollodroide.data.local.room.entity.BookmarkEntity
import com.desarrollodroide.data.local.room.entity.TagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TagDao {
    @Query("SELECT * FROM tags")
    fun getAllTags(): Flow<List<TagEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTag(tag: TagEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllTags(tags: List<TagEntity>)

    /**
     * Adds the [tags] of a bookmark that has just uploaded, if they are not in the list yet: a tag
     * typed in the editor has no id until the server answers.
     *
     * The ones already here are left as they are. The tags inside a bookmark carry no count, only
     * the server's tag list does, and writing them over that emptied the counters.
     */
    @Transaction
    suspend fun addMissingTags(tags: List<TagEntity>) {
        deletePlaceholderTags()
        insertNewTags(tags.filter { it.id > 0 }.map { it.copy(nBookmarks = countBookmarksWithTag(it.id)) })
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNewTags(tags: List<TagEntity>)

    /** Versions up to 1.54.00 stored a typed tag as -1, and its chip matched nothing. */
    @Query("DELETE FROM tags WHERE id < 1")
    suspend fun deletePlaceholderTags()

    @Query("""
        SELECT COUNT(*) FROM bookmark_tag_cross_ref bt
        INNER JOIN bookmarks b ON b.id = bt.bookmarkId
        WHERE bt.tagId = :tagId
    """)
    suspend fun countBookmarksWithTag(tagId: Int): Int

    @Delete
    suspend fun deleteTag(tag: TagEntity)

    @Query("DELETE FROM tags")
    suspend fun deleteAllTags()

    /**
     * Replaces the cached tags in one transaction. As two separate calls, a failure between them
     * left the user with no tags at all.
     */
    @Transaction
    suspend fun replaceAllTags(tags: List<TagEntity>) {
        deleteAllTags()
        insertAllTags(tags)
    }

    /**
     * Deletes a tag, and takes it off the bookmarks that carry it.
     *
     * Each bookmark keeps its own copy of its tags, which the card draws and an edit uploads by
     * name. Left there, the next edit of such a bookmark created the tag again on the server.
     */
    @Transaction
    suspend fun deleteTagById(tagId: Int) {
        deleteTagRow(tagId)
        deleteCrossRefsOfTag(tagId)
        updateBookmarks(
            bookmarksCarrying(tagId).map { row -> row.copy(tags = row.tags.filterNot { it.id == tagId }) }
        )
    }

    /** Renames a tag, on the bookmarks that carry it too: see [deleteTagById]. */
    @Transaction
    suspend fun renameTag(tagId: Int, name: String) {
        renameTagRow(tagId, name)
        updateBookmarks(
            bookmarksCarrying(tagId).map { row ->
                row.copy(tags = row.tags.map { if (it.id == tagId) it.copy(name = name) else it })
            }
        )
    }

    /**
     * Read from the bookmarks' own copy and not through the cross references, which a bookmark
     * added on this device does not have until the next full sync.
     */
    private suspend fun bookmarksCarrying(tagId: Int): List<BookmarkEntity> =
        bookmarksMentioningTagId(tagId).filter { row -> row.tags.any { it.id == tagId } }

    /** The tags are stored as JSON, so this is a first cut: looking for 1 also finds 12. */
    @Query("""SELECT * FROM bookmarks WHERE tags LIKE '%"id":' || :tagId || '%'""")
    suspend fun bookmarksMentioningTagId(tagId: Int): List<BookmarkEntity>

    @Update
    suspend fun updateBookmarks(bookmarks: List<BookmarkEntity>)

    @Query("DELETE FROM tags WHERE id = :tagId")
    suspend fun deleteTagRow(tagId: Int)

    @Query("DELETE FROM bookmark_tag_cross_ref WHERE tagId = :tagId")
    suspend fun deleteCrossRefsOfTag(tagId: Int)

    @Query("UPDATE tags SET name = :name WHERE id = :tagId")
    suspend fun renameTagRow(tagId: Int, name: String)

    @Transaction
    @Query("""
        SELECT DISTINCT t.* 
        FROM tags t
        LEFT JOIN bookmark_tag_cross_ref bt ON t.id = bt.tagId 
        ORDER BY t.name
    """)
    fun observeAllTags(): Flow<List<TagEntity>>
}
