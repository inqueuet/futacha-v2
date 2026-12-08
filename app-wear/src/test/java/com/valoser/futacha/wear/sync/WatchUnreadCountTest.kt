package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_STALE_AGE_MILLIS
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.tile.futachaTileMainText
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchUnreadCountTest {
    private val now = 1_000_000_000L

    @Test
    fun theTileShowsTheWatchCountedTotalNotThePhones() {
        // The phone says 5 new; the watch already caught up to 8 of 10 replies, so 2 are new.
        val phone = snapshot(generatedAt = now, replyCount = 10, phoneNew = 5)
        val counted = applyWatchNewReplyBaselines(
            phone, mapOf(watchNewReplyKey("https://example.invalid/b/", "1") to WatchNewReplyBaseline(8, 0L))
        ).snapshot
        assertEquals(2, watchUnreadCount(counted))
        assertEquals("新着 2\n監視 0", futachaTileMainText(counted, now))
        assertEquals(WatchUnreadSummary.Count(2, stale = false), watchUnreadSummary(counted, now))
    }

    @Test
    fun zeroIsACount() {
        val s = snapshot(generatedAt = now, replyCount = 3, phoneNew = 0)
        assertEquals(WatchUnreadSummary.Count(0, stale = false), watchUnreadSummary(s, now))
    }

    @Test
    fun noSnapshotIsNoData() {
        assertEquals(WatchUnreadSummary.NoData, watchUnreadSummary(null, now))
    }

    @Test
    fun anOldSnapshotIsMarkedStale() {
        val s = snapshot(generatedAt = now - WATCH_SNAPSHOT_STALE_AGE_MILLIS - 1, replyCount = 3, phoneNew = 3)
        assertEquals(WatchUnreadSummary.Count(3, stale = true), watchUnreadSummary(s, now))
    }

    @Test
    fun aSnapshotFromTheFutureIsMarkedStale() {
        val s = snapshot(generatedAt = now + 60 * 60_000L, replyCount = 3, phoneNew = 1)
        assertEquals(WatchUnreadSummary.Count(1, stale = true), watchUnreadSummary(s, now))
    }

    private fun snapshot(generatedAt: Long, replyCount: Int, phoneNew: Int) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = emptyList(),
        threads = listOf(
            WatchThreadSummary(
                threadId = "1", boardId = "b", boardName = "板", boardUrl = "https://example.invalid/b/",
                title = "スレ", thumbnailUrl = null, replyCount = replyCount, previousReplyCount = null,
                newReplyCount = phoneNew, lastVisitedEpochMillis = 0L, isWatchWordMatch = false,
                previewPosts = emptyList()
            )
        ),
        watchWords = emptyList(),
        unreadTotal = phoneNew,
        watchMatchTotal = 0
    )
}
