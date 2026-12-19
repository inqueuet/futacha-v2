package com.valoser.futacha

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The watch's own alert carries boards and titles: the app lock is read again right before the send to each watch. Set
 * while the watches are looked up or while one is sent to, it stops the rest, and the alert counts as not sent (the
 * phone's own, count-only, is bridged instead). Before, the lock was read once before the send began, and a lock set
 * meanwhile still sent the titles to every watch.
 */
class WatchAlertSendLockTest {
    @Test fun theLockSetAtAnyPointStopsEverySendAfterIt() = runBlocking {
        val watches = listOf("a", "b", "c")
        // The lock set before the look at watch [at] (watches.size: never); each send answers [delivered].
        for (at in 0..watches.size) for (delivered in listOf(true, false, null)) {
            var checks = 0
            val sent = mutableListOf<String>()
            // null: only the second watch fails (one watch reached does not count for all).
            val all = sendTitledToEach(watches, titlesAllowed = { checks++ < at }) { watch ->
                sent += watch
                delivered ?: (watch != "b")
            }
            val label = "lock before watch $at, delivered=$delivered"
            assertEquals(label, watches.take(at), sent)
            assertEquals(label, at == watches.size && delivered == true, all)
        }
    }

    /** The alert's path is sent to only through [sendTitledToEach], with the lock read in the same call. */
    @Test fun theAlertIsSentOnlyThroughTheCheckedSend() {
        val manager = java.io.File("src/main/java/com/valoser/futacha/WatchSyncManager.kt").readLines()
            .filterNot { it.startsWith("import ") }.joinToString("\n")
        val uses = Regex("""\bWATCH_ALERT_PATH\b""").findAll(manager).map { it.range.first }.toList()
        assertEquals(1, uses.size)
        val call = manager.lastIndexOf("sendTitledToEach(nodes, titlesAllowed) { node ->", uses.single())
        assertEquals("the path is sent inside the checked send", true, call > 0 && !manager.substring(call, uses.single()).contains("\n            }"))
        val opening = "watchAlertShownReplies.allShown(alertId, nodes.map { it.id }, WATCH_ALERT_SHOWN_WAIT_MILLIS) {"
        val waits = manager.lastIndexOf(opening, call)
        assertEquals("the send is inside the wait for the watches' replies", true, waits > 0 && !manager.substring(waits + opening.length, call).contains("}"))
    }
}
