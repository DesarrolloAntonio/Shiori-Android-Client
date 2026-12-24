package com.desarrollodroide.data.repository.workers

import com.desarrollodroide.model.serverTimestampNow
import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.desarrollodroide.data.extensions.isTimestampId
import com.desarrollodroide.data.extensions.toBean
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.local.room.dao.TagDao
import com.desarrollodroide.data.mapper.toDomainModel
import com.desarrollodroide.data.mapper.toEntityModel
import com.desarrollodroide.data.mapper.toProtoEntity
import com.desarrollodroide.network.model.SessionDTO
import com.desarrollodroide.data.repository.AuthRepository
import com.desarrollodroide.data.repository.BookmarksRepository
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.data.repository.editedFieldsFromString
import com.desarrollodroide.data.repository.removedTagNamesFromJson
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.EditedField
import com.desarrollodroide.model.SyncOperationType
import kotlinx.coroutines.flow.first
import org.koin.core.component.inject
import org.koin.core.component.KoinComponent
import com.desarrollodroide.data.helpers.SESSION_HAS_BEEN_EXPIRED
import com.desarrollodroide.model.UpdateCachePayload
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.firstOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class BookmarkNotFoundException(bookmarkId: Int) :
    Exception("Bookmark not found for ID: $bookmarkId")

class SyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params), KoinComponent {

    private val bookmarksRepository: BookmarksRepository by inject()
    private val bookmarksDao: BookmarksDao by inject()
    private val tagDao: TagDao by inject()
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource by inject()
    private val authRepository: AuthRepository by inject()
    private val syncWorks: SyncWorks by inject()

    override suspend fun doWork(): Result {
        val operationType = inputData.getString("operationType")?.let { SyncOperationType.valueOf(it) }
        val bookmarkId = inputData.getInt("bookmarkId", -1)
        val updateCachePayload = inputData.getString("updateCachePayload")?.toBean<UpdateCachePayload>()
        val removedTagNames = removedTagNamesFromJson(inputData.getString("removedTags"))
        val editedFields = editedFieldsFromString(inputData.getString("editedFields"))

        Log.v("SyncWorker", "Performing sync operation: $operationType")
        Log.v("SyncWorker", "BookmarkId: $bookmarkId")
        Log.v("SyncWorker", "UpdateCachePayload: $updateCachePayload")

        if (operationType == null || bookmarkId == -1) {
            return Result.failure()
        }

        return try {
            val xSession = settingsPreferenceDataSource.getSession()
            val serverUrl = settingsPreferenceDataSource.getUrl()
            val token = settingsPreferenceDataSource.getToken()

            try {
                performSyncOperation(
                    xSession = xSession,
                    serverUrl = serverUrl,
                    operationType = operationType,
                    bookmarkId = bookmarkId,
                    updateCachePayload = updateCachePayload,
                    removedTagNames = removedTagNames,
                    editedFields = editedFields,
                    token = token
                )
                Log.v("SyncWorker", "Sync completed successfully")
                Result.success()
            } catch (e: Exception) {
                if (isSessionExpiredException(e)) {
                    val sessionRefreshed = refreshSession()
                    if (sessionRefreshed) {
                        try {
                            val newSession = settingsPreferenceDataSource.getSession()
                            performSyncOperation(
                                xSession = newSession,
                                serverUrl = serverUrl,
                                operationType = operationType,
                                bookmarkId = bookmarkId,
                                updateCachePayload = updateCachePayload,
                                removedTagNames = removedTagNames,
                                editedFields = editedFields,
                                token = settingsPreferenceDataSource.getToken()
                            )
                            Log.v("SyncWorker", "Sync completed successfully after session refresh")
                            Result.success()
                        } catch (retryException: Exception) {
                            Log.e("SyncWorker", "Error after session refresh: ${retryException.message}")
                            retryOrGiveUp()
                        }
                    } else {
                        Log.e("SyncWorker", "Failed to refresh session")
                        forgetRefusedSession(refused = xSession)
                        retryOrGiveUp()
                    }
                } else if (e is BookmarkNotFoundException) {
                    Log.w("SyncWorker", "Bookmark not found, marking as success to avoid retry loop: ${e.message}")
                    Result.success()
                } else {
                    Log.e("SyncWorker", "Error during sync: ${e.message}", e)
                    retryOrGiveUp()
                }
            }
        } catch (e: Exception) {
            Log.e("SyncWorker", "Unexpected error: ${e.message}")
            retryOrGiveUp()
        }
    }


    /**
     * The server refused this session and there is no way to get a new one from here.
     *
     * The app used to go on looking signed in: a share said "Bookmark saved" and queued a job that
     * could never run, and nobody found out unless they opened the app. Dropping the session makes
     * the next share and the next start ask for a login.
     *
     * Only the session goes. Unlike a logout, bookmarks and queued changes stay. So does the server
     * url, so the jobs still waiting get the same refusal rather than failing on an empty url. A
     * session saved since this job started is someone logging back in, and is left alone.
     */
    private suspend fun forgetRefusedSession(refused: String) {
        if (settingsPreferenceDataSource.getSession() != refused) return
        settingsPreferenceDataSource.saveUser(
            password = "",
            session = SessionDTO(null, null, null).toProtoEntity(),
            serverUrl = settingsPreferenceDataSource.getUrl(),
        )
    }

    private suspend fun refreshSession(): Boolean {
        val serverUrl = settingsPreferenceDataSource.getUrl()
        val rememberedUser = settingsPreferenceDataSource.getUser().first()

        if (rememberedUser.account.userName.isEmpty() || rememberedUser.account.password.isEmpty()) {
            return false
        }

        return authRepository.sendLoginV1(
            username = rememberedUser.account.userName,
            password = rememberedUser.account.password,
            serverUrl = serverUrl
        )
            .filterNot { it is com.desarrollodroide.common.result.Result.Loading }
            .firstOrNull()?.let { result ->
                when (result) {
                    is com.desarrollodroide.common.result.Result.Success -> true
                    else -> false
                }
            } ?: false
    }

