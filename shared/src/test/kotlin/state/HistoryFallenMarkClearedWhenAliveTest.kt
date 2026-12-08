package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadStatus
import com.valoser.futacha.shared.ui.board.buildHistoryEntryFromPageAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Audit 2026-12-08 S03-05: a row marked fallen loses the mark when the thread is opened and found alive. */
class HistoryFallenMarkClearedWhenAliveTest {
    private val board = BoardSummary(id = "b", name = "二次元裏", category = "",
        url = "https://may.2chan.net/b/futaba.php", description = "", pinned = false)

    private val fallen = ThreadHistoryEntry(
        threadId = "123", boardId = "b", title = "t", titleImageUrl = "", boardName = "二次元裏",
        boardUrl = "https://may.2chan.net/b/futaba.php", lastVisitedEpochMillis = 1L, replyCount = 3,
        isAutoRefreshDisabled = true, lastConfirmedAliveEpochMillis = 100L,
        threadStatus = ThreadStatus(isDead = true, isIsolated = true)
    )

    private val page = ThreadPage("123", null, null, null, listOf(
        Post(id = "123", author = null, subject = null, timestamp = "t", messageHtml = "本文",
            imageUrl = null, thumbnailUrl = null)
    ))

    @Test
    fun openingTheLiveThreadTakesTheFallenMarkBack() {
        val opened = buildHistoryEntryFromPageAt(page, listOf(fallen), "123", null, board, timestampMillis = 500L)
        assertFalse(opened.threadStatus!!.isDead)
        assertTrue(opened.threadStatus!!.isIsolated, "other marks stay")

        val merged = mergeAppStateHistoryEntry(fallen, opened)
        assertFalse(merged.isAutoRefreshDisabled)
        assertFalse(merged.threadStatus!!.isDead)
        assertTrue(merged.threadStatus!!.isIsolated)
        assertEquals(500L, merged.lastConfirmedAliveEpochMillis)
    }

    @Test
    fun aWriteWithoutALaterConfirmationKeepsTheMarks() {
        // A background refresh that read the row before it fell writes later: the marks stay.
        val stale = fallen.copy(isAutoRefreshDisabled = false, threadStatus = null, lastVisitedEpochMillis = 2L)
        val merged = mergeAppStateHistoryEntry(fallen, stale)
        assertTrue(merged.isAutoRefreshDisabled)
        assertTrue(merged.threadStatus!!.isDead)

        val alive = fallen.copy(isAutoRefreshDisabled = false, threadStatus = null, lastConfirmedAliveEpochMillis = 50L)
        val olderConfirmation = mergeAppStateHistoryEntry(fallen, alive)
        assertTrue(olderConfirmation.isAutoRefreshDisabled)
        assertTrue(olderConfirmation.threadStatus!!.isDead)
    }

    @Test
    fun aNewFallenMarkIsKept() {
        val alive = fallen.copy(isAutoRefreshDisabled = false, threadStatus = null)
        val merged = mergeAppStateHistoryEntry(alive, fallen)
        assertTrue(merged.isAutoRefreshDisabled)
        assertTrue(merged.threadStatus!!.isDead)
    }
}
