package com.desarrollodroide.data.helpers

import android.util.Log
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CrashHandlerImpl(
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource,
) : Thread.UncaughtExceptionHandler, CrashHandler {

    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    override fun initialize() {
        Thread.setDefaultUncaughtExceptionHandler(this)
        Log.d("CrashHandler", "Initialized")
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val stackTrace = throwable.stackTraceToString()

            val crashLog = buildString {
                appendLine("Timestamp: $timestamp")
                appendLine("Thread: ${thread.name}")
                appendLine("Exception: ${throwable.javaClass.name}")
                appendLine("Message: ${throwable.message}")
                appendLine("\nStack trace:")
                appendLine(stackTrace)
            }

            // Waited for: the previous handler ends the process as soon as it is called, and a write
            // left to another thread was usually lost. Not for ever, or a stuck disk would freeze the
            // app instead of closing it.
            runBlocking(Dispatchers.IO) {
                withTimeout(SAVE_TIMEOUT_MS) { settingsPreferenceDataSource.setLastCrashLog(crashLog) }
            }
        } catch (e: Throwable) {
            // Whatever happens here, the crash itself has to go on to the previous handler.
            Log.e("CrashHandler", "Error saving crash", e)
        }

        previousHandler?.uncaughtException(thread, throwable)
    }

    private companion object {
        const val SAVE_TIMEOUT_MS = 2_000L
    }
}
