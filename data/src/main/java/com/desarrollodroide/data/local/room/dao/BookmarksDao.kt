package com.desarrollodroide.data.local.room.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.desarrollodroide.data.local.room.entity.BookmarkEntity
import com.desarrollodroide.data.local.room.entity.BookmarkTagCrossRef
import kotlinx.coroutines.flow.Flow

/**
 * Temporary ids are epoch seconds (AddBookmarkUseCase), far above any sequential server id; the
 * same threshold as Bookmark.isTemporaryId.
 */
private const val MAX_SERVER_BOOKMARK_ID = 1_000_000

/** Below the 999 variables SQLite allows in one statement up to Android 11. */
private const val MAX_IDS_PER_STATEMENT = 900

@Dao
interface BookmarksDao {

  // Basic CRUD operations

  /**
   * Retrieves all bookmarks from the database.
   * @return A Flow of List<BookmarkEntity> representing all bookmarks.
   */
  @Query("SELECT * FROM bookmarks")
  fun getAll(): Flow<List<BookmarkEntity>>

  /**
   * Inserts a single bookmark into the database and returns the new rowId.
   * @param bookmark The BookmarkEntity to insert.
   * @return The new rowId for the inserted item.
   */
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBookmark(bookmark: BookmarkEntity): Long

  /**
   * Inserts a list of bookmarks into the database, replacing any existing entries with the same IDs.
   * @param bookmarks The list of BookmarkEntity objects to insert.
   */
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertAll(bookmarks: List<BookmarkEntity>)

  /**
   * Deletes all bookmarks from the database.
   */
  @Query("DELETE FROM bookmarks")
  suspend fun deleteAll()

  /**
   * Deletes a specific bookmark by its ID.
   * @param bookmarkId The ID of the bookmark to delete.
   * @return The number of rows affected (should be 1 if successful, 0 if the bookmark was not found).
   */
  @Query("DELETE FROM bookmarks WHERE id = :bookmarkId")
  suspend fun deleteBookmarkById(bookmarkId: Int): Int

  /**
   * Checks if the bookmarks table is empty.
   * @return true if the table is empty, false otherwise.
   */
  @Query("SELECT (SELECT COUNT(*) FROM bookmarks) == 0")
  suspend fun isEmpty(): Boolean

  /**
   * How many bookmarks the feed is showing, as it changes. The library's header shows it.
   *
   * Paging has no total, so this repeats the feed's rules in one query: the search and the tag
   * filter of the paging queries below, plus the hidden tag rule GetLocalPagingBookmarksUseCase
   * applies on top of them. Change one and the other has to follow, or the header and the list
   * disagree.
   *
   * - [onlyHiddenTag]: only bookmarks carrying the hidden tag (none if there is no hidden tag).
   * - [filterByTags]: bookmarks carrying any of [tagIds]. The hidden tag is not excluded here,
   *   the same as in the feed.
   * - neither: everything except bookmarks carrying the hidden tag.
   */
  @Query("""
        SELECT COUNT(*) FROM bookmarks
        WHERE (:searchText = ''
            OR title LIKE '%' || :searchText || '%'
            OR excerpt LIKE '%' || :searchText || '%'
            OR url LIKE '%' || :searchText || '%')
        AND CASE
            WHEN :onlyHiddenTag THEN EXISTS (
                SELECT 1 FROM bookmark_tag_cross_ref
                WHERE bookmark_tag_cross_ref.bookmarkId = bookmarks.id
                AND bookmark_tag_cross_ref.tagId = :hiddenTagId)
            WHEN :filterByTags THEN EXISTS (
                SELECT 1 FROM bookmark_tag_cross_ref
                WHERE bookmark_tag_cross_ref.bookmarkId = bookmarks.id
                AND bookmark_tag_cross_ref.tagId IN (:tagIds))
            ELSE NOT EXISTS (
                SELECT 1 FROM bookmark_tag_cross_ref
                WHERE bookmark_tag_cross_ref.bookmarkId = bookmarks.id
                AND bookmark_tag_cross_ref.tagId = :hiddenTagId)
        END
    """)
  fun countShown(
    searchText: String,
    tagIds: List<Int>,
    filterByTags: Boolean,
    onlyHiddenTag: Boolean,
    hiddenTagId: Int?,
  ): Flow<Int>

  // Paging operations

