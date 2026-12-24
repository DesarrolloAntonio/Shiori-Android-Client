package com.desarrollodroide.data.repository.workers

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.extensions.toJson
import com.desarrollodroide.data.helpers.SESSION_HAS_BEEN_EXPIRED
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.local.room.dao.BookmarksDao
import com.desarrollodroide.data.local.room.dao.TagDao
import com.desarrollodroide.data.repository.AuthRepository
import com.desarrollodroide.data.repository.BookmarksRepository
import com.desarrollodroide.data.repository.SyncWorks
import com.desarrollodroide.model.Account
import com.desarrollodroide.model.UpdateCachePayload
import com.desarrollodroide.model.User
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub

/** "Update" on a bookmark, when the session it starts with has expired. */
class SyncCacheTest {

    private var token = "expired"
    private val tokensSent = mutableListOf<String>()

    private val user = User(
        session = "s", token = "t",
        account = Account(userName = "qa", password = "stored", owner = false, serverUrl = "http://test.com"),
    )
    private val preferences = mock<SettingsPreferenceDataSource>().stub {
        onBlocking { getSession() } doAnswer { token }
        onBlocking { getToken() } doAnswer { token }
        onBlocking { getUrl() } doReturn "http://test.com"
        on { getUser() } doReturn flowOf(user)
    }
    private val authRepository = mock<AuthRepository>().stub {
        on { sendLoginV1(any(), any(), any()) } doReturn flow {
            token = "renewed"
            emit(Result.Success(user))
        }
    }
    private val bookmarksRepository = mock<BookmarksRepository>().stub {
        onBlocking { updateBookmarkCacheV1(any(), any(), any(), anyOrNull()) } doAnswer {
            tokensSent += it.getArgument<String>(0)
            if (tokensSent.last() == "expired") error(SESSION_HAS_BEEN_EXPIRED)
            emptyList()
        }
    }

    @BeforeEach
    fun setUp() {
        startKoin {
            modules(module {
                single { mock<BookmarksDao>() }
                single { mock<TagDao>() }
                single { preferences }
                single { bookmarksRepository }
                single { mock<SyncWorks>() }
                single { authRepository }
            })
        }
    }

    @AfterEach
    fun tearDown() = stopKoin()

    /** It signed in again and then asked with the old token, so the job failed until its next turn. */
    @Test
    fun `after signing in again the update is sent with the new token`() = runTest {
        val payload = UpdateCachePayload(
            createArchive = true, createEbook = false, ids = listOf(5), keepMetadata = true, skipExist = false,
        )
        val params = mock<WorkerParameters>(defaultAnswer = RETURNS_DEEP_STUBS).stub {
            on { inputData } doReturn workDataOf(
                "operationType" to "CACHE", "bookmarkId" to 5, "updateCachePayload" to payload.toJson(),
            )
        }

        val result = SyncWorker(mock<Context>(), params).doWork()

        assertEquals(listOf("expired", "renewed"), tokensSent)
        assertEquals(ListenableWorker.Result.success(), result)
    }
}
