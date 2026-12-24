package com.desarrollodroide.data.repository

import android.util.Log
import androidx.lifecycle.asFlow
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.workDataOf
import com.desarrollodroide.data.extensions.toJson
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.mapper.toDomainModel
import com.desarrollodroide.data.repository.workers.SyncWorker
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.EditedField
import com.desarrollodroide.model.PendingJob
import com.desarrollodroide.model.SyncOperationType
import com.desarrollodroide.model.UpdateCachePayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class SyncWorksImpl(
    private val workManager: WorkManager,
    private val bookmarksDao: BookmarksDao,
) : SyncWorks {
    override fun scheduleSyncWork(
        operationType: SyncOperationType,
        bookmark: Bookmark,
        updateCachePayload: UpdateCachePayload?,
        removedTagNames: Set<String>,
        editedFields: Set<EditedField>,
    ) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val encodedTitle = URLEncoder.encode(syncJobLabel(bookmark), "UTF-8")
        val syncWorkRequest = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(
                "operationType" to operationType.name,
                "bookmarkId" to bookmark.id,
                "updateCachePayload" to updateCachePayload?.toJson(),
                "removedTags" to removedTagNames.toList().toJson(),
                "editedFields" to editedFieldsToString(editedFields),
            ))
            .addTag("worker_${SyncWorker::class.java.name}")
            .addTag("operationType_${operationType.name}")
            .addTag("bookmarkId_${bookmark.id}")
            .addTag("bookmarkTitle_$encodedTitle")
            // Kept as a tag too, because WorkInfo doesn't expose input data: it is how the next
            // edit and "Retry all" find out what this job was still going to remove.
            .addTag("$REMOVED_TAGS_PREFIX${URLEncoder.encode(removedTagNames.toList().toJson(), "UTF-8")}")
            // Same reason: the next edit and "Retry all" must keep the user's title and excerpt.
            .addTag("$EDITED_FIELDS_PREFIX${editedFieldsToString(editedFields)}")
            .setBackoffCriteria(
                BackoffPolicy.LINEAR,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .setConstraints(constraints)
            .build()

        workManager.beginUniqueWork(
            "sync_bookmark_${operationType.name}_${bookmark.id}",
            ExistingWorkPolicy.REPLACE,
            listOf(syncWorkRequest)
        ).enqueue()
    }

    override fun getPendingJobs(): Flow<List<PendingJob>> =
        workManager.getWorkInfosByTagLiveData("worker_${SyncWorker::class.java.name}")
            .asFlow()
            .map { workInfos ->
                workInfos
                    .filter { it.state.isShownAsPending() }
                    .mapNotNull { workInfo ->
                        Log.d("SyncManager", "WorkInfo: id=${workInfo.id}, state=${workInfo.state}, tags=${workInfo.tags}")

                        val operationType = workInfo.getSyncOperationType()
                        Log.d("SyncManager", "OperationType: $operationType")

                        operationType?.let {
                            PendingJob(
                                operationType = it,
                                state = workInfo.state.name,
                                bookmarkId = workInfo.getBookmarkId() ?: -1,
                                bookmarkTitle = workInfo.getBookmarkTitle() ?: "Unknown",
                            )
                        }
                    }
                    .also { jobs ->
                        Log.d("SyncManager", "Pending Jobs: ${jobs.size}")
                    }
            }
            .flowOn(Dispatchers.IO)


    override fun cancelAllSyncWorkers() {
        workManager.cancelAllWorkByTag(SyncWorker::class.java.name)
        // Cancelling only stops what has not finished. A job that already gave up stayed in the
        // database, so the next account's sync sheet listed it, and since a failed edit keeps a
        // refresh from writing its bookmark, that bookmark never appeared for the next account.
        // Logout says pending changes are lost; pruning makes it so. SyncWorker is the app's only
        // worker, so nothing else is removed.
        workManager.pruneWork()
    }

    override suspend fun retryAllPendingJobs() {
        val allWorkInfos = withContext(Dispatchers.IO) {
            workManager.getWorkInfosByTag("worker_${SyncWorker::class.java.name}").get()
        }

        allWorkInfos.forEach { workInfo ->
            val operationType = workInfo.getSyncOperationType()
            val bookmarkId = workInfo.getBookmarkId()

            if (operationType != null && bookmarkId != null) {
                val bookmark = bookmarksDao.getBookmarkById(bookmarkId)?.toDomainModel()

                if (shouldRequeue(operationType, workInfo.state, rowExists = bookmark != null)) {
                    scheduleSyncWork(
                        operationType,
                        // A delete has no row left, and needs none: it sends the id, and the title
                        // is only what the sheet calls it.
                        bookmark ?: deletedBookmark(bookmarkId, title = workInfo.getBookmarkTitle().orEmpty()),
                        removedTagNames = workInfo.getRemovedTagNames(),
                        editedFields = workInfo.getEditedFields(),
                    )
                }
            }
        }
    }

    override suspend fun pendingTagRemovals(bookmarkId: Int): Set<String> = withContext(Dispatchers.IO) {
        workManager.getWorkInfosForUniqueWork("sync_bookmark_${SyncOperationType.UPDATE.name}_$bookmarkId").get()
            .filter { it.state.isShownAsPending() }
            .flatMap { it.getRemovedTagNames() }
            .toSet()
    }

    override suspend fun pendingEditedFields(bookmarkId: Int): Set<EditedField> = withContext(Dispatchers.IO) {
        workManager.getWorkInfosForUniqueWork("sync_bookmark_${SyncOperationType.UPDATE.name}_$bookmarkId").get()
            .filter { it.state.isShownAsPending() }
            .flatMap { it.getEditedFields() }
            .toSet()
    }

    // Finished ones count too: WorkManager keeps them for a day, and the delete of a temporary id
    // succeeds at once, because the server has nothing under it.
    override suspend fun hasDeleteFor(bookmarkId: Int): Boolean = withContext(Dispatchers.IO) {
        workManager.getWorkInfosForUniqueWork("sync_bookmark_${SyncOperationType.DELETE.name}_$bookmarkId").get()
            .any { it.state != WorkInfo.State.CANCELLED }
    }

    override suspend fun bookmarkIdsWithPendingChanges(): Set<Int> = withContext(Dispatchers.IO) {
        workManager.getWorkInfosByTag("worker_${SyncWorker::class.java.name}").get()
            .filter { holdsLocalChange(it.getSyncOperationType(), it.state) }
            .mapNotNull { it.getBookmarkId() }
            .toSet()
    }

    fun WorkInfo.getSyncOperationType(): SyncOperationType? {
        return tags
            .firstOrNull { it.startsWith("operationType_") }
            ?.substringAfter("operationType_")
            ?.let { SyncOperationType.fromString(it) }
            .also { Log.d("SyncManager", "Parsed SyncOperationType: $it") }
    }

    fun WorkInfo.getBookmarkId(): Int? {
        return tags
            .firstOrNull { it.startsWith("bookmarkId_") }
            ?.substringAfter("bookmarkId_")
            ?.toIntOrNull()
            .also { Log.d("SyncManager", "BookmarkId: $it") }
    }

    fun WorkInfo.getRemovedTagNames(): Set<String> =
        tags.firstOrNull { it.startsWith(REMOVED_TAGS_PREFIX) }
            ?.substringAfter(REMOVED_TAGS_PREFIX)
            ?.let { URLDecoder.decode(it, "UTF-8") }
            ?.let { removedTagNamesFromJson(it) }
            .orEmpty()

    fun WorkInfo.getEditedFields(): Set<EditedField> =
        editedFieldsFromString(tags.firstOrNull { it.startsWith(EDITED_FIELDS_PREFIX) }?.substringAfter(EDITED_FIELDS_PREFIX))

    fun WorkInfo.getBookmarkTitle(): String? {
        return tags
            .firstOrNull { it.startsWith("bookmarkTitle_") }
            ?.substringAfter("bookmarkTitle_")
            ?.let { URLDecoder.decode(it, "UTF-8") }
            .also { Log.d("SyncManager", "BookmarkTitle: $it") }
    }
}

