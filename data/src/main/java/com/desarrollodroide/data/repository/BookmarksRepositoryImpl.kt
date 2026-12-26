package com.desarrollodroide.data.repository

import com.desarrollodroide.model.serverTimestampNow
import android.util.Log
import kotlinx.coroutines.CancellationException
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.desarrollodroide.common.result.ErrorHandler
import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.extensions.removeTrailingSlash
import com.desarrollodroide.data.extensions.toJson
import com.desarrollodroide.data.helpers.SESSION_HAS_BEEN_EXPIRED
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.local.room.dao.BookmarkHtmlDao
import com.desarrollodroide.data.local.room.dao.TagDao
import com.desarrollodroide.data.mapper.*
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.EditedField
import com.desarrollodroide.model.ReadableContent
import com.desarrollodroide.model.Tag
import com.desarrollodroide.model.UpdateCachePayload
import com.desarrollodroide.network.model.BookmarkDTO
import com.desarrollodroide.network.model.BulkAddTagsPayloadDTO
import com.desarrollodroide.network.model.BookmarksDTO
import com.desarrollodroide.network.model.ReadableContentResponseDTO
import com.desarrollodroide.network.model.TagDTO
import com.desarrollodroide.network.retrofit.NetworkBoundResource
import com.desarrollodroide.network.retrofit.NetworkNoCacheResource
import com.desarrollodroide.network.retrofit.RetrofitNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class BookmarksRepositoryImpl(
    private val apiService: RetrofitNetwork,
    private val bookmarksDao: BookmarksDao,
    private val tagDao: TagDao,
    private val bookmarkHtmlDao: BookmarkHtmlDao,
    private val errorHandler: ErrorHandler,
    private val syncWorks: SyncWorks,
) : BookmarksRepository {

    private val TAG = "BookmarksRepository"

    /**
     * Counts the times the local library has been wiped, so a sync can tell that the one it started
     * writing is gone. The lock makes the check and the write one step: without it a page checked
     * just before a logout could still land just after.
     */
    private val libraryLock = Mutex()
    private var libraryWipes = 0

    override fun countBookmarks(
        tags: List<Tag>,
        searchText: String,
        showOnlyHiddenTag: Boolean,
        tagToHide: Tag?,
    ): Flow<Int> = bookmarksDao.countShown(
        // Trimmed as getLocalPagingBookmarks trims it, or a trailing space would count nothing.
        searchText = searchText.trim(),
        tagIds = tags.map { it.id },
        filterByTags = tags.isNotEmpty(),
        onlyHiddenTag = showOnlyHiddenTag,
        hiddenTagId = tagToHide?.id,
    )

    override fun getBookmarks(
        xSession: String,
        serverUrl: String
    ) = object :
        NetworkBoundResource<BookmarksDTO, List<Bookmark>>(errorHandler = errorHandler) {

        override suspend fun saveRemoteData(response: BookmarksDTO) {
            response.resolvedBookmarks()?.map { it.toEntityModel() }?.let { bookmarksList ->
                // One transaction: a crash between the delete and the insert used to leave the
                // user with an empty cache and nothing to read offline.
                bookmarksDao.insertAllWithTags(bookmarksList)
            }
        }

        override fun fetchFromLocal() = bookmarksDao.getAll().map { bookmarks ->
            bookmarks.map { it.toDomainModel() }
        }

        override suspend fun fetchFromRemote() = apiService.getBookmarks(
            xSessionId = xSession,
            url = "${serverUrl.removeTrailingSlash()}/api/bookmarks"
        )

        override fun shouldFetch(data: List<Bookmark>?) = true

    }.asFlow().flowOn(Dispatchers.IO)

    /**
     * Retrieves a paginated list of bookmarks from the local database using Room and Paging.
     *
     * Configurations:
     * - `pageSize = 30`: Suggests loading 30 items per page.
     * - `prefetchDistance = 2`: Prefetches 2 pages ahead of the currently loaded page.
     * - `enablePlaceholders = false`: Disables placeholders for unloaded items.
     *
     * Behavior:
     * - Although `pageSize` is set to 30, Room may initially load more items (90 in this case) as an optimization
     *   to reduce database queries and improve user experience during initial loads.
     * - Subsequent loads will fetch additional items in increments of 30 as the user scrolls.
     *
     * @param tags List of tags to filter bookmarks.
     * @param searchText Text to search bookmarks by title.
     * @return A Flow of paginated data to observe and update the UI as more data is loaded.
     */

    override fun getLocalPagingBookmarks(
        tags: List<Tag>,
        searchText: String
    ): Flow<PagingData<Bookmark>> {
        val processedSearchText = searchText.trim()
        val tagIds = tags.map { it.id }
        return Pager(
            config = PagingConfig(
                pageSize = 30,
                prefetchDistance = 2,
                enablePlaceholders = false
            ),
            pagingSourceFactory = {
                when {
                    processedSearchText.isNotEmpty() && tagIds.isNotEmpty() -> {
                        bookmarksDao.getPagingBookmarks(searchText = processedSearchText, tagIds = tagIds)
                    }
                    processedSearchText.isNotEmpty() && tagIds.isEmpty() -> {
                        bookmarksDao.getPagingBookmarksWithoutTags(searchText = processedSearchText)
                    }
                    processedSearchText.isEmpty() && tagIds.isNotEmpty() -> {
                        bookmarksDao.getPagingBookmarksByTags(tagIds = tagIds)
                    }
                    else -> {
                        bookmarksDao.getAllPagingBookmarks()
                    }
                }
            }
        ).flow.map { pagingData ->
            pagingData.map {
                it.toDomainModel()
            }
        }
    }

    /**
     * Synchronizes all bookmarks from the remote server to the local database.
     *
     * This method performs a full synchronization of all bookmarks, regardless of the current
     * pagination state or user scroll position. It fetches all pages of bookmarks from the server
     * and updates the local database accordingly.
     *
     * @param xSession The session token for authentication with the remote API.
     * @param serverUrl The base URL of the server API.
     * @return Flow<SyncStatus> A flow emitting the current status of the synchronization process.
     *
     * The flow emits the following states:
     * - SyncStatus.Started: When the sync process begins.
     * - SyncStatus.InProgress(currentPage: Int): As each page is being fetched and processed.
     * - SyncStatus.Completed(totalBookmarks: Int): When all bookmarks have been successfully synced.
     * - SyncStatus.Error(error: Result.ErrorType): If an error occurs during the sync process.
     *
     * Note: This method performs a complete sync independently of RemoteMediator.
     * Use it for full synchronization when RemoteMediator's on-demand loading is insufficient.
     */
    override suspend fun syncAllBookmarks(
        xSession: String,
        serverUrl: String,
    ): Flow<SyncStatus> = flow {
        var currentPage = 1
        var hasNextPage = true
        // Only ids are held across the whole sync, not entities. The previous version accumulated
        // every bookmark in memory and wrote nothing until the last page arrived, so a large
        // library was held twice over and a failure on any page discarded all the work.
        val seenIds = mutableListOf<Int>()
        val wipesAtStart = libraryLock.withLock { libraryWipes }
        // Runs [write] unless the user has logged out since the sync started. These pages belong to
        // that account, and the next one to sign in would find them in its library.
        suspend fun writeIfStillSignedIn(write: suspend () -> Unit): Boolean = libraryLock.withLock {
            (libraryWipes == wipesAtStart).also { if (it) write() }
        }
        try {
            emit(SyncStatus.Started)

            while (hasNextPage) {
                emit(SyncStatus.InProgress(currentPage))
                val bookmarksDto = apiService.getPagingBookmarks(
                    xSessionId = xSession,
                    url = "${serverUrl.removeTrailingSlash()}/api/bookmarks?page=$currentPage"
                )
                if (bookmarksDto.errorBody()?.string() == SESSION_HAS_BEEN_EXPIRED) {
                    emit(SyncStatus.Error(Result.ErrorType.SessionExpired(message = SESSION_HAS_BEEN_EXPIRED)))
                    return@flow
                }
                // Any other failure ends the sync here, before the prune. A 502 from a proxy has no
                // body, so it looked like the last page and everything after it was deleted.
                if (!bookmarksDto.isSuccessful) {
                    emit(SyncStatus.Error(Result.ErrorType.HttpError(statusCode = bookmarksDto.code())))
                    return@flow
                }
                val bookmarks = bookmarksDto.body()?.resolvedBookmarks()?.map { it.toEntityModel() }
                    ?: emptyList()

                // Written as it arrives, so the feed fills in progressively and a sync that dies
                // half way leaves the pages it did fetch rather than nothing. A bookmark with an
                // edit or a delete still waiting to upload keeps what this device has: its job
                // uploads the row as stored, so writing the server's copy over it lost the edit.
                // Read after the page arrives, so an edit saved during the request counts.
                val waiting = syncWorks.bookmarkIdsWithPendingChanges()
                val written = writeIfStillSignedIn {
                    bookmarksDao.insertPageWithTags(bookmarks.filter { it.id !in waiting })
                }
                if (!written) {
                    Log.d(TAG, "Logged out during the sync, stopping it")
                    return@flow
                }
                seenIds.addAll(bookmarks.map { it.id })

                hasNextPage = hasNextPage(bookmarksDto)
                if (hasNextPage) {
                    currentPage++
                }
            }

            // Prune only once every page has been accounted for. Deleting up front, as the old
            // code did, meant a failure mid-sync left the user with an empty cache.
            if (seenIds.isNotEmpty()) {
                val keepIds = (seenIds + syncWorks.bookmarkIdsWithPendingChanges()).distinct()
                writeIfStillSignedIn {
                    bookmarksDao.deleteBookmarksNotIn(keepIds)
                    bookmarksDao.deleteOrphanedTagCrossRefs()
                    bookmarkHtmlDao.deleteOrphanedHtml()
                }
            }
            Log.d(TAG, "Sync completed with ${seenIds.size} bookmarks")
            emit(SyncStatus.Completed(seenIds.size))
        } catch (e: Exception) {
            Log.e(TAG, "Error during sync: ${e.message}")
            emit(SyncStatus.Error(Result.ErrorType.Unknown(throwable = e)))
        }
    }

    private fun hasNextPage(bookmarksDto: Response<BookmarksDTO>): Boolean {
        val body = bookmarksDto.body() ?: return false
        val currentPage = body.resolvedPage() ?: return false
        val maxPage = body.resolvedMaxPage() ?: return false
        val bookmarks = body.resolvedBookmarks()

        return currentPage < maxPage && bookmarks?.isNotEmpty() == true
    }

    override suspend fun addBookmark(
        xSession: String,
        serverUrl: String,
        bookmark: Bookmark
    ): Bookmark {
        val response = apiService.addBookmark(
            url = "${serverUrl.removeTrailingSlash()}/api/bookmarks",
            xSessionId = xSession,
            body = bookmark.toAddBookmarkDTO().toJson()
        )
        if (response.isSuccessful) {
            response.body()?.resolvedBookmark()?.let {
                return it.withTagIds(xSession, serverUrl).toDomainModel()
            }
            throw IllegalStateException("Response body is null")
        } else {
            throw IllegalStateException("Error adding bookmark: ${response.errorBody()?.string()}")
        }
    }

    /**
     * Re-fetches one bookmark instead of the whole library.
     *
     * The pending banner used to say "pull to refresh", and pull to refresh walks every page: on a
     * library of ten thousand that is 334 requests to find out about one card. The list endpoint
     * accepts a keyword, so asking for the bookmark's own url is a single request.
     *
     * The row is replaced rather than updated, because a bookmark whose create has just landed
     * carries a temporary id locally and the server's real one remotely; an update keyed on the
     * old id would match nothing.
     */
    override suspend fun refreshBookmark(
        xSession: String,
        serverUrl: String,
        bookmark: Bookmark
    ): BookmarkRefresh {
        val response = apiService.getPagingBookmarks(
            xSessionId = xSession,
            url = "${serverUrl.removeTrailingSlash()}/api/bookmarks" +
                "?keyword=${URLEncoder.encode(bookmark.url, "UTF-8")}"
        )
        if (!response.isSuccessful) {
            return if (response.errorBody()?.string() == SESSION_HAS_BEEN_EXPIRED) {
                BookmarkRefresh.SessionExpired
            } else {
                BookmarkRefresh.Refused(response.code())
            }
        }
        // keyword is a substring match, so the response can hold more than the one asked for.
        val match = response.body()?.resolvedBookmarks()
            ?.firstOrNull { it.url == bookmark.url }
            ?: return BookmarkRefresh.NotOnServer

        val entity = match.toEntityModel()
        // The same rule as syncAllBookmarks, and read after the answer arrives for the same reason.
        // A bookmark with nothing scraped still offers Check after its tags are edited offline, and
        // its upload sends the row as stored: writing the server's copy here undid the edit.
        val waiting = syncWorks.bookmarkIdsWithPendingChanges()
        if (bookmark.id in waiting || entity.id in waiting) {
            return BookmarkRefresh.WaitingForUpload
        }
        if (entity.id != bookmark.id) {
            bookmarksDao.deleteBookmarkById(bookmark.id)
        }
        bookmarksDao.insertPageWithTags(listOf(entity))
        return BookmarkRefresh.Stored(entity.toDomainModel())
    }

    /**
     * Deletes a bookmark from the remote server.
     * The method uses a NetworkNoCacheResource to handle the network operation and error handling.
     *
     * @param xSession The session token for authentication with the remote API.
     * @param serverUrl The base URL of the server API.
     * @param bookmarkId The ID of the bookmark to be added.
     * @return A Flow emitting a Result<Bookmark> representing the outcome of the add operation.
     *         It can emit Loading, Success with the added bookmark, or Error states.
     */
    override suspend fun deleteBookmark(
        xSession: String,
        serverUrl: String,
        bookmarkId: Int
    ) {
        val response = apiService.deleteBookmarks(
            url = "${serverUrl.removeTrailingSlash()}/api/bookmarks",
            xSessionId = xSession,
            bookmarkIds = listOf(bookmarkId)
        )
        if (!response.isSuccessful) {
            throw IllegalStateException("Error deleting bookmark: ${response.errorBody()?.string()}")
        }
    }

    /**
     * Edits an existing bookmark both on the remote server and in the local database.
     *
     * This method performs the following steps:
     * 1. Sends an edit request to the remote server.
     * 2. If the server update is successful, updates the local database.
     * 3. Emits the updated bookmark if both operations are successful.
     *
     * The method uses a NetworkNoCacheResource to handle the network operation and error handling.
     *
     * @param xSession The session token for authentication with the remote API.
     * @param serverUrl The base URL of the server API.
     * @param bookmark The Bookmark object containing the updated information.
     * @return A Flow emitting a Result<Bookmark> representing the outcome of the edit operation.
     *         It can emit Loading, Success with the updated bookmark, or Error states.
     */
    override suspend fun editBookmark(
        xSession: String,
        serverUrl: String,
        bookmark: Bookmark,
        removedTagNames: Set<String>,
        editedFields: Set<EditedField>,
    ): Bookmark {
        // The PUT overwrites url, title and excerpt with whatever it is sent, and an edit can wait
        // offline for days. Sent as this device last saw it, the row undid anything another
        // client had changed meanwhile. So each of those comes from the server's current copy,
        // except a title or excerpt the user changed in the editor: that one is theirs, even
        // when they emptied it.
        val serverCopy = findOnServer(xSession, serverUrl, bookmark)
            ?: throw IllegalStateException("Bookmark ${bookmark.id} is no longer on the server at ${bookmark.url}")
        val merged = bookmark.copy(
            url = serverCopy.url ?: bookmark.url,
            title = if (EditedField.TITLE in editedFields) bookmark.title else serverCopy.title ?: bookmark.title,
            excerpt = if (EditedField.EXCERPT in editedFields) bookmark.excerpt else serverCopy.excerpt ?: bookmark.excerpt,
        )
        val response = apiService.editBookmark(
            url = "${serverUrl.removeTrailingSlash()}/api/bookmarks",
            xSessionId = xSession,
            body = merged.toEditBookmarkDTO().toEditBookmarkJson()
        )
        if (response.isSuccessful) {
            response.body()?.resolvedBookmark()?.let { editedDTO ->
                // The legacy update adds tags but never removes one: Shiori 1.8.0 answers 200 with
                // a removed tag still attached. Only the tags the user took off are removed, one
                // by one. Removing "whatever the server has that this copy lacks" also stripped
                // tags added on the web, or by "Add tags to selected", since this copy was synced
                // (QA 2026-09-24, M-03); and the bulk route it used refuses an empty set, so the
                // last tag of a bookmark could never be removed (M-02).
                val wantedNames = bookmark.tags.map { it.name }.toSet()
                val editedId = editedDTO.id
                val toRemove = editedDTO.tags.orEmpty()
                    .filter { it.name in removedTagNames && it.name !in wantedNames }
                if (editedId != null) {
                    toRemove.mapNotNull { it.id }.forEach { tagId ->
                        removeTagFromBookmark(xSession, serverUrl, editedId, tagId)
                    }
                }
                val bookmarkDTO = editedDTO.copy(tags = editedDTO.tags.orEmpty() - toRemove.toSet())
                    .withTagIds(xSession, serverUrl)
                // TODO force fields to avoid invalid backend response
                val updatedEntity = bookmarkDTO.toEntityModel().copy(
                    hasEbook = bookmark.hasEbook,
                    createEbook = bookmark.createEbook
                )
                // WithTags, because an edit can change them. The plain update only writes the
                // bookmark row and leaves bookmark_tag_cross_ref as it was, so tag filtering went
                // on using the old tags. It looked fine only because the caller then ran a full
                // sync, whose insertPageWithTags rebuilds that table: a whole walk of the server
                // papering over a stale write two lines away.
                bookmarksDao.updateBookmarkWithTags(updatedEntity)
                tagDao.addMissingTags(updatedEntity.tags.map { it.toEntityModel() })
                return updatedEntity.toDomainModel()
            }
            throw IllegalStateException("Response body is null")
        } else {
            throw IllegalStateException("${response.errorBody()?.string()}")
        }
    }

    /**
     * The bookmark with every tag's id filled in.
     *
     * Shiori answers a create and an edit with id 0 for each tag that existed already, and gives
     * the id only of those it has just made. Stored like that, the bookmark was missing from the
     * tag's filter until the next full sync, and "Add tags", which sets the whole list by id, had
     * no way to name the tag and took it off the bookmark on the server.
     *
     * The names are looked up in the tags stored here, and in the server's for one made elsewhere.
     * By then the upload is done, so a tag that can't be found keeps its 0 rather than failing it.
     */
    private suspend fun BookmarkDTO.withTagIds(xSession: String, serverUrl: String): BookmarkDTO {
        fun TagDTO.hasNoId() = (id ?: 0) == 0
        if (tags.orEmpty().none { it.hasNoId() }) return this
        val ids = tagDao.getAllTags().first().filter { it.id > 0 }.associate { it.name.lowercase() to it.id }.toMutableMap()
        if (tags.orEmpty().any { it.hasNoId() && it.name?.lowercase() !in ids }) {
            try {
                apiService.getTags(
                    authorization = "Bearer $xSession",
                    url = "${serverUrl.removeTrailingSlash()}/api/v1/tags",
                ).body()?.message.orEmpty().forEach { tag ->
                    tag.name?.let { name -> tag.id?.let { ids[name.lowercase()] = it } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BookmarksRepository", "Could not look up the ids of the bookmark's tags", e)
            }
        }
        return copy(tags = tags?.map { if (it.hasNoId()) it.copy(id = ids[it.name?.lowercase()] ?: 0) else it })
    }

    private suspend fun removeTagFromBookmark(token: String, serverUrl: String, bookmarkId: Int, tagId: Int) {
        val response = apiService.removeTagFromBookmark(
            url = "${serverUrl.removeTrailingSlash()}/api/v1/bookmarks/$bookmarkId/tags",
            authorization = "Bearer $token",
            body = "{\"tag_id\":$tagId}",
        )
        if (!response.isSuccessful) {
            throw IllegalStateException("${response.errorBody()?.string()}")
        }
    }

    /**
     * The server's current copy of [bookmark], or null when it has no bookmark with that id.
     *
     * The legacy API has no read by id; the list takes a keyword that matches urls as substrings,
     * so the copy is looked for by id among the results for the bookmark's own url.
     */
    private suspend fun findOnServer(xSession: String, serverUrl: String, bookmark: Bookmark): BookmarkDTO? {
        var page = 1
        while (true) {
            val response = apiService.getPagingBookmarks(
                xSessionId = xSession,
                url = "${serverUrl.removeTrailingSlash()}/api/bookmarks" +
                    "?keyword=${URLEncoder.encode(bookmark.url, "UTF-8")}&page=$page"
            )
            if (!response.isSuccessful) {
                // The body carries "session has been expired", which is what makes the worker renew it.
                throw IllegalStateException("${response.errorBody()?.string()}")
            }
            response.body()?.resolvedBookmarks()?.firstOrNull { it.id == bookmark.id }?.let { return it }
            if (!hasNextPage(response)) return null
            page++
        }
    }


    override suspend fun addTagsToBookmarks(
        token: String,
        serverUrl: String,
        bookmarkIds: List<Int>,
        tagIds: List<Int>,
    ): List<Bookmark> {
        val response = apiService.addTagsToBookmarks(
            url = "${serverUrl.removeTrailingSlash()}/api/v1/bookmarks/bulk/tags",
            authorization = "Bearer $token",
            body = BulkAddTagsPayloadDTO(
                bookmarkIds = bookmarkIds,
                tagIds = tagIds,
            ).toJson(),
        )
        if (!response.isSuccessful) {
            throw RequestRefusedException(response.code(), "${response.errorBody()?.string()}")
        }
        val updated = response.body()?.message.orEmpty()
        if (updated.isNotEmpty()) {
            updated.forEach { dto -> bookmarksDao.updateBookmarkWithTags(dto.toEntityModel()) }
            return updated.map { it.toDomainModel() }
        }
        // Shiori 1.8.0 answers {"ok":true,"message":null}: nothing came back to store. Left like
        // that, Room never learnt the new tags, the card didn't show them, and the next edit of
        // the bookmark uploaded the old set (QA 2026-09-24, M-03). Only the tags are added here;
        // the rest of the row may hold an edit still waiting to upload.
        val added = tagDao.getAllTags().first().filter { it.id in tagIds }.map { it.toDomainModel() }
        return bookmarkIds.mapNotNull { id ->
            val row = bookmarksDao.getBookmarkById(id) ?: return@mapNotNull null
            val merged = row.copy(tags = (row.tags + added.filter { tag -> row.tags.none { it.name == tag.name } }))
            bookmarksDao.updateBookmarkWithTags(merged)
            merged.toDomainModel()
        }
    }

    override suspend fun updateBookmarkCacheV1(
        token: String,
        serverUrl: String,
        updateCachePayload: UpdateCachePayload,
        bookmark: Bookmark?,
    ): List<Bookmark>  {
        val response = apiService.updateBookmarksCacheV1(
            url = "${serverUrl.removeTrailingSlash()}/api/v1/bookmarks/cache",
            authorization = "Bearer $token",
            // The v1 endpoint reads snake_case (keep_metadata, create_archive, create_ebook,
            // skip_exist). Sending the legacy camelCase DTO meant Go dropped every flag as an
            // unknown field and defaulted them to false, so the dialog's checkboxes did nothing.
            body = updateCachePayload.toV1DTO().toJson()
        )
        if (response.isSuccessful) {
            response.body()?.let {
                it.message?.forEach { dto->
                    // TODO change to toEntityModel when backend is fixed
                    val updatedEntity = dto.toEntityModel().copy(
                        // The response carries a freshly scraped title and excerpt that the
                        // server does not persist on the bookmark itself. Writing them here made
                        // the card show a new title straight after an update, which the next pull
                        // to refresh then overwrote with the old one from the list endpoint. Seen
                        // live: raw url -> "Kotlin Docs | Kotlin" -> raw url again. Keep whatever
                        // the list endpoint is going to hand back, so the card does not change
                        // and then change back.
                        title = bookmark?.title ?: dto.title.orEmpty(),
                        excerpt = bookmark?.excerpt ?: dto.excerpt.orEmpty(),
                        createEbook = if (updateCachePayload.createEbook) true else bookmark?.createEbook?: false,
                        createArchive = if (updateCachePayload.createArchive) true else bookmark?.createArchive?: false,
                        hasEbook = if (updateCachePayload.createEbook) true else bookmark?.hasEbook?: false,
                        hasArchive = if (updateCachePayload.createArchive) true else bookmark?.hasArchive?: false,
                        modified = serverTimestampNow()
                    )
                    bookmarksDao.updateBookmark(updatedEntity)
                }
               return  it.message?.map { it.toDomainModel() }?: emptyList()
            }
            throw IllegalStateException("Response body is null")
        } else {
            throw IllegalStateException("${response.errorBody()?.string()}")
        }
    }

    /**
     * Wipes the local cache. Used on logout.
     *
     * Tags and their cross references go too. Deleting only the bookmarks left the previous
     * account's tags in the database and fifteen cross references pointing at rows that no longer
     * existed, so the next person to sign in on that device inherited them.
     *
     * A sync still running stops writing from here on: see [syncAllBookmarks].
     */
    override suspend fun deleteAllLocalBookmarks() = libraryLock.withLock {
        libraryWipes++
        bookmarksDao.deleteAll()
        bookmarksDao.clearBookmarkTagCrossRefs()
        tagDao.deleteAllTags()
        bookmarkHtmlDao.deleteAll()
    }

    override fun getBookmarkReadableContent(
        token: String,
        serverUrl: String,
        bookmarkId: Int
    ) = object :
        NetworkNoCacheResource<ReadableContentResponseDTO, ReadableContent>(errorHandler = errorHandler) {
        override suspend fun fetchFromRemote(): Response<ReadableContentResponseDTO> = apiService.getBookmarkReadableContent(
            url = "${serverUrl.removeTrailingSlash()}/api/v1/bookmarks/${bookmarkId}/readable",
            authorization = "Bearer $token",
        )

        override fun fetchResult(data: ReadableContentResponseDTO): Flow<ReadableContent> {
            return flow {
                    emit(data.toDomainModel())
            }
        }
    }.asFlow().flowOn(Dispatchers.IO)
}

sealed class SyncStatus {
    data object Started : SyncStatus()
    data class InProgress(val currentPage: Int) : SyncStatus()
    data class Completed(val totalSynced: Int) : SyncStatus()
    data class Error(val error: Result.ErrorType) : SyncStatus()
}
