package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.hasValidTransportShape
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchNewReplyCountsTest {
    private fun thread(replies: Int, new: Int, visited: Long = 100L) = WatchThreadSummary(
        threadId = "t1", boardId = "b", boardName = "B", boardUrl = "https://example.com/b/", title = "x",
        thumbnailUrl = null, replyCount = replies, previousReplyCount = replies - new, newReplyCount = new,
        lastVisitedEpochMillis = visited, isWatchWordMatch = false, previewPosts = emptyList()
    )

    private fun snap(vararg threads: WatchThreadSummary) =
        WatchSnapshot(1L, emptyList(), threads.toList(), emptyList(), threads.sumOf { it.newReplyCount }, 0)

    @Test fun theCountSurvivesTheSnapshotAskedForWhenTheWatchOpens() {
        // Received with 3 new, ACKed, then the open-time request answers with 0 new.
        val first = applyWatchNewReplyBaselines(snap(thread(13, 3)), emptyMap())
        val afterOpen = applyWatchNewReplyBaselines(snap(thread(13, 0)), first.baselines)
        assertEquals(3, afterOpen.snapshot.threads.single().newReplyCount)
        assertEquals(3, afterOpen.snapshot.unreadTotal)
        // More replies keep adding up.
        val more = applyWatchNewReplyBaselines(snap(thread(15, 2)), afterOpen.baselines)
        assertEquals(5, more.snapshot.threads.single().newReplyCount)
    }

    /** A thread left out of one snapshot (the 20-thread cap, the payload's fitting) still counts its replies when back. */
    @Test fun aThreadLeftOutOfOneSnapshotKeepsItsNewRepliesWhenItComesBack() {
        val other = thread(5, 0).copy(threadId = "t2")
        val first = applyWatchNewReplyBaselines(snap(thread(10, 3), other), emptyMap())
        assertEquals(3, first.snapshot.unreadTotal)
        val without = applyWatchNewReplyBaselines(snap(other), first.baselines)
        // Back with two more replies; the phone counts from a reply count it no longer had (0 new).
        val back = applyWatchNewReplyBaselines(snap(thread(12, 0), other), without.baselines)
        assertEquals(5, back.snapshot.threads.first { it.threadId == "t1" }.newReplyCount)
    }

    @Test fun openingOnTheWatchResetsIt() {
        val first = applyWatchNewReplyBaselines(snap(thread(13, 3)), emptyMap())
        val read = markWatchThreadRead(first.snapshot, first.baselines, watchNewReplyKey("https://example.com/b/", "t1"), 13)
        assertEquals(0, read.snapshot.unreadTotal)
        val again = applyWatchNewReplyBaselines(snap(thread(13, 0)), read.baselines)
        assertEquals(0, again.snapshot.unreadTotal)
        val newer = applyWatchNewReplyBaselines(snap(thread(14, 1)), again.baselines)
        assertEquals(1, newer.snapshot.unreadTotal)
    }

    /** 2026-12-15: a snapshot that came between the tap and the mark kept its newer replies new; they were read unseen. */
    @Test fun onlyTheRepliesShownAreMarkedRead() {
        val key = watchNewReplyKey("https://example.com/b/", "t1")
        val shown = applyWatchNewReplyBaselines(snap(thread(13, 3)), emptyMap())
        val newer = applyWatchNewReplyBaselines(snap(thread(20, 10)), shown.baselines)
        assertEquals(10, newer.snapshot.unreadTotal)
        val read = markWatchThreadRead(newer.snapshot, newer.baselines, key, shownReplyCount = 13)
        assertEquals("the 7 that came after the tap are still new", 7, read.snapshot.unreadTotal)
        // The next snapshot keeps them new.
        assertEquals(7, applyWatchNewReplyBaselines(snap(thread(20, 0)), read.baselines).snapshot.unreadTotal)
    }

    @Test fun aCountGoneDownIsAllRead() {
        val key = watchNewReplyKey("https://example.com/b/", "t1")
        val shown = applyWatchNewReplyBaselines(snap(thread(13, 3)), emptyMap())
        val fewer = applyWatchNewReplyBaselines(snap(thread(12, 2)), shown.baselines)
        assertEquals(2, fewer.snapshot.unreadTotal)
        val read = markWatchThreadRead(fewer.snapshot, fewer.baselines, key, shownReplyCount = 13)
        assertEquals(0, read.snapshot.unreadTotal)
        assertEquals(0, applyWatchNewReplyBaselines(snap(thread(12, 0)), read.baselines).snapshot.unreadTotal)
        assertEquals(1, applyWatchNewReplyBaselines(snap(thread(13, 1)), read.baselines).snapshot.unreadTotal)
    }

    @Test fun anOlderShownCountNeverMakesRepliesNewAgain() {
        val key = watchNewReplyKey("https://example.com/b/", "t1")
        val first = applyWatchNewReplyBaselines(snap(thread(20, 0)), emptyMap())
        val read = markWatchThreadRead(first.snapshot, first.baselines, key, shownReplyCount = 13)
        assertEquals(0, read.snapshot.unreadTotal)
        val negative = markWatchThreadRead(first.snapshot, first.baselines, key, shownReplyCount = -5)
        assertEquals(0, negative.snapshot.unreadTotal)
    }

    @Test fun openingOnThePhoneResetsIt() {
        val first = applyWatchNewReplyBaselines(snap(thread(13, 3)), emptyMap())
        val visited = applyWatchNewReplyBaselines(snap(thread(13, 0, visited = 200L)), first.baselines)
        assertEquals(0, visited.snapshot.unreadTotal)
    }

    // Audit 16: the watch added the new replies in Int, so two huge counts stored a negative total that the watch's
    // own shape check refused on the next load. It now holds at Int.MAX_VALUE, as the phone and the check count.
    @Test fun aHugeTotalIsHeldAtTheLargestIntLikeThePhoneCountsIt() {
        val huge = thread(Int.MAX_VALUE, Int.MAX_VALUE)
        val other = huge.copy(threadId = "t2")
        val snapshot = WatchSnapshot(1L, emptyList(), listOf(huge, other), emptyList(), Int.MAX_VALUE, 0)
        val result = applyWatchNewReplyBaselines(snapshot, emptyMap()).snapshot
        assertEquals(Int.MAX_VALUE, result.unreadTotal)
        assertTrue(result.hasValidTransportShape())
    }
}
