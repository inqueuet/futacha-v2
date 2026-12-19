package com.valoser.futacha.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The watch asks the notification system (whether notifications are on, a channel's importance) only off the main
 * thread: each question is a call into another process. The screen's tick asked them all on the main thread at its start and on every tick.
 * The notifiers ask from the data layer's listener, which runs on its own thread.
 */
class WatchNotificationQueryOffMainTest {
    private val root = listOf("src/main/java", "app-wear/src/main/java").map(::File).first { it.isDirectory }

    @Test fun theNotificationSystemIsAskedOnlyOffTheMainThread() {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val breaking = files.flatMap { file -> breaches(file.readText()).map { "${file.name}: $it" } }
            .filterNot { it.substringBefore(':') in LISTENER_THREAD_FILES }
        assertEquals("notification questions outside withContext(Dispatchers.IO)", emptyList<String>(), breaking)
        assertTrue(files.any { breaches(it.readText()).isEmpty() && QUERY.containsMatchIn(it.readText()) })
    }

    @Test fun theCheckFindsTheEarlierForm() {
        val earlier = """
            while (true) {
                val notificationManager = NotificationManagerCompat.from(appContext)
                val blocked = !notificationManager.areNotificationsEnabled()
                delay(1000)
            }
        """
        assertEquals(1, breaches(earlier).size)
        val now = """
            private suspend fun state() = withContext(Dispatchers.IO) {
                val blocked = !notificationManager.areNotificationsEnabled()
                notificationManager.getNotificationChannelCompat(id)
            }
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    private fun breaches(code: String): List<String> {
        val offMain = Regex("""withContext\(Dispatchers\.(IO|Default)\)\s*\{""").findAll(code).map { block(code, it.range.last) }.toList()
        return QUERY.findAll(code).filter { query -> offMain.none { query.range.first in it } }.map { it.value }.toList()
    }

    private fun block(code: String, open: Int): IntRange {
        var depth = 0
        for (at in open until code.length) {
            when (code[at]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return open..at } }
        }
        return open until code.length
    }

    private companion object {
        val QUERY = Regex("""\b(areNotificationsEnabled|getNotificationChannelCompat|getNotificationChannel|getActiveNotifications|activeNotifications)\b""")

        /** Asked from the data layer's listener (its own thread), never from a screen. */
        val LISTENER_THREAD_FILES = setOf("WatchAlertNotifier.kt", "ReadAloudLiveUpdateNotifier.kt")
    }
}
