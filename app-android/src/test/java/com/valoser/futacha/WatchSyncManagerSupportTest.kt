package com.valoser.futacha

import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchTitlesHiddenWord
import com.valoser.futacha.shared.watch.WATCH_TITLES_HIDDEN_MAX_BYTES
import com.valoser.futacha.shared.watch.WATCH_TITLES_HIDDEN_ORDERED_MAX_BYTES
import com.valoser.futacha.shared.watch.compareWithoutClock
import com.valoser.futacha.shared.watch.decodeWatchTitlesHiddenPayload
import com.valoser.futacha.shared.watch.madeOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class WatchSyncManagerSupportTest {
    @Test
    fun buildWatchReadAloudStatusUpdate_numbersUpdatesMonotonicallyWithinOneSession() {
        val source = WatchReadAloudSequenceSource(sessionId = 42L)
        val first = buildWatchReadAloudStatusUpdate(status = null, nowMillis = 1_000L, sessionOrder = 7L, sequenceSource = source)
        val second = buildWatchReadAloudStatusUpdate(status = null, nowMillis = 500L, sessionOrder = 7L, sequenceSource = source)
        assertEquals(42L, first.sessionId)
        assertEquals(42L, second.sessionId)
        assertEquals(1L, first.sequence)
        // Even when the phone clock moves backwards the sequence keeps increasing.
        assertEquals(2L, second.sequence)
        assertEquals(500L, second.updatedAtMillis)
        assertEquals(7L, second.sessionOrder)
    }

    /** A later boot, or a later process in the same boot, has the larger place; an unknown one has none. */
    @Test
    fun watchSessionOrder_placesLaterProcessesHigherWithNoClock() {
        val earlier = watchSessionOrder(bootCount = 3, processStartElapsedMillis = 9_000_000L)
        val laterInTheBoot = watchSessionOrder(bootCount = 3, processStartElapsedMillis = 9_000_001L)
        val nextBoot = watchSessionOrder(bootCount = 4, processStartElapsedMillis = 10L)
        assertEquals(true, earlier in 1 until laterInTheBoot && laterInTheBoot < nextBoot)
        assertEquals(0L, watchSessionOrder(bootCount = -1, processStartElapsedMillis = 10L))
        assertEquals(0L, watchSessionOrder(bootCount = 1 shl 22, processStartElapsedMillis = 10L))
    }

    /** A snapshot's read-aloud order is the newest update given out before its status was read, and none before one. */
    @Test
    fun watchReadAloudOrderNow_isTheLastUpdateGivenOut() {
        val source = WatchReadAloudSequenceSource(sessionId = 42L)
        assertEquals(null, watchReadAloudOrderNow(sessionOrder = 7L, sequenceSource = source))
        val _ = buildWatchReadAloudStatusUpdate(status = null, nowMillis = 1L, sessionOrder = 7L, sequenceSource = source)
        assertEquals(com.valoser.futacha.shared.watch.WatchReadAloudOrder(7L, 42L, 1L), watchReadAloudOrderNow(7L, source))
        assertEquals(null, watchReadAloudOrderNow(sessionOrder = 0L, sequenceSource = source))
    }

    /**
     * The lock word's order is read where the phone stands among its snapshots: one built before it compares at or before
     * it, one built after compares after, whatever the clock; the ordered form goes only to a watch that reads it.
     */
    @Test
    fun theLockWordsOrderSplitsTheSnapshotsBuiltBeforeAndAfterIt() {
        val source = WatchReadAloudSequenceSource(sessionId = 42L)
        val built = WatchSnapshot(9_000L, emptyList(), emptyList(), emptyList(), 0, 0)
        val before = built.withWatchSendOrder(7L, source)
        val order = checkNotNull(watchSnapshotOrderNow(7L, source))
        val after = built.copy(generatedAtMillis = 1_000L).withWatchSendOrder(7L, source)
        assertEquals(0, checkNotNull(before.madeOrder).compareWithoutClock(order))
        assertEquals(1, checkNotNull(after.madeOrder).compareWithoutClock(order))
        // A later process of the same phone comes after, whatever its sequence.
        val nextProcess = built.withWatchSendOrder(8L, WatchReadAloudSequenceSource(sessionId = 43L))
        assertEquals(1, checkNotNull(nextProcess.madeOrder).compareWithoutClock(order))
        // No place for this process: no order (the watch goes by the clock).
        assertNull(watchSnapshotOrderNow(0L, source))
        assertNull(built.withWatchSendOrder(0L, source).madeOrder)

        val ordered = watchTitlesHiddenPayloadFor(5_000L, order, readsOrdered = true)
        assertEquals(WatchTitlesHiddenWord(5_000L, order), decodeWatchTitlesHiddenPayload(ordered))
        val decimal = watchTitlesHiddenPayloadFor(5_000L, order, readsOrdered = false)
        // What an older watch reads: a number, within its limit.
        assertEquals(5_000L, decimal.decodeToString().toLongOrNull())
        assertTrue(decimal.size <= WATCH_TITLES_HIDDEN_MAX_BYTES)
        assertEquals(WatchTitlesHiddenWord(5_000L, null), decodeWatchTitlesHiddenPayload(decimal))
        // The largest ordered form fits what this watch reads.
        val largest = watchTitlesHiddenPayloadFor(Long.MAX_VALUE, WatchReadAloudOrder(Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE), true)
        assertTrue("${largest.size}", largest.size <= WATCH_TITLES_HIDDEN_ORDERED_MAX_BYTES)
    }

    @Test
    fun withWatchSendOrder_numbersSnapshotsWithinOneSessionAndKeepsTheContent() {
        val source = WatchReadAloudSequenceSource(sessionId = 42L)
        val built = WatchSnapshot(1_000L, emptyList(), emptyList(), emptyList(), 0, 0)
        val first = built.withWatchSendOrder(7L, source)
        val second = built.copy(generatedAtMillis = 500L).withWatchSendOrder(7L, source)
        assertEquals(built.copy(sessionId = 42L, sequence = 1L, sessionOrder = 7L), first)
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
