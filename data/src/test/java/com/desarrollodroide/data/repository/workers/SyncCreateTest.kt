package com.desarrollodroide.data.repository.workers

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.local.room.dao.TagDao
import com.desarrollodroide.data.mapper.toEntityModel
import com.desarrollodroide.data.repository.AuthRepository
import com.desarrollodroide.data.repository.BookmarksRepository
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.model.Bookmark
import com.desarrollodroide.model.SyncOperationType
import com.desarrollodroide.model.Tag
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.check
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify

/**
 * What a create does once the server has answered.
 *
 * The server reads the page before it answers, so the request lasts seconds, and in them the user
 * can delete the card. The answer was stored all the same: the bookmark came back, now with the
 * server's id, and the delete had gone out with the temporary one, which the server does not know.
 */
class SyncCreateTest {

    private var rowExists = true
    private var session = "session"
    private var deleteQueued = false

    private val pending = Bookmark(
        url = "https://example.com", title = "Example", tags = emptyList(), public = 0,
        createArchive = false, createEbook = false,
    ).copy(id = TEMPORARY_ID)
    private val created = pending.copy(id = 88, tags = listOf(Tag(id = 31, name = "typed")))

    private val bookmarksDao = mock<BookmarksDao>().stub {
        onBlocking { getBookmarkById(TEMPORARY_ID) } doAnswer { if (rowExists) pending.toEntityModel() else null }
        onBlocking { deleteBookmarkById(TEMPORARY_ID) } doAnswer { (if (rowExists) 1 else 0).also { rowExists = false } }
    }
    private val preferences = mock<SettingsPreferenceDataSource>().stub {
        onBlocking { getSession() } doAnswer { session }
        onBlocking { getUrl() } doReturn "http://test.com"
        onBlocking { getToken() } doReturn "token"
    }
    private val bookmarksRepository = mock<BookmarksRepository>()
    private val tagDao = mock<TagDao>()
    private val syncWorks = mock<SyncWorks>().stub {
        onBlocking { hasDeleteFor(TEMPORARY_ID) } doAnswer { deleteQueued }
    }

    @BeforeEach
    fun setUp() {
        startKoin {
            modules(module {
                single { bookmarksDao }
                single { tagDao }
                single { preferences }
                single { bookmarksRepository }
                single { syncWorks }
                single { mock<AuthRepository>() }
            })
        }
    }

    @AfterEach
    fun tearDown() = stopKoin()

    @Test
    fun `a bookmark deleted while it uploads does not come back, and is deleted on the server`() = runTest {
        whileUploading { rowExists = false; deleteQueued = true }

        assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

        verify(bookmarksDao, never()).insertPageWithTags(any())
        verify(syncWorks).scheduleSyncWork(
            eq(SyncOperationType.DELETE), check { assertEquals(88, it.id) }, eq(null), any(), any(),
        )
    }

    /**
     * "Check" takes the temporary row away as well: once the server lists the bookmark, it stores
     * that copy under its real id. Taken for a delete, this would destroy a bookmark on the server
     * that the user only asked about.
     */
    @Test
    fun `a bookmark checked while it uploads is not deleted on the server`() = runTest {
        whileUploading { rowExists = false }

        createWorker().doWork()

        verify(syncWorks, never()).scheduleSyncWork(any(), any(), anyOrNull(), any(), any())
        verify(bookmarksDao).insertPageWithTags(check { assertEquals(listOf(88), it.map { row -> row.id }) })
    }

    /** Logging out empties the table too, but nobody asked for the bookmark to be deleted. */
    @Test
    fun `a logout while it uploads does not delete the bookmark on the server`() = runTest {
        whileUploading { rowExists = false; session = "" }

        createWorker().doWork()

        verify(bookmarksDao, never()).insertPageWithTags(any())
        verify(syncWorks, never()).scheduleSyncWork(any(), any(), anyOrNull(), any(), any())
    }

    /** The pair: left alone, it takes the server's id. */
    @Test
    fun `a bookmark still there when the upload lands takes the server's id`() = runTest {
        whileUploading { }

        createWorker().doWork()

        verify(bookmarksDao).deleteBookmarkById(TEMPORARY_ID)
        verify(bookmarksDao).insertPageWithTags(check { assertEquals(listOf(88), it.map { row -> row.id }) })
        verify(syncWorks, never()).scheduleSyncWork(any(), any(), anyOrNull(), any(), any())
    }

    /** The filter reads the cross references, and the chips the list of tags: both have to know. */
    @Test
    fun `an uploaded bookmark can be found by its tags`() = runTest {
        whileUploading { }

        createWorker().doWork()

        verify(bookmarksDao).deleteBookmarkTagCrossRefs(TEMPORARY_ID)
        verify(tagDao).addMissingTags(check { assertEquals(listOf(31), it.map { tag -> tag.id }) })
    }

    private fun whileUploading(action: () -> Unit) = bookmarksRepository.stub {
        onBlocking { addBookmark(any(), any(), any()) } doAnswer { action(); created }
    }

    private fun createWorker(): SyncWorker {
        val params = mock<WorkerParameters>(defaultAnswer = RETURNS_DEEP_STUBS).stub {
            on { inputData } doReturn workDataOf("operationType" to "CREATE", "bookmarkId" to TEMPORARY_ID)
        }
        return SyncWorker(mock<Context>(), params)
    }

    private companion object {
        const val TEMPORARY_ID = 1_789_385_079
    }
}
