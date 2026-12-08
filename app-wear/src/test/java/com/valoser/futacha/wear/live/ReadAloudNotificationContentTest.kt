package com.valoser.futacha.wear.live

import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchThreadSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadAloudNotificationContentTest {
    private val now = 1_000_000_000L

    @Test
    fun speakingShowsPositionInTitleAndShortText() {
        val content = ReadAloudLiveUpdateNotifier.readAloudNotificationContent(
            thread(status(WatchReadAloudPlaybackState.Speaking, index = 11, total = 40)), now
        )
        assertEquals(
            ReadAloudLiveUpdateNotifier.ReadAloudNotificationContent(
                title = "読み上げ中 12/40",
                text = "スレの題",
                shortCriticalText = "12/40",
                progressCurrent = 12,
                progressTotal = 40
            ),
            content
        )
    }

    @Test
    fun pausedSaysSo() {
        val content = ReadAloudLiveUpdateNotifier.readAloudNotificationContent(
            thread(status(WatchReadAloudPlaybackState.Paused, index = 0, total = 3)), now
        )
        assertEquals("読み上げ一時停止中 1/3", content.title)
        assertEquals("1/3", content.shortCriticalText)
    }

    @Test
    fun unknownTotalFallsBackToHundredAndShortLabel() {
        val content = ReadAloudLiveUpdateNotifier.readAloudNotificationContent(
            thread(status(WatchReadAloudPlaybackState.Speaking, index = 5, total = 0)), now
        )
        assertEquals("読み上げ中", content.title)
        assertEquals("読上げ", content.shortCriticalText)
        assertEquals(100, content.progressTotal)
        assertEquals(6, content.progressCurrent)
    }

    @Test
    fun indexPastTheEndIsClamped() {
        val content = ReadAloudLiveUpdateNotifier.readAloudNotificationContent(
            thread(status(WatchReadAloudPlaybackState.Speaking, index = 99, total = 10)), now
        )
        assertEquals("読み上げ中 10/10", content.title)
        assertEquals(10, content.progressCurrent)
    }

    @Test
    fun staleStatusIsTreatedAsNone() {
        val stale = status(WatchReadAloudPlaybackState.Speaking, index = 1, total = 4)
            .copy(updatedAtMillis = now - WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS - 1)
        val content = ReadAloudLiveUpdateNotifier.readAloudNotificationContent(thread(stale), now)
        assertEquals("読み上げ中", content.title)
        assertEquals("読上げ", content.shortCriticalText)
        assertEquals(0, content.progressCurrent)
        assertEquals(100, content.progressTotal)
    }

    private fun status(state: WatchReadAloudPlaybackState, index: Int, total: Int) = WatchReadAloudStatus(
        boardId = "b", boardUrl = "https://example.invalid/b/", threadId = "1", state = state,
        postId = null, currentIndex = index, totalPosts = total, updatedAtMillis = now - 1_000L
    )

    private fun thread(status: WatchReadAloudStatus) = WatchThreadSummary(
        threadId = "1", boardId = "b", boardName = "板", boardUrl = "https://example.invalid/b/",
        title = "スレの題", thumbnailUrl = null, replyCount = 10, previousReplyCount = null,
        newReplyCount = 0, lastVisitedEpochMillis = 0L, isWatchWordMatch = false,
        previewPosts = emptyList(), readAloudStatus = status
    )
}