  /**
   * Retrieves bookmarks for paging, filtered by search text and tags.
   * @param searchText The text to search for in the title, excerpt or url.
   * @param tagIds The list of tag IDs to filter by.
   * @return A PagingSource of BookmarkEntity objects.
   */
  @Query("""
        SELECT * FROM bookmarks
        WHERE (:searchText = ''
            OR title LIKE '%' || :searchText || '%'
            OR excerpt LIKE '%' || :searchText || '%'
            OR url LIKE '%' || :searchText || '%')
        AND EXISTS (
            SELECT 1 FROM bookmark_tag_cross_ref 
            WHERE bookmark_tag_cross_ref.bookmarkId = bookmarks.id
            AND bookmark_tag_cross_ref.tagId IN (:tagIds)
        )
        ORDER BY id DESC
    """)
  fun getPagingBookmarks(
    searchText: String,
    tagIds: List<Int>
  ): PagingSource<Int, BookmarkEntity>

  /**
   * Retrieves bookmarks for paging, filtered by search text without considering tags.
   *
   * Matches the title, the excerpt and the url. Title alone was too narrow to be useful now that
   * this backs the feed's own field: the web searches the content as well, which is not stored
   * locally, so the url is the closest stand-in the cache has.
   *
   * @param searchText The text to search for in the title, excerpt or url.
   * @return A PagingSource of BookmarkEntity objects.
   */
  @Query("""
        SELECT * FROM bookmarks
        WHERE title LIKE '%' || :searchText || '%'
           OR excerpt LIKE '%' || :searchText || '%'
           OR url LIKE '%' || :searchText || '%'
        ORDER BY id DESC
    """)
  fun getPagingBookmarksWithoutTags(searchText: String): PagingSource<Int, BookmarkEntity>

  /**
   * Retrieves bookmarks for paging, filtered by tags.
   * @param tagIds The list of tag IDs to filter by.
   * @return A PagingSource of BookmarkEntity objects.
   */
  @Query("""
        SELECT * FROM bookmarks
        WHERE EXISTS (
            SELECT 1 FROM bookmark_tag_cross_ref 
            WHERE bookmark_tag_cross_ref.bookmarkId = bookmarks.id
            AND bookmark_tag_cross_ref.tagId IN (:tagIds)
        )
        ORDER BY id DESC
    """)
  fun getPagingBookmarksByTags(tagIds: List<Int>): PagingSource<Int, BookmarkEntity>

  /**
   * Retrieves all bookmarks for paging without any filters.
   * @return A PagingSource of BookmarkEntity objects.
   */
  @Query("""
        SELECT * FROM bookmarks
        ORDER BY id DESC
    """)
  fun getAllPagingBookmarks(): PagingSource<Int, BookmarkEntity>

  // Tag-related operations

  /**
   * Inserts bookmark-tag cross references into the database.
   * @param crossRefs The list of BookmarkTagCrossRef objects to insert.
   */
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBookmarkTagCrossRefs(crossRefs: List<BookmarkTagCrossRef>)

  /**
   * Clears all bookmark-tag cross references from the database.
   */
  @Query("DELETE FROM bookmark_tag_cross_ref")
  suspend fun clearBookmarkTagCrossRefs()

  /**
   * Inserts a list of bookmarks along with their associated tags.
   * This method performs the following steps in a single transaction:
   * 1. Clears existing bookmark-tag cross references
   * 2. Deletes all existing bookmarks
   * 3. Inserts the new bookmarks
   * 4. Creates new bookmark-tag cross references for bookmarks with tags
   *
   * @param bookmarks The list of BookmarkEntity objects to insert, including their tags.
   */
  @Transaction
  suspend fun insertAllWithTags(bookmarks: List<BookmarkEntity>) {
    clearBookmarkTagCrossRefs()
    deleteAll()
    insertAll(bookmarks)
    val bookmarksWithTags = bookmarks.filter { it.tags.isNotEmpty() }
    bookmarksWithTags.forEach { bookmark ->
      val crossRefs = bookmark.tags.map { tag ->
        BookmarkTagCrossRef(bookmarkId = bookmark.id, tagId = tag.id)
      }
      insertBookmarkTagCrossRefs(crossRefs)
    }
  }

  /**
   * Removes cached bookmarks the server no longer returned, after a full sync has upserted
   * everything it did return. Together with [insertPageWithTags] this replaces the old
   * delete-everything-then-insert approach, which lost the whole cache if a sync failed part way.
   *
   * Rows under a temporary id are left alone. They are bookmarks whose create has not reached the
   * server yet, so no server listing can contain them; pruning them deleted the bookmark before its
   * create job ran, and the job then reported success over a row that no longer existed.
   *
   * The ids to keep are compared here rather than in the statement. As `NOT IN (:keepIds)` each
   * one was a variable, and a library larger than SQLite's limit failed every sync at this point.
   */
  @Transaction
  suspend fun deleteBookmarksNotIn(keepIds: List<Int>) {
    val keep = keepIds.toHashSet()
    getServerBookmarkIds()
      .filterNot { it in keep }
      .chunked(MAX_IDS_PER_STATEMENT)
      .forEach { deleteBookmarksByIds(it) }
  }