    private suspend fun performSyncOperation(
        xSession: String,
        serverUrl: String,
        operationType: SyncOperationType,
        bookmarkId: Int,
        updateCachePayload: UpdateCachePayload?,
        removedTagNames: Set<String>,
        editedFields: Set<EditedField>,
        token: String
    ) {
        when (operationType) {
            SyncOperationType.CREATE -> {
                val updatedBookmark = syncCreateBookmark(xSession, serverUrl, bookmarkId)
                // The request lasts as long as the server takes to read the page, and the user can
                // delete the bookmark meanwhile. That job only knew the temporary id, so it is the
                // one just created that has to go. The delete is what is asked for, not the
                // missing row: Check removes it too, when it stores the server's copy.
                val rowWasThere = bookmarksDao.deleteBookmarkById(bookmarkId) > 0
                bookmarksDao.deleteBookmarkTagCrossRefs(bookmarkId)
                when {
                    !rowWasThere && syncWorks.hasDeleteFor(bookmarkId) ->
                        syncWorks.scheduleSyncWork(SyncOperationType.DELETE, updatedBookmark)
                    // A logout emptied the table. The bookmark is not the next account's.
                    !rowWasThere && settingsPreferenceDataSource.getSession().isEmpty() -> Unit
                    else -> {
                        bookmarksDao.insertPageWithTags(listOf(updatedBookmark.toEntityModel(
                            modified = serverTimestampNow()
                        )))
                        tagDao.addMissingTags(updatedBookmark.tags.map { it.toEntityModel() })
                    }
                }
                val outputData = workDataOf(
                    "syncResult" to "SUCCESS",
                    "originalBookmarkId" to bookmarkId,
                    "newBookmarkId" to updatedBookmark.id
                )
                Result.success(outputData)
            }
            SyncOperationType.UPDATE -> {
                if (bookmarkId.isTimestampId()) {
                    Result.success()
                } else {
                    syncUpdateBookmark(xSession, serverUrl, bookmarkId, removedTagNames, editedFields)
                }
            }
            SyncOperationType.DELETE -> syncDeleteBookmark(xSession, serverUrl, bookmarkId)
            SyncOperationType.CACHE -> syncCacheBookmark(token, serverUrl, bookmarkId, updateCachePayload)

        }
    }

    private fun isSessionExpiredException(e: Exception): Boolean {
        return e.message?.contains(SESSION_HAS_BEEN_EXPIRED) == true
    }

    /**
     * Retry, but not for ever.
     *
     * WorkManager backs off exponentially and keeps a job alive across reboots, so a permanently
     * failing operation used to retry until the user cleared the app data, waking the radio each
     * time. Anything still failing after this many attempts is not transient.
     */
    private fun retryOrGiveUp(): Result =
        if (hasRunOutOfAttempts(runAttemptCount)) {
            Log.e("SyncWorker", "Giving up after ${runAttemptCount + 1} attempts")
            Result.failure()
        } else {
            Result.retry()
        }

    private suspend fun syncCreateBookmark(xSession: String, serverUrl: String, bookmarkId: Int): Bookmark {
        val bookmark = bookmarksDao.getBookmarkById(bookmarkId)?.toDomainModel()
            ?: throw BookmarkNotFoundException(bookmarkId)
        return bookmarksRepository.addBookmark(xSession, serverUrl, bookmark)
    }

    private suspend fun syncUpdateBookmark(
        xSession: String,
        serverUrl: String,
        bookmarkId: Int,
        removedTagNames: Set<String>,
        editedFields: Set<EditedField>,
    ) {
        val bookmark = bookmarksDao.getBookmarkById(bookmarkId)?.toDomainModel()
            ?: throw BookmarkNotFoundException(bookmarkId)
        bookmarksRepository.editBookmark(xSession, serverUrl, bookmark, removedTagNames, editedFields)
    }

    private suspend fun syncDeleteBookmark(xSession: String, serverUrl: String, bookmarkId: Int) {
        bookmarksRepository.deleteBookmark(xSession, serverUrl, bookmarkId)
    }
    private suspend fun syncCacheBookmark(token: String, serverUrl: String, bookmarkId: Int, updateCachePayload: UpdateCachePayload?) {
        if (updateCachePayload == null) {
            Log.e("SyncWorker", "UpdateCachePayload is null for CACHE operation")
            throw IllegalStateException("UpdateCachePayload is required for CACHE operation")
        }
        val bookmark = bookmarksDao.getBookmarkById(bookmarkId)?.toDomainModel()
        bookmarksRepository.updateBookmarkCacheV1(token, serverUrl, updateCachePayload, bookmark)
    }

    class Factory : WorkerFactory(), KoinComponent {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters
        ): ListenableWorker? {
            return when (workerClassName) {
                SyncWorker::class.java.name -> SyncWorker(appContext, workerParameters)
                else -> null
            }
        }
    }
}

/**
 * Whether a worker has used up its retries. `runAttemptCount` is 0 on the first run.
 *
 * Pulled out of the worker so the boundary can be tested without WorkManager.
 */
fun hasRunOutOfAttempts(runAttemptCount: Int, maxAttempts: Int = MAX_SYNC_ATTEMPTS): Boolean =
    runAttemptCount + 1 >= maxAttempts

/** Roughly ten minutes of exponential backoff before a failing operation is dropped. */
const val MAX_SYNC_ATTEMPTS = 5
