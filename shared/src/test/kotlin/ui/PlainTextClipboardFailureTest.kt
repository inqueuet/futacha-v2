package com.valoser.futacha.shared.ui

import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * NAV-10: the system can refuse a copy (TransactionTooLargeException for very long text, a SecurityException in a
 * managed profile). The refusal is not an uncaught exception that ends the app, and nothing says it was copied.
 */
@RunWith(RobolectricTestRunner::class)
class PlainTextClipboardFailureTest {
    private class RefusingClipboard(private val failure: Exception) : Clipboard {
        var attempts = 0
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) { attempts += 1; throw failure }
        override val nativeClipboard: NativeClipboard get() = error("unused")
    }

    @Test fun aRefusedCopyNeitherCrashesNorReportsACopy() = runBlocking {
        listOf(SecurityException("managed profile"), RuntimeException(android.os.TransactionTooLargeException("too large")))
            .forEach { failure ->
                val uncaught = mutableListOf<Throwable>()
                val scope = CoroutineScope(SupervisorJob() + CoroutineExceptionHandler { _, thrown -> uncaught += thrown })
                val clipboard = RefusingClipboard(failure)
                var copied = false
                PlainTextClipboard(clipboard, scope).setText("x".repeat(16)) { copied = true }
                withTimeout(1_000) { while (clipboard.attempts == 0) yield() }
                yield()
                assertEquals(1, clipboard.attempts)
                assertTrue(uncaught.isEmpty(), "uncaught: $uncaught")
                assertFalse(copied, "a refused copy must not say it was copied")
            }
    }
}
