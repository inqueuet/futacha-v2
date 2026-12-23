package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.ui.AddressedSaves
import com.valoser.futacha.shared.ui.AiDeletePick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * としあき's AI deletes read every value they name: a thread URL or a title alone is the thread it names, never the
 * active tab's, and a board that cannot be found refuses the delete instead of falling back to the active tab's board.
 */
class ToshiakiAiDeleteTargetTest {
    private val a = ClassicBoard("a", "A板", "https://may.2chan.net/a/", "https://may.2chan.net/a/futaba.php", 0)
    private val b = ClassicBoard("b", "B板", "https://may.2chan.net/b/", "https://may.2chan.net/b/futaba.php", 1)
    private val boards = listOf(a, b)
    private val activeTab = ClassicTab(
        key = "t", canonicalUrl = "${a.canonicalUrl}res/11.htm", originalUrl = "${a.canonicalUrl}res/11.htm",
        boardKey = "a", boardName = "A板", threadNo = "11", title = "old",
        insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L
    )
    private val state = ClassicWorkspaceState(activeTabKey = "t", tabs = listOf(activeTab))

    private fun saved(threadId: String, board: ClassicBoard, title: String) = SavedThread(
        threadId = threadId, boardId = board.key, boardName = board.name, title = title, thumbnailPath = null,
        savedAt = 1, postCount = 1, imageCount = 0, videoCount = 0, totalSize = 1, status = SaveStatus.COMPLETED
    )

    private val savedRows = AddressedSaves(
        listOf(saved("11", a, "old"), saved("22", a, "wanted"), saved("11", b, "other")), addresses = emptyMap()
    )

    private fun delete(vararg parameters: Pair<String, String>) =
        FutachaAiCommand(FutachaAiAction.DeleteSavedThread, mapOf(*parameters), "siri")

    @Test
    fun aUrlOrATitleAloneIsTheThreadItNamesNotTheActiveTab() {
        for (command in listOf(delete("threadUrl" to "https://may.2chan.net/a/res/22.htm"), delete("title" to "wanted"))) {
            val pick = assertIs<AiDeletePick.Found<SavedThread>>(toshiakiSavedToDelete(command, savedRows, state, boards), "$command")
            assertEquals("22" to "a", pick.row.threadId to pick.row.boardId, "$command")
        }
        val onB = assertIs<AiDeletePick.Found<SavedThread>>(
            toshiakiSavedToDelete(delete("threadUrl" to "https://may.2chan.net/b/res/11.htm"), savedRows, state, boards)
        )
        assertEquals("11" to "b", onB.row.threadId to onB.row.boardId)
    }

    @Test
    fun aBoardThatCannotBeFoundRefusesInsteadOfTakingTheActiveTabsBoard() {
        assertIs<AiDeletePick.Refused>(toshiakiSavedToDelete(delete("board" to "存在しない", "thread" to "11"), savedRows, state, boards))
        assertIs<AiDeletePick.Refused>(toshiakiBoardToDelete(FutachaAiCommand(FutachaAiAction.DeleteBoard, mapOf("board" to "存在しない")), state, boards))
        // A number on two boards with no board named is not decided by the active tab.
        assertIs<AiDeletePick.Refused>(toshiakiSavedToDelete(delete("thread" to "11"), savedRows, state, boards))
        // Nothing named: the active tab's own thread.
        val shown = assertIs<AiDeletePick.Found<SavedThread>>(toshiakiSavedToDelete(delete(), savedRows, state, boards))
        assertEquals("11" to "a", shown.row.threadId to shown.row.boardId)
    }

    @Test
    fun aHistoryDeleteShowsAndTakesTheRowItNames() {
        fun entry(no: String, board: ClassicBoard, title: String) = ClassicHistoryEntry(
            canonicalUrl = "${board.canonicalUrl}res/$no.htm", originalUrl = "${board.canonicalUrl}res/$no.htm",
            boardKey = board.key, boardName = board.name, threadNo = no, title = title, contentUpdatedAtEpochMillis = 1L
        )
        val rows = listOf(entry("11", a, "old"), entry("22", a, "wanted"), entry("11", b, "other"))
        val pick = assertIs<AiDeletePick.Found<ClassicHistoryEntry>>(
            toshiakiHistoryToDelete(FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry, mapOf("url" to "https://may.2chan.net/b/res/11.htm")), rows, boards)
        )
        assertEquals("other", pick.row.title)
        assertTrue(pick.found.lines().any { it.contains("B板") }, "${pick.found.lines()}")
        // As this mode always did, a history delete that names no thread is refused (no active-tab fallback).
        assertIs<AiDeletePick.Refused>(toshiakiHistoryToDelete(FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry), rows, boards))
    }
}