  /** Every stored id the server gave, so none of the temporary ones. */
  @Query("SELECT id FROM bookmarks WHERE id <= $MAX_SERVER_BOOKMARK_ID")
  suspend fun getServerBookmarkIds(): List<Int>

  /** At most [MAX_IDS_PER_STATEMENT] at a time: each id is a variable of the statement. */
  @Query("DELETE FROM bookmarks WHERE id IN (:ids)")
  suspend fun deleteBookmarksByIds(ids: List<Int>)

  /**
   * Appends a page of bookmarks and their tag cross references in one transaction.
   *
   * The counterpart to [insertAllWithTags] for paging: it keeps what is already cached instead of
   * clearing it, which is what a second or later page needs.
   */
  @Transaction
  suspend fun insertPageWithTags(bookmarks: List<BookmarkEntity>) {
    insertAll(bookmarks)
    bookmarks.forEach { bookmark ->
      // The server decides what tags a bookmark has, so its cross references are replaced rather
      // than added to. Only inserting meant a tag removed on the server stayed attached locally for
      // ever: it survived a full pull to refresh and there was no way to get rid of it from the app.
      deleteBookmarkTagCrossRefs(bookmark.id)
      if (bookmark.tags.isNotEmpty()) {
        insertBookmarkTagCrossRefs(
          bookmark.tags.map { tag -> BookmarkTagCrossRef(bookmarkId = bookmark.id, tagId = tag.id) }
        )
      }
    }
  }

  /**
   * Drops cross references pointing at bookmarks that are no longer stored.
   *
   * [deleteBookmarksNotIn] removes the bookmark rows but nothing cascades to this table, so rows
   * for deleted bookmarks piled up and kept their tags looking used.
   */
  @Query("DELETE FROM bookmark_tag_cross_ref WHERE bookmarkId NOT IN (SELECT id FROM bookmarks)")
  suspend fun deleteOrphanedTagCrossRefs()

  /**
   * Updates an existing bookmark in the local database.
   *
   * This method uses Room's @Update annotation, which generates the necessary SQL
   * to update the bookmark based on its primary key. If the bookmark doesn't exist
   * in the database, no action will be taken.
   *
   * @param bookmark The BookmarkEntity to be updated in the database.
   *                 It must have a valid ID that matches an existing entry.
   */
  @Update
  suspend fun updateBookmark(bookmark: BookmarkEntity)

  /**
   * Retrieves a list of all bookmark IDs from the local database.
   * This can be useful for performing operations on all bookmarks, such as
   * deleting or updating them.
   *
   * @return A list of all bookmark IDs in the database.
   */
  @Query("SELECT id FROM bookmarks")
  suspend fun getAllBookmarkIds(): List<Int>

  /**
   * Retrieves a bookmark by its ID.
   * This can be useful to determine if a bookmark already exists in the database
   * and if its version is outdated.
   *
   * @param bookmarkId The ID of the bookmark to retrieve.
   * @return The BookmarkEntity if found, or null otherwise.
   */
  @Query("SELECT * FROM bookmarks WHERE id = :bookmarkId")
  suspend fun getBookmarkById(bookmarkId: Int): BookmarkEntity?

  /**
   * Updates an existing bookmark in the local database, including its associated tags.
   *
   * This method performs the following steps in a single transaction:
   * 1. Updates the bookmark entity
   * 2. Deletes all existing tag associations for the bookmark
   * 3. Inserts new tag associations for the bookmark
   *
   * @param bookmark The BookmarkEntity to be updated in the database.
   *                 It must have a valid ID that matches an existing entry.
   */
  @Transaction
  suspend fun updateBookmarkWithTags(bookmark: BookmarkEntity) {
    updateBookmark(bookmark)
    deleteBookmarkTagCrossRefs(bookmark.id)
    val newCrossRefs = bookmark.tags.map { tag ->
      BookmarkTagCrossRef(bookmarkId = bookmark.id, tagId = tag.id)
    }
    insertBookmarkTagCrossRefs(newCrossRefs)
  }

  /**
   * Deletes all bookmark-tag cross references associated with a bookmark.
   *
   * @param bookmarkId The ID of the bookmark to delete associated tags for.
   */
  @Query("DELETE FROM bookmark_tag_cross_ref WHERE bookmarkId = :bookmarkId")
  suspend fun deleteBookmarkTagCrossRefs(bookmarkId: Int)

}