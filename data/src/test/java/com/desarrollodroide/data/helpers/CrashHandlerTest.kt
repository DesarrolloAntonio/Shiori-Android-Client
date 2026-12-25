package com.desarrollodroide.data.helpers

import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import java.time.Duration

/**
 * The system's handler, which runs after the app's, ends the process as soon as it is called. The
 * log was still being written then: on an emulator, 4 crashes out of 5 were not there afterwards.
 */
class CrashHandlerTest {

    private val original = Thread.getDefaultUncaughtExceptionHandler()
    private val events = mutableListOf<String>()

    @AfterEach
    fun tearDown() = Thread.setDefaultUncaughtExceptionHandler(original)

    private fun crash(save: suspend (String) -> Unit) {
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> synchronized(events) { events += "process ends" } }
        val preferences = mock<SettingsPreferenceDataSource>().stub {
            onBlocking { setLastCrashLog(any()) } doSuspendableAnswer { save(it.getArgument(0)) }
        }
        CrashHandlerImpl(preferences).uncaughtException(Thread.currentThread(), IllegalStateException("boom"))
    }

    @Test
    fun `the crash is stored before the process ends`() {
        crash { log ->
            delay(200)
            synchronized(events) { events += if ("boom" in log) "stored" else "stored without its message" }
        }

        assertEquals(listOf("stored", "process ends"), events)
    }

    /** The pair: what could not be stored must not hide the crash, nor leave the app frozen. */
    @Test
    fun `a log that cannot be stored does not stop the crash`() {
        crash { error("no space left") }
        assertTimeoutPreemptively(Duration.ofSeconds(10)) { crash { awaitCancellation() } }

        assertEquals(listOf("process ends", "process ends"), events)
    }
}
