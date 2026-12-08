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

    @Test fun openingOnTheWatchResetsIt() {
        val first = applyWatchNewReplyBaselines(snap(thread(13, 3)), emptyMap())
        val read = markWatchThreadRead(first.snapshot, first.baselines, watchNewReplyKey("https://example.com/b/", "t1"))
        assertEquals(0, read.snapshot.unreadTotal)
        val again = applyWatchNewReplyBaselines(snap(thread(13, 0)), read.baselines)
        assertEquals(0, again.snapshot.unreadTotal)
        val newer = applyWatchNewReplyBaselines(snap(thread(14, 1)), again.baselines)
        assertEquals(1, newer.snapshot.unreadTotal)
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
