package com.valoser.futacha.shared.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.PrintStream
import java.io.PrintWriter
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A log line that cannot be made or written loses itself and nothing else. On Android 8 and 9 a pattern of the log's own
 * could not be read, the class holding it was missing from then on, and the error came out of the handler that was
 * logging another, harmless failure: the app ended.
 */
@RunWith(RobolectricTestRunner::class)
class LoggingNeverFailsTest {
    /** Fails as that class did, wherever its stack trace is asked for: for logcat and for the kept log. */
    private class Unprintable : IllegalStateException("harmless") {
        override fun printStackTrace(s: PrintWriter): Unit = throw NoClassDefFoundError("m80")
        override fun printStackTrace(s: PrintStream): Unit = throw NoClassDefFoundError("m80")
    }

    /** What reached the process's handler of uncaught errors, on any thread, while [block] ran. */
    private fun uncaughtDuring(block: () -> Unit): List<Throwable> {
        val handlerBefore = Thread.getDefaultUncaughtExceptionHandler()
        val uncaught = CopyOnWriteArrayList<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        try {
            block()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handlerBefore)
        }
        return uncaught
    }

    @Test fun aHandlerThatLogsAFailureDoesNotEndTheAppWhenTheLogFails() {
        val uncaught = uncaughtDuring {
            val handler = CoroutineExceptionHandler { _, error -> Logger.e("Test", "Application task failed", error) }
            runBlocking { CoroutineScope(SupervisorJob() + Dispatchers.IO + handler).launch { throw Unprintable() }.join() }
        }
        assertEquals(emptyList(), uncaught.map { it.toString() })
    }

    /** The log's own thread: the line is lost, no error leaves the thread, and the next line is written. */
    @Test fun theKeptLogLosesOneLineAndGoesOn() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val handlerBefore = Thread.getDefaultUncaughtExceptionHandler()
        try {
            val uncaught = uncaughtDuring {
                initializeAndroidPersistentLogging(app)
                appendForTest(Unprintable())
                appendForTest(null, "the line after")
                val logs = listOfNotNull(app.noBackupFilesDir, app.getExternalFilesDir(null)).map { File(it, PERSISTENT_ERROR_LOG_FILE_NAME) }
                val until = System.nanoTime() + 10_000_000_000L
                while (logs.none { it.isFile && "the line after" in it.readText() } && System.nanoTime() < until) Thread.sleep(20)
                assertTrue(logs.any { it.isFile && "the line after" in it.readText() }, "nothing was written after the lost line")
            }
            assertEquals(emptyList(), uncaught.map { it.toString() })
        } finally {
            stopPersistentLoggingForTest(handlerBefore)
        }
    }

    private fun appendForTest(failure: Throwable?, message: String = "lost") = appendPersistentLog("ERROR", "Test", message, failure)
}