/**
 * What the sync sheet calls a job: the bookmark's title, or its url while it has none. A link added
 * by hand has no title until the server reads the page, so its job used to be a blank row in the
 * sheet and a "?" in the banner, with nothing to tell one queued link from another.
 */
internal fun syncJobLabel(bookmark: Bookmark): String = bookmark.title.ifBlank { bookmark.url }

/**
 * Whether the sync sheet (and its badge) lists a job: everything not done yet, and a job that gave
 * up. A failed job used to drop out of the list the moment it failed, so a change that never
 * reached the server left no trace anywhere.
 */
internal fun WorkInfo.State.isShownAsPending(): Boolean = !isFinished || this == WorkInfo.State.FAILED

/**
 * Whether a job holds a change that exists only on this device, so a sync must not write the
 * server's copy over its bookmark.
 *
 * An UPDATE uploads the row as it is stored when it runs. A refresh while the upload waited for a
 * retry wrote the server's copy over the row, and the retry then uploaded that copy: the edit was
 * gone and the job reported success. A DELETE has already removed the row, and a refresh put the
 * card back. A failed job counts too, for as long as the sheet lists it: "Retry all" uploads the
 * row as stored.
 */
internal fun holdsLocalChange(operationType: SyncOperationType?, state: WorkInfo.State): Boolean =
    (operationType == SyncOperationType.UPDATE || operationType == SyncOperationType.DELETE) &&
        state.isShownAsPending()

/**
 * Whether "Retry all" re-creates a job.
 *
 * Never a CACHE job: its options travel only in the original request, and the copy made here had
 * none, so it failed on every attempt. Never a running job, which REPLACE would cancel mid-request.
 *
 * Only a delete goes without its row, which it removes before it is queued. Asking for it meant a
 * delete that had given up could never be sent again.
 */
internal fun shouldRequeue(operationType: SyncOperationType, state: WorkInfo.State, rowExists: Boolean): Boolean =
    operationType != SyncOperationType.CACHE &&
        (rowExists || operationType == SyncOperationType.DELETE) &&
        state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED, WorkInfo.State.FAILED)

/** What is left of a bookmark whose delete is still to be sent. */
private fun deletedBookmark(id: Int, title: String) = Bookmark(
    url = "", title = title, tags = emptyList(), public = 0, createArchive = false, createEbook = false,
).copy(id = id)

private const val REMOVED_TAGS_PREFIX = "removedTags_"

/** The worker's input and the job's tag carry the removed tag names as a JSON array. */
internal fun removedTagNamesFromJson(json: String?): Set<String> =
    runCatching { com.google.gson.Gson().fromJson(json, Array<String>::class.java)?.toSet() }
        .getOrNull()
        .orEmpty()

private const val EDITED_FIELDS_PREFIX = "editedFields_"

/** How a job's input and tag carry [EditedField]s: their names, comma separated. */
internal fun editedFieldsToString(fields: Set<EditedField>): String = fields.joinToString(",") { it.name }

/** Unknown names are dropped, and a job made before edited fields existed edited none. */
internal fun editedFieldsFromString(value: String?): Set<EditedField> =
    value.orEmpty().split(',')
        .mapNotNull { name -> EditedField.entries.firstOrNull { it.name == name } }
        .toSet()
