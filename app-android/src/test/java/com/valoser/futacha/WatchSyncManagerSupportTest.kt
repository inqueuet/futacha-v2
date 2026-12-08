package com.valoser.futacha

import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WatchSyncManagerSupportTest {
    @Test
    fun buildWatchReadAloudStatusUpdate_numbersUpdatesMonotonicallyWithinOneSession() {
        val source = WatchReadAloudSequenceSource(sessionId = 42L)
        val first = buildWatchReadAloudStatusUpdate(status = null, nowMillis = 1_000L, sequenceSource = source)
        val second = buildWatchReadAloudStatusUpdate(status = null, nowMillis = 500L, sequenceSource = source)
        assertEquals(42L, first.sessionId)
        assertEquals(42L, second.sessionId)
        assertEquals(1L, first.sequence)
        // Even when the phone clock moves backwards the sequence keeps increasing.
        assertEquals(2L, second.sequence)
        assertEquals(500L, second.updatedAtMillis)
    }

    @Test
    fun withWatchSendOrder_numbersSnapshotsWithinOneSessionAndKeepsTheContent() {
        val source = WatchReadAloudSequenceSource(sessionId = 42L)
        val built = WatchSnapshot(1_000L, emptyList(), emptyList(), emptyList(), 0, 0)
        val first = built.withWatchSendOrder(source)
        val second = built.copy(generatedAtMillis = 500L).withWatchSendOrder(source)
        assertEquals(built.copy(sessionId = 42L, sequence = 1L), first)
        // Even when the phone clock moves backwards the sequence keeps increasing.
        assertEquals(2L, second.sequence)
        assertEquals(42L, second.sessionId)
        assertEquals(500L, second.generatedAtMillis)
        assertNotEquals(watchReadAloudSequenceSource.sessionId, 0L)
        assertNotEquals(watchSnapshotSequenceSource.sessionId, 0L)
    }

    @Test
    fun resolveWatchRefreshCommandAction_coalescesIntoRunningRefreshInsteadOfCancelling() {
        assertEquals(
            WatchRefreshCommandAction.CoalesceIntoRunningRefresh,
            resolveWatchRefreshCommandAction(isRefreshJobActive = true)
        )
        assertEquals(
            WatchRefreshCommandAction.LaunchRefresh,
            resolveWatchRefreshCommandAction(isRefreshJobActive = false)
        )
    }

    @Test
    fun resolveWatchRefreshRequestDecision_startsWhenNoPriorRefreshExists() {
        assertEquals(
            WatchRefreshRequestDecision.StartRefresh,
            resolveWatchRefreshRequestDecision(
                isRefreshInFlight = false,
                lastRefreshStartedElapsedMillis = 0L,
                nowElapsedMillis = 1_000L,
                minIntervalMillis = 120_000L
            )
        )
    }

    @Test
    fun resolveWatchRefreshRequestDecision_skipsWhileRefreshIsInFlight() {
        assertEquals(
            WatchRefreshRequestDecision.RequestSnapshotOnly,
            resolveWatchRefreshRequestDecision(
                isRefreshInFlight = true,
                lastRefreshStartedElapsedMillis = 1_000L,
                nowElapsedMillis = 200_000L,
                minIntervalMillis = 120_000L
            )
        )
    }

    @Test
    fun resolveWatchRefreshRequestDecision_throttlesRecentRefreshAttempts() {
        assertEquals(
            WatchRefreshRequestDecision.RequestSnapshotOnly,
            resolveWatchRefreshRequestDecision(
                isRefreshInFlight = false,
                lastRefreshStartedElapsedMillis = 1_000L,
                nowElapsedMillis = 120_999L,
                minIntervalMillis = 120_000L
            )
        )
        assertEquals(
            WatchRefreshRequestDecision.StartRefresh,
            resolveWatchRefreshRequestDecision(
                isRefreshInFlight = false,
                lastRefreshStartedElapsedMillis = 1_000L,
                nowElapsedMillis = 121_000L,
                minIntervalMillis = 120_000L
            )
        )
    }

    @Test
    fun resolveWatchRefreshRequestDecision_skipsWhenElapsedClockMovesBackward() {
        assertEquals(
            WatchRefreshRequestDecision.RequestSnapshotOnly,
            resolveWatchRefreshRequestDecision(
                isRefreshInFlight = false,
                lastRefreshStartedElapsedMillis = 2_000L,
                nowElapsedMillis = 1_000L,
                minIntervalMillis = 120_000L
            )
        )
    }

    @Test
    fun shouldLoadWatchPreviewThreadPages_requiresRequestAndExpiredSuppressionWindow() {
        assertEquals(
            false,
            shouldLoadWatchPreviewThreadPages(
                includePreviewThreadPages = false,
                previewSuppressedUntilElapsedMillis = 0L,
                nowElapsedMillis = 10_000L
            )
        )
        assertEquals(
            false,
            shouldLoadWatchPreviewThreadPages(
                includePreviewThreadPages = true,
                previewSuppressedUntilElapsedMillis = 20_000L,
                nowElapsedMillis = 19_999L
            )
        )
        assertEquals(
            true,
            shouldLoadWatchPreviewThreadPages(
                includePreviewThreadPages = true,
                previewSuppressedUntilElapsedMillis = 20_000L,
                nowElapsedMillis = 20_000L
            )
        )
    }

    @Test
    fun shouldSendWatchReadAloudStatusUpdate_sendsFirstAndClearUpdatesImmediately() {
        assertEquals(
            true,
            shouldSendWatchReadAloudStatusUpdate(
                status = readAloudStatus(state = WatchReadAloudPlaybackState.Speaking),
                lastSentStatus = null,
                lastSentElapsedMillis = 0L,
                nowElapsedMillis = 1_000L,
                minIntervalMillis = 5_000L
            )
        )
        assertEquals(
            true,
            shouldSendWatchReadAloudStatusUpdate(
                status = null,
                lastSentStatus = readAloudStatus(state = WatchReadAloudPlaybackState.Speaking),
                lastSentElapsedMillis = 1_000L,
                nowElapsedMillis = 1_100L,
                minIntervalMillis = 5_000L
            )
        )
    }

    @Test
    fun shouldSendWatchReadAloudStatusUpdate_throttlesProgressUpdates() {
        assertEquals(
            false,
            shouldSendWatchReadAloudStatusUpdate(
                status = readAloudStatus(
                    state = WatchReadAloudPlaybackState.Speaking,
                    currentIndex = 2
                ),
                lastSentStatus = readAloudStatus(
                    state = WatchReadAloudPlaybackState.Speaking,
                    currentIndex = 1
                ),
                lastSentElapsedMillis = 1_000L,
                nowElapsedMillis = 5_999L,
                minIntervalMillis = 5_000L
            )
        )
        assertEquals(
            true,
            shouldSendWatchReadAloudStatusUpdate(
                status = readAloudStatus(
                    state = WatchReadAloudPlaybackState.Speaking,
                    currentIndex = 2
                ),
                lastSentStatus = readAloudStatus(
                    state = WatchReadAloudPlaybackState.Speaking,
                    currentIndex = 1
                ),
                lastSentElapsedMillis = 1_000L,
                nowElapsedMillis = 6_000L,
                minIntervalMillis = 5_000L
            )
        )
    }

    @Test
    fun shouldSendWatchReadAloudStatusUpdate_sendsPlaybackStateChangesImmediately() {
        assertEquals(
            true,
            shouldSendWatchReadAloudStatusUpdate(
                status = readAloudStatus(state = WatchReadAloudPlaybackState.Paused),
                lastSentStatus = readAloudStatus(state = WatchReadAloudPlaybackState.Speaking),
                lastSentElapsedMillis = 1_000L,
                nowElapsedMillis = 1_100L,
                minIntervalMillis = 5_000L
            )
        )
    }

    private fun readAloudStatus(
        state: WatchReadAloudPlaybackState,
        currentIndex: Int = 1
    ): WatchReadAloudStatus = WatchReadAloudStatus(
        boardId = "b",
        boardUrl = "https://may.2chan.net/b/",
        threadId = "100",
        state = state,
        postId = currentIndex.toString(),
        currentIndex = currentIndex,
        totalPosts = 10,
        updatedAtMillis = currentIndex.toLong()
    )

    /** Audit 01: a revisit (only lastVisited changes) must reach the watch so it clears the thread's new replies. */
    @Test
    fun watchSnapshotFingerprint_changesWhenOnlyTheLastVisitChanges() {
        val entry = com.valoser.futacha.shared.model.ThreadHistoryEntry(
            threadId = "1", boardId = "img", title = "t", titleImageUrl = "", boardName = "img",
            boardUrl = "https://may.2chan.net/img/res/1.htm", lastVisitedEpochMillis = 1_000L, replyCount = 3
        )
        val revisited = entry.copy(lastVisitedEpochMillis = 2_000L)
        org.junit.Assert.assertNotEquals(
            listOf(entry).watchSnapshotFingerprint(),
            listOf(revisited).watchSnapshotFingerprint()
        )
    }
}
