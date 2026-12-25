package com.desarrollodroide.data.local.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import com.desarrollodroide.data.HideTag
import com.desarrollodroide.data.RememberUserPreferences
import com.desarrollodroide.data.UserPreferences
import com.desarrollodroide.data.local.preferences.SettingsPreferencesDataSourceImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import java.io.File
import java.io.IOException

/**
 * A settings file that cannot be read any more, cut short by a bad restore or a failing disk.
 *
 * Reading it threw, in view models that start with the app: it closed before drawing anything, on
 * every start, and the way out was to clear its data, changes waiting to upload included.
 */
class DamagedStoreTest {

    @TempDir
    lateinit var folder: File

    private fun <T> readDamaged(serializer: Serializer<T>): T = runBlocking {
        val file = File(folder, "damaged").apply { writeText("corruptedData") }
        val job = Job()
        try {
            createProtoDataStore(serializer, CoroutineScope(Dispatchers.IO + job)) { file }.data.first()
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `a damaged store starts again from its defaults`() {
        listOf(
            UserPreferencesSerializer,
            RememberUserPreferencesSerializer,
            HideTagSerializer,
            SystemPreferencesSerializer,
        ).forEach { serializer -> assertEquals(serializer.defaultValue, readDamaged(serializer)) }
    }

    /** The pair: a store that can be read keeps what it had. */
    @Test
    fun `a healthy store keeps its data`() = runBlocking {
        val hidden = HideTag.newBuilder().setId(7).setName("kotlin").build()
        val file = File(folder, "healthy").apply { outputStream().use { HideTagSerializer.writeTo(hidden, it) } }
        val job = Job()

        val read = createProtoDataStore(HideTagSerializer, CoroutineScope(Dispatchers.IO + job)) { file }.data.first()

        job.cancelAndJoin()
        assertEquals(hidden, read)
    }

    /** A disk that fails is not a damaged file, and nothing is replaced. The app opens signed out. */
    @Test
    fun `a store that cannot be read is read as empty`() = runBlocking {
        val failing = mock<DataStore<UserPreferences>>().stub { on { data } doReturn flow { throw IOException("EIO") } }
        val failingRemembered =
            mock<DataStore<RememberUserPreferences>>().stub { on { data } doReturn flow { throw IOException("EIO") } }
        val settings = SettingsPreferencesDataSourceImpl(
            dataStore = mock(),
            protoDataStore = failing,
            rememberUserProtoDataStore = failingRemembered,
            systemPreferences = mock(),
            hideTagDataStore = mock(),
        )

        assertEquals("", settings.getUrl())
        assertEquals("", settings.getSession())
        assertEquals("", settings.getToken())
        assertEquals("", settings.getRememberUser().first().userName)
    }
}
