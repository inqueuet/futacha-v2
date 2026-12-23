package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.nav.findThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * The phone names one thread by its board's address or by the row's own, as the board is in its list or not. Whatever
 * form comes next, the replies unread on the watch stay unread, and the thread open on the watch is found.
 */
class WatchCountAddressFormsTest {
    private val forms = listOf(
        "https://may.2chan.net/b/", "https://may.2chan.net/b", "http://may.2chan.net/b/futaba.php",
        "https://MAY.2chan.net/b/futaba.htm?mode=cat", "https://may.2chan.net/b/res/123.htm",
    )

    private fun snapshot(url: String, replies: Int, new: Int, id: String = "123") = WatchSnapshot(
        generatedAtMillis = 1L,
        boards = emptyList(),
        threads = listOf(
            WatchThreadSummary(
                threadId = id, boardId = "b", boardName = "may", boardUrl = url, title = "t", thumbnailUrl = null, replyCount = replies,
                previousReplyCount = null, newReplyCount = new, lastVisitedEpochMillis = 0L, isWatchWordMatch = false, previewPosts = emptyList(),
            )
        ),
        watchWords = emptyList(),
        unreadTotal = new,
        watchMatchTotal = 0,
    )

    @Test fun unreadRepliesStayUnreadWhateverFormTheAddressTakes() {
        for (before in forms) for (after in forms) {
            val seen = applyWatchNewReplyBaselines(snapshot(before, replies = 15, new = 5), emptyMap())
            // The phone counts from what the watch acknowledged: none are new to it.
            val next = applyWatchNewReplyBaselines(snapshot(after, replies = 15, new = 0), seen.baselines)
            assertEquals("$before -> $after", 5, next.snapshot.threads.single().newReplyCount)
            assertNotNull("$before -> $after", next.snapshot.findThread(before, "123"))
            // Counts an earlier version kept under the raw address.
            val old = mapOf("$before\n123" to WatchNewReplyBaseline(10, 0L))
            assertEquals("$before -> $after, kept by an earlier version", 5,
                applyWatchNewReplyBaselines(snapshot(after, replies = 15, new = 0), withWatchNewReplyKeys(old)).snapshot.threads.single().newReplyCount)
        }
    }

    @Test fun anotherBoardsThreadOfTheSameNumberIsAnother() {
        val seen = applyWatchNewReplyBaselines(snapshot("https://may.2chan.net/b/", replies = 15, new = 5), emptyMap())
        val other = applyWatchNewReplyBaselines(snapshot("https://img.2chan.net/b/", replies = 15, new = 0), seen.baselines)
        assertEquals(0, other.snapshot.threads.single().newReplyCount)
        assertEquals(null, other.snapshot.findThread("https://may.2chan.net/b/", "123"))
    }

    @Test fun theKeysOfThisVersionAreKeptAsTheyAre() {
        val kept = mapOf(watchNewReplyKey("https://may.2chan.net/b/", "123") to WatchNewReplyBaseline(10, 7L))
        assertEquals(kept, withWatchNewReplyKeys(kept))
        val two = mapOf("https://may.2chan.net/b/\n1" to WatchNewReplyBaseline(3, 9L), "https://may.2chan.net/b/res/1.htm\n1" to WatchNewReplyBaseline(8, 2L))
        assertEquals(listOf(WatchNewReplyBaseline(8, 9L)), withWatchNewReplyKeys(two).values.toList())
    }
}
