package com.desarrollodroide.data.repository.workers

import androidx.work.OneTimeWorkRequest
import androidx.work.WorkContinuation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.repository.SyncWorksImpl
import com.desarrollodroide.data.repository.isShownAsPending
import com.desarrollodroide.data.repository.shouldRequeue
import com.desarrollodroide.model.SyncOperationType
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.util.UUID

/**
 * The sync sheet and its "Retry all".
 *
 * Seen on a device, offline: "Update cache" queued a CACHE job, "Retry all" re-created it without
 * its payload (which only the original request carries), it failed five times on reconnect, ended
 * FAILED and vanished from the sheet and the badge. The update never happened and nothing said so.
 */
class RetryAllTest {

    @Test
    fun `retry all never re-creates a cache job, whose payload it cannot carry`() {
        assertFalse(shouldRequeue(SyncOperationType.CACHE, WorkInfo.State.ENQUEUED, rowExists = true))
    }

    @Test
    fun `retry all never replaces a job that is running`() {
        assertFalse(shouldRequeue(SyncOperationType.CREATE, WorkInfo.State.RUNNING, rowExists = true))
    }

    @Test
    fun `a job that failed for good stays in the sheet`() {
        assertTrue(WorkInfo.State.FAILED.isShownAsPending())
    }

    @Test
    fun `retry all gives a failed create another go`() {
        assertTrue(shouldRequeue(SyncOperationType.CREATE, WorkInfo.State.FAILED, rowExists = true))
    }

    /** The pairs (R7): a waiting edit is still retried; a finished success is not listed. */
    @Test
    fun `a waiting update is still retried and a success is not listed`() {
        assertTrue(shouldRequeue(SyncOperationType.UPDATE, WorkInfo.State.ENQUEUED, rowExists = true))
        assertFalse(WorkInfo.State.SUCCEEDED.isShownAsPending())
    }

    /**
     * A delete removes its row before it is queued, so asking for the row meant a delete that had
     * given up could never be sent again: "Retry all" did nothing and "1 failed" stayed for good.
     */
    @Test
    fun `retry all sends a failed delete again, although its row is gone`() = runTest {
        val queued = retryAllOver(job(WorkInfo.State.FAILED, SyncOperationType.DELETE, bookmarkId = 42, title = "Kotlin%20docs"))

        val request = queued.single()
        assertEquals("DELETE", request.workSpec.input.getString("operationType"))
        assertEquals(42, request.workSpec.input.getInt("bookmarkId", -1))
        // What the sheet calls it.
        assertTrue("bookmarkTitle_Kotlin+docs" in request.tags, "tags: ${request.tags}")
    }

    /** The pair: an edit uploads the row as stored, so without one there is nothing to send. */
    @Test
    fun `retry all leaves an edit whose row is gone`() = runTest {
        val queued = retryAllOver(job(WorkInfo.State.FAILED, SyncOperationType.UPDATE, bookmarkId = 42, title = "Gone"))

        assertTrue(queued.isEmpty())
    }

    /** Runs "Retry all" over [job], with no bookmark stored, and returns what it queued. */
    private suspend fun retryAllOver(job: WorkInfo): List<OneTimeWorkRequest> {
        val queued = mutableListOf<OneTimeWorkRequest>()
        val found = mock<ListenableFuture<List<WorkInfo>>> { on { get() } doReturn listOf(job) }
        val workManager = mock<WorkManager> {
            on { getWorkInfosByTag(any()) } doReturn found
            on { beginUniqueWork(any(), any(), any<List<OneTimeWorkRequest>>()) } doAnswer {
                queued += it.getArgument<List<OneTimeWorkRequest>>(2)
                mock<WorkContinuation>()
            }
        }
        SyncWorksImpl(workManager, mock<BookmarksDao>()).retryAllPendingJobs()
        return queued
    }

    private fun job(state: WorkInfo.State, type: SyncOperationType, bookmarkId: Int, title: String) = WorkInfo(
        id = UUID.randomUUID(),
        state = state,
        tags = setOf("operationType_${type.name}", "bookmarkId_$bookmarkId", "bookmarkTitle_$title"),
    )
}
