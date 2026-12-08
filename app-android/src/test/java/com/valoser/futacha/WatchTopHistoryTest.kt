package com.valoser.futacha

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.watch.WatchSnapshotBuilder
import org.junit.Assert.assertEquals
import org.junit.Test

// Audit 21: the change check copied the whole history and the previews and the builder sorted it again each time,
// though the watch is sent the 20 most recent threads only.
class WatchTopHistoryTest {
    private fun entry(id: Int, visited: Long, replies: Int = 1) = ThreadHistoryEntry(
        threadId = "$id", boardId = "b", title = "t$id", titleImageUrl = "", boardName = "B",
        boardUrl = "https://may.2chan.net/b/", lastVisitedEpochMillis = visited, replyCount = replies, hasAutoSave = id % 2 == 0
    )

    private val history = (1..60).map { entry(it, visited = (it * 7919L) % 1000L) }

    @Test fun theSnapshotFromTheTopThreadsIsTheSnapshotFromTheWholeHistory() {
        val builder = WatchSnapshotBuilder(nowMillis = { 1_000L })
        val boards = listOf(BoardSummary("b", "B", "", "https://may.2chan.net/b/", ""))
        assertEquals(builder.build(boards, history, listOf("t1")), builder.build(boards, history.watchTopHistory(), listOf("t1")))
        assertEquals(20, history.watchTopHistory().size)
    }

    @Test fun aChangeOutsideTheTopThreadsDoesNotChangeTheFingerprint() {
        val oldest = history.minBy { it.lastVisitedEpochMillis }
        val changed = history.map { if (it == oldest) it.copy(replyCount = 99) else it }
        assertEquals(history.watchTopHistory().watchSnapshotFingerprint(), changed.watchTopHistory().watchSnapshotFingerprint())
        // A change in the top threads does.
        val newest = history.maxBy { it.lastVisitedEpochMillis }
        val changedTop = history.map { if (it == newest) it.copy(replyCount = 99) else it }
        assertEquals(false, history.watchTopHistory().watchSnapshotFingerprint() == changedTop.watchTopHistory().watchSnapshotFingerprint())
    }
}
