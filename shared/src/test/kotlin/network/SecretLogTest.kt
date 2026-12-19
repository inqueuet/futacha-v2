package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.persistentLogText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A damaged cookie file logs which operation failed and the kind of failure, and none of its content: kotlinx.serialization
 * quotes what it read after "JSON input:", the values before the quote can be on other lines, and a cause may carry them
 * alone. Checked in what logcat gets and in what the persistent log (error_log.txt) would append.
 */
@RunWith(RobolectricTestRunner::class)
class SecretLogTest {
    private val secret = "c00kieSECRET"
    private val json = Json { ignoreUnknownKeys = true }

    /** Damaged cookie files: quoted after the marker, no marker at all (cut short), the value on a line before. */
    private val damaged = listOf(
        """{"version":1,"cookies":[{"name":"posttime","value":"$secret","domain":"may.2chan.net","path":"/","expiresAtMillis":"x"}]}""",
        """{"version":1,"cookies":[{"name":"pwd","value":"$secret""",
        "{\"version\":1,\n\"cookies\":[{\"name\":\"pwd\",\n\"value\":\"$secret\",\n\"domain\":1}]}",
        """{"cookies": "$secret"}""",
    )

    private fun logged(): String = ShadowLog.getLogs().joinToString("\n") { it.msg.orEmpty() + (it.throwable?.stackTraceToString() ?: "") }

    @Test fun aDamagedCookieFileLogsTheFailureAndNoneOfItsContent() = runBlocking {
        damaged.forEach { content ->
            ShadowLog.clear()
            val read = decodePersistentCookieSnapshotOrNull(json, content, "cookies.json", isBackup = false, logTag = "CookieTest")
            assertTrue(read == null, content)
            val text = logged()
            assertTrue("Parsing the cookie file" in text, text)
            assertFalse(secret in text, "$content\n$text")
            // The first line of defence on its own: the record is only the operation and the failure's kind. Without
            // this, the Logger's own cut (the second line) hides a path that logs the parser's message.
            val record = ShadowLog.getLogs().single { "Parsing the cookie file" in it.msg.orEmpty() }
            assertTrue(Regex("""Parsing the cookie file at '[^']*' failed \(\w+\)""").matches(record.msg.orEmpty()), record.msg)
            assertTrue(record.throwable == null, record.msg)
        }
    }

    /** The second line of defence, in Logger itself: a quote after the marker is cut in messages and stacks alike. */
    @Test fun theLoggerCutsWhatAParserQuotesInMessagesAndStacks() {
        val quoted = "Unexpected JSON token at offset 9: x at path: \$\nJSON input: {\"value\":\"$secret\"}"
        val failure = IllegalStateException("outer", IllegalArgumentException(quoted))
        ShadowLog.clear()
        Logger.e("CookieTest", quoted, failure)
        Logger.w("CookieTest", quoted)
        val text = logged()
        assertTrue("JSON input: (not logged)" in text, text)
        assertFalse(secret in text, text)
        val record = persistentLogText("ERROR", "CookieTest", quoted, failure)
        assertTrue("Caused by:" in record, record)
        assertFalse(secret in record, record)
    }

    /** The real error_log.txt, in a release build (no-backup files) and a debuggable one (external files). */
    @Test fun theErrorLogFileGetsTheFailureAndNoneOfTheContent() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        // The persistent log installs a crash recorder that ends the process: taken off again after, or a later
        // uncaught error on any thread of this test JVM ended it (exit value 10).
        val handlerBefore = Thread.getDefaultUncaughtExceptionHandler()
        try {
            writeTheErrorLogBothWays(app)
        } finally {
            com.valoser.futacha.shared.util.stopPersistentLoggingForTest(handlerBefore)
        }
    }

    private fun writeTheErrorLogBothWays(app: android.app.Application) {
        listOf(false, true).forEach { debuggable ->
            val flags = app.applicationInfo.flags
            app.applicationInfo.flags = if (debuggable) flags or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
            else flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE.inv()
            val file = java.io.File(
                if (debuggable) app.getExternalFilesDir(null) ?: app.filesDir else app.noBackupFilesDir,
                com.valoser.futacha.shared.util.PERSISTENT_ERROR_LOG_FILE_NAME
            )
            file.delete()
            com.valoser.futacha.shared.util.initializeAndroidPersistentLogging(app)
            runBlocking {
                damaged.forEach { decodePersistentCookieSnapshotOrNull(json, it, "cookies.json", isBackup = false, logTag = "CookieTest") }
            }
            val quoted = "JSON input: {\"value\":\"$secret\"}"
            Logger.e("CookieTest", "outer $quoted", IllegalStateException(quoted))
            Logger.secretFailure("CookieTest", "Writing the cookie file", IllegalStateException(secret, RuntimeException(secret)))
            val deadline = System.nanoTime() + 10_000_000_000L
            while ("Writing the cookie file" !in file.takeIf { it.exists() }?.readText().orEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            val text = file.readText()
            assertTrue("Parsing the cookie file" in text && "Writing the cookie file failed" in text, "debuggable=$debuggable\n$text")
            assertFalse(secret in text, "debuggable=$debuggable\n$text")
            app.applicationInfo.flags = flags
        }
    }

    @Test fun aSecretFailureLogsTheOperationAndTheKindOnly() {
        ShadowLog.clear()
        Logger.secretFailure("CookieTest", "Writing the cookie file", IllegalStateException("value=$secret", RuntimeException(secret)))
        val text = logged()
        assertTrue("Writing the cookie file failed (IllegalStateException)" in text, text)
        assertFalse(secret in text, text)
    }
}
