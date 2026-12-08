package com.valoser.futacha.shared.watch

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WatchReadAloudFreshnessTest {
    private val now = 1_000_000_000L
    private fun status(at: Long) = WatchReadAloudStatus(
        boardId = "b", boardUrl = "u", threadId = "t", state = WatchReadAloudPlaybackState.entries.first(), postId = null, currentIndex = 0, totalPosts = 1,
        updatedAtMillis = at
    )

    @Test fun aPhoneClockAheadByUpToTheSnapshotAllowanceIsFresh() {
        assertTrue(status(now + 3_000L).isFreshAt(now))
        assertTrue(status(now + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS).isFreshAt(now))
        assertFalse(status(now + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS + 1L).isFreshAt(now))
        assertTrue(status(now - WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS).isFreshAt(now))
        assertFalse(status(now - WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS - 1L).isFreshAt(now))
    }
}
