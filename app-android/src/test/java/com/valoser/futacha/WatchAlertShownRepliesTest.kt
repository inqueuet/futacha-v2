package com.valoser.futacha

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The phone keeps its alert off the watches only while every watch it sent to says it shows its own. Every combination
 * of 2 watches: each replies (before the send returns, after it, never, with another alert's id), and the send (to all,
 * failed for one); a cancel while waiting. Whatever happens, nothing stays registered.
 */
class WatchAlertShownRepliesTest {
    private enum class Reply { BEFORE_SEND_RETURNS, AFTER, NEVER, OTHER_ALERT }

    @Test fun everyCombinationIsShownOnlyWhenEveryWatchReplied() = runBlocking {
        var cases = 0
        for (a in Reply.entries) for (b in Reply.entries) for (sendFails in listOf(false, true)) {
            val replies = WatchAlertShownReplies()
            val nodes = listOf("a", "b")
            fun reply(node: String, how: Reply) = when (how) {
                Reply.OTHER_ALERT -> replies.received("other", node)
                Reply.NEVER -> Unit
                else -> replies.received("id", node)
            }
            val sent = CompletableDeferred<Unit>()
            val result = async {
                replies.allShown("id", nodes, waitMillis = 200) {
                    if (a == Reply.BEFORE_SEND_RETURNS) reply("a", a)
                    if (b == Reply.BEFORE_SEND_RETURNS) reply("b", b)
                    sent.complete(Unit)
                    !sendFails
                }
            }
            sent.await()
            yield()
            if (a != Reply.BEFORE_SEND_RETURNS) reply("a", a)
            if (b != Reply.BEFORE_SEND_RETURNS) reply("b", b)
            val answered = { it: Reply -> it == Reply.BEFORE_SEND_RETURNS || it == Reply.AFTER }
            val label = "a=$a b=$b send fails=$sendFails"
            assertEquals(label, !sendFails && answered(a) && answered(b), result.await())
            assertEquals(label, 0, replies.waitingCount)
            cases++
        }
        assertEquals(4 * 4 * 2, cases)
    }

    @Test fun aCancelWhileWaitingLeavesNothingRegistered() = runBlocking {
        val replies = WatchAlertShownReplies()
        val sent = CompletableDeferred<Unit>()
        val waiting = async { replies.allShown("id", listOf("a"), waitMillis = 60_000) { sent.complete(Unit); true } }
        sent.await()
        yield() // into the wait for the reply
        assertEquals("waited for", 1, replies.waitingCount)
        waiting.cancel()
        val _ = runCatching { waiting.await() } // cancelled: what is checked is what stays registered
        assertEquals(0, replies.waitingCount)
    }

    /** Past the cap nothing is waited on: the alert counts as not shown, and the phone's own is bridged. */
    @Test fun pastTheCapTheAlertIsNotShownAndNothingIsSent() = runBlocking {
        val replies = WatchAlertShownReplies(cap = 2)
        var sends = 0
        assertEquals(false, replies.allShown("id", listOf("a", "b", "c"), waitMillis = 10) { sends++; true })
        assertEquals(0, sends)
        assertEquals(0, replies.waitingCount)
    }
}
