package com.desarrollodroide.data.repository

import androidx.paging.PagingData
import kotlinx.coroutines.flow.Flow
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.EditedField
import com.desarrollodroide.common.result.Result
import com.desarrollodroide.model.ReadableContent
import com.desarrollodroide.model.Tag
import com.desarrollodroide.model.UpdateCachePayload

interface BookmarksRepository {

  /**
   * How many bookmarks the feed shows for this filter, kept up to date.
   *
   * The feed pages without placeholders, so the paging data never knows the total; this does,
   * from Room, without a request. Takes the same arguments as the feed, so the library's header
   * counts what the list is showing rather than everything on the device.
   */
  fun countBookmarks(
    tags: List<Tag>,
    searchText: String,
    showOnlyHiddenTag: Boolean,
    tagToHide: Tag?,
  ): Flow<Int>

  fun getBookmarks(
    xSession: String,
    serverUrl: String
  ): Flow<Result<List<Bookmark>?>>

  suspend fun addBookmark(
    xSession: String,
    serverUrl: String,
    bookmark: Bookmark
  ): Bookmark

  /**
   * Re-fetches one bookmark rather than walking every page of the server.
   *
   * The list endpoint takes a keyword, so asking for the bookmark's own url costs a single
   * request. A full sync for one card meant a request per thirty bookmarks in the library.
   */
  suspend fun refreshBookmark(
    xSession: String,
    serverUrl: String,
    bookmark: Bookmark
  ): BookmarkRefresh

  suspend fun deleteBookmark(
    xSession: String,
    serverUrl: String,
    bookmarkId: Int
  )

  /**
   * Uploads [bookmark] as it is in Room. [removedTagNames] are the tags the user took off it:
   * only those are removed on the server, so a tag added elsewhere since the last sync survives.
   * The url, title and excerpt are sent as the server has them now, except the [editedFields],
   * which are sent as the user left them.
   */
  suspend fun editBookmark(
    xSession: String,
    serverUrl: String,
    bookmark: Bookmark,
    removedTagNames: Set<String> = emptySet(),
    editedFields: Set<EditedField> = emptySet(),
  ): Bookmark

  suspend fun deleteAllLocalBookmarks()

  /**
   * Sets the tags on the given bookmarks. This replaces what they had, it does not merge, so the
   * caller has to send the full set it wants each bookmark to end up with.
   */
  suspend fun addTagsToBookmarks(
    token: String,
    serverUrl: String,
    bookmarkIds: List<Int>,
    tagIds: List<Int>,
  ): List<Bookmark>

  suspend fun updateBookmarkCacheV1(
    token: String,
    serverUrl: String,
    updateCachePayload: UpdateCachePayload,
    bookmark: Bookmark?,
  ): List<Bookmark>

  fun getBookmarkReadableContent(
    token: String,
    serverUrl: String,
    bookmarkId: Int
  ): Flow<Result<ReadableContent>>

  suspend fun syncAllBookmarks(
    xSession: String,
    serverUrl: String
  ): Flow<SyncStatus>

  fun getLocalPagingBookmarks(
    tags: List<Tag>,
    searchText: String
  ): Flow<PagingData<Bookmark>>

}

/** What asking the server about one bookmark came to. */
sealed interface BookmarkRefresh {

  /** The server has no bookmark at that url. */
  data object NotOnServer : BookmarkRefresh

  /** The server's copy is in Room, so the card redraws from it. */
  data class Stored(val bookmark: Bookmark) : BookmarkRefresh

  /**
   * Nothing was written: the bookmark has an edit or a delete waiting to upload, and that job
   * sends the row as it is stored. The upload writes the server's answer to Room when it lands.
   */
  data object WaitingForUpload : BookmarkRefresh

  /** The server no longer accepts the session: the user has to log in again. */
  data object SessionExpired : BookmarkRefresh

  /** The server, or a proxy in front of it, answered with an error. */
  data class Refused(val statusCode: Int) : BookmarkRefresh
}

/** The server answered a request with an error. The message is the answer's body, as it came. */
class RequestRefusedException(val statusCode: Int, body: String) : IllegalStateException(body)
