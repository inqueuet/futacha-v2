package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the watch counts as read, against every mix of the three counts: what the watch read itself, what the phone read,
 * and what the watch acknowledged receiving (which the phone's previous count mixes in), with the phone's visit time
 * moved on or not, and the thread's replies gone down. Read is the larger of the two read counts, held at the replies
 * there are: a reply only received is never read, a lower read count on one side never makes replies new again, and a
 * phone read counts without its visit time moving on.
 */
class WatchReadBaseSweepTest {
    private val url = "https://example.com/b/"
    private val key = watchNewReplyKey(url, "t1")

    /** The thread as this phone sends it ([com.valoser.futacha.shared.watch.WatchSnapshotBuilder]). */
    private fun sentByThisPhone(replies: Int, acked: Int, readOnPhone: Int, visited: Long): WatchThreadSummary {
        val previous = maxOf(acked, readOnPhone)
        return WatchThreadSummary(
            threadId = "t1", boardId = "b", boardName = "B", boardUrl = url, title = "x", thumbnailUrl = null,
            replyCount = replies, previousReplyCount = previous, newReplyCount = (replies - previous).coerceAtLeast(0),
            lastVisitedEpochMillis = visited, isWatchWordMatch = false, previewPosts = emptyList(),
            phoneReadCount = readOnPhone,
        )
    }

    private fun snap(thread: WatchThreadSummary) =
        WatchSnapshot(1L, emptyList(), listOf(thread), emptyList(), thread.newReplyCount, 0)

    private fun readOnWatchAfter(thread: WatchThreadSummary, readOnWatch: Int): Int {
        val baselines = mapOf(key to WatchNewReplyBaseline(readOnWatch, 100L))
        val result = applyWatchNewReplyBaselines(snap(thread), baselines)
        val counted = result.snapshot.threads.single()
        // What the watch keeps is what it shows: never above the replies there are, or replies that come later would be
        // taken as read.
        assertEquals("kept for $thread", counted.replyCount - counted.newReplyCount, result.baselines.getValue(key).replyCount)
        return counted.replyCount - counted.newReplyCount
    }

    /** Replies removed, then more coming: the ones after the removal are new, not taken by the count read before. */
    @Test fun repliesAfterARemovalAreNew() {
        val shrunk = applyWatchNewReplyBaselines(snap(sentByThisPhone(10, acked = 10, readOnPhone = 5, visited = 100L)),
            mapOf(key to WatchNewReplyBaseline(12, 100L)))
        assertEquals(0, shrunk.snapshot.unreadTotal)
        val grown = applyWatchNewReplyBaselines(snap(sentByThisPhone(13, acked = 10, readOnPhone = 5, visited = 100L)), shrunk.baselines)
        assertEquals(3, grown.snapshot.unreadTotal)
    }

    @Test fun readIsTheLargerOfTheTwoReadCountsWhateverWasReceived() {
        var tried = 0
        for (replies in 0..14) for (readOnWatch in 0..replies + 3) for (readOnPhone in 0..replies)
            for (acked in 0..replies) for (visited in listOf(100L, 200L, 50L)) {
                val thread = sentByThisPhone(replies, acked, readOnPhone, visited)
                val expected = minOf(maxOf(readOnWatch, readOnPhone), replies)
                assertEquals(
                    "replies $replies, read on the watch $readOnWatch, on the phone $readOnPhone, received $acked, visited $visited",
                    expected, readOnWatchAfter(thread, readOnWatch),
                )
                tried++
            }
        assertTrue(tried > 10_000)
    }

    /** The three cases the counts were found wrong in, as they were found. */
    @Test fun theCasesFoundWrong() {
        // Received 12, read 8 on the phone and on the watch, 12 replies, the phone visited again: 4 stay new.
        assertEquals(8, readOnWatchAfter(sentByThisPhone(12, acked = 12, readOnPhone = 8, visited = 200L), readOnWatch = 8))
        // Read 12 on the watch, the phone at 8 with 8 received, 14 replies, the phone visited again: 2 new, not 6.
        assertEquals(12, readOnWatchAfter(sentByThisPhone(14, acked = 8, readOnPhone = 8, visited = 200L), readOnWatch = 12))
        // Read 8 on the watch, 12 on the phone with its visit time not moved on: the phone's read counts.
        assertEquals(12, readOnWatchAfter(sentByThisPhone(12, acked = 8, readOnPhone = 12, visited = 100L), readOnWatch = 8))
    }

    /** An older phone sends no read count: the watch goes on as it did with it. */
    @Test fun anOlderPhonesSnapshotIsCountedAsBefore() {
        for (replies in 0..10) for (readOnWatch in 0..replies + 2) for (previous in 0..replies) for (visited in listOf(50L, 100L, 200L)) {
            val thread = sentByThisPhone(replies, previous, 0, visited).copy(phoneReadCount = null)
            val phoneBase = replies - thread.newReplyCount
            val expected = when {
                visited > 100L -> phoneBase
                replies < readOnWatch -> phoneBase
                else -> readOnWatch
            }
            assertEquals("replies $replies, watch $readOnWatch, previous $previous, visited $visited",
                expected, readOnWatchAfter(thread, readOnWatch))
        }
    }

    /** Reading on the watch still marks only what was shown, over a phone read count. */
    @Test fun aReadOnTheWatchKeepsTheLargerCount() {
        val first = applyWatchNewReplyBaselines(snap(sentByThisPhone(20, acked = 20, readOnPhone = 15, visited = 200L)),
            mapOf(key to WatchNewReplyBaseline(5, 100L)))
        assertEquals(5, first.snapshot.unreadTotal)
        val read = markWatchThreadRead(first.snapshot, first.baselines, key, shownReplyCount = 10)
        assertEquals("the watch showed 10, the phone read 15", 5, read.snapshot.unreadTotal)
        val all = markWatchThreadRead(read.snapshot, read.baselines, key, shownReplyCount = 20)
        assertEquals(0, all.snapshot.unreadTotal)
        val again = applyWatchNewReplyBaselines(snap(sentByThisPhone(20, acked = 20, readOnPhone = 15, visited = 300L)), all.baselines)
        assertEquals("the phone's lower read count makes nothing new again", 0, again.snapshot.unreadTotal)
    }
}
