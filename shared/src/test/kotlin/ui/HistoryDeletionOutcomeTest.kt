package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.resolveSavedThreadStorageId
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.toshiaki.toldWhenNotDone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Every way a deletion of history rows ends, through every entry point that tells it. A history that could not be
 * written, or saved copies left behind (a later recovery can bring the thread back), were told as "削除しました" by the AI
 * and only logged by としあき(仮): the person could not tell that the copy stayed.
 */
class HistoryDeletionOutcomeTest {
    private enum class Fault { NONE, HISTORY_NOT_WRITTEN, OWN_MARKS_NOT_WRITTEN, SAVED_COPY_LEFT }

    private enum class EntryPoint { AI_DELETE_ROW, AI_CLEAR, DELETE_ROW, DELETE_ROWS, CLEAR }

    private class Setup(fault: Fault) {
        val storage = FakePlatformStateStorage()
        val stateStore = AppStateStore(storage)
        private val files: FileSystem = InMemoryFileSystem().let { memory ->
            if (fault != Fault.SAVED_COPY_LEFT) memory else object : FileSystem by memory {
                override suspend fun deleteRecursively(path: String): Result<Unit> = Result.failure(IOException("cannot delete"))
            }
        }
        val repository = SavedThreadRepository(files, baseDirectory = "auto")
        val rows = listOf(row("123"), row("456"))

        suspend fun seed(fault: Fault) {
            stateStore.setHistory(rows)
            rows.forEach {
                files.writeString("auto/${resolveSavedThreadStorageId(saved(it.threadId))}/1.jpg", "picture").getOrThrow()
                repository.addThreadToIndex(saved(it.threadId), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            }
            storage.failHistoryUpdate = fault == Fault.HISTORY_NOT_WRITTEN
            if (fault == Fault.OWN_MARKS_NOT_WRITTEN) {
                rows.forEach { stateStore.addSelfPostIdentifier(it.threadId, "77", it.boardId) }
                storage.failSelfPostIdentifiersUpdate = true
            }
        }

        fun inputs() = FutachaAiRouterInputs(
            stateStore = stateStore,
            boards = listOf(BoardSummary("b", "二次元裏", "futaba", "https://may.2chan.net/b/", "test board")),
            history = rows,
            navigationState = FutachaNavigationState(),
            updateNavigationState = { FutachaAiMove.Made },
            historyRefresher = null,
            savedThreadRepository = null,
            autoSavedThreadRepository = repository,
            isCookieManagementAvailable = true,
            appVersion = "test",
            isAiCommandEnabled = true
        )
    }

    @Test
    fun everyEntryPointTellsEveryEnding() = runBlocking {
        var faultsMade = 0
        for (entryPoint in EntryPoint.entries) for (fault in Fault.entries) {
            val where = "$entryPoint with $fault"
            val setup = Setup(fault)
            setup.seed(fault)
            val outcome: HistoryDeletion = when (entryPoint) {
                EntryPoint.AI_DELETE_ROW, EntryPoint.AI_CLEAR -> {
                    val command = if (entryPoint == EntryPoint.AI_CLEAR) FutachaAiCommand(FutachaAiAction.ClearHistory)
                    else FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry, mapOf("board" to "b", "thread" to "123"))
                    when (val told = confirmAndExecuteFutachaAiCommand(command = command, inputs = setup.inputs())) {
                        is FutachaAiCommandOutcome.Completed -> HistoryDeletion.Done
                        is FutachaAiCommandOutcome.Failed -> when (told.message) {
                            HISTORY_DELETION_NOT_WRITTEN_MESSAGE -> HistoryDeletion.NotWritten
                            HISTORY_DELETION_COPIES_LEFT_MESSAGE -> HistoryDeletion.SavedCopiesLeft(emptyList())
                            else -> error("$where: told ${told.message}")
                        }
                        else -> error("$where: $told")
                    }
                }
                EntryPoint.DELETE_ROW -> dismissHistoryEntry(setup.stateStore, setup.repository, entry = setup.rows[0])
                EntryPoint.DELETE_ROWS -> dismissHistoryEntries(setup.stateStore, setup.repository, entries = setup.rows)
                EntryPoint.CLEAR -> clearHistory(setup.stateStore, setup.repository, onSkippedThreadsCleared = {})
            }
            val deletedRows = if (entryPoint == EntryPoint.AI_DELETE_ROW || entryPoint == EntryPoint.DELETE_ROW) setOf("123")
            else setOf("123", "456")
            val left = setup.stateStore.history.first().map { it.threadId }.toSet()
            val savedLeft = setup.repository.getAllThreads().map { it.threadId }.toSet()
            when (fault) {
                Fault.NONE -> {
                    assertEquals(HistoryDeletion.Done, outcome, where)
                    assertTrue(left.none { it in deletedRows }, where)
                    assertTrue(savedLeft.none { it in deletedRows }, where)
                }
                Fault.HISTORY_NOT_WRITTEN -> {
                    faultsMade++
                    assertEquals(HistoryDeletion.NotWritten, outcome, where)
                    // Nothing was deleted: the rows and their saved copies stay together.
                    assertEquals(setOf("123", "456"), left, where)
                    assertEquals(setOf("123", "456"), savedLeft, where)
                }
                // The rows are gone: the saved copies go with them, whatever became of the marks.
                Fault.OWN_MARKS_NOT_WRITTEN -> {
                    faultsMade++
                    assertTrue(left.none { it in deletedRows }, where)
                    assertTrue(savedLeft.none { it in deletedRows }, where)
                }
                Fault.SAVED_COPY_LEFT -> {
                    faultsMade++
                    assertIs<HistoryDeletion.SavedCopiesLeft>(outcome, where)
                    assertTrue(left.none { it in deletedRows }, where)
                }
            }
        }
        assertEquals(EntryPoint.entries.size * (Fault.entries.size - 1), faultsMade)
    }

    /** としあき(仮)'s store work tells a failure by its message, so a deletion not done is thrown with the words to say. */
    @Test
    fun toshiakiTellsADeletionNotDoneByItsMessage() {
        HistoryDeletion.Done.toldWhenNotDone()
        assertEquals(
            HISTORY_DELETION_NOT_WRITTEN_MESSAGE,
            assertFailsWith<IOException> { HistoryDeletion.NotWritten.toldWhenNotDone() }.message
        )
        assertEquals(
            HISTORY_DELETION_COPIES_LEFT_MESSAGE,
            assertFailsWith<IOException> { HistoryDeletion.SavedCopiesLeft(listOf(IOException("x"))).toldWhenNotDone() }.message
        )
    }

    private companion object {
        fun row(threadId: String) = ThreadHistoryEntry(
            threadId = threadId,
            boardId = "b",
            title = "スレ$threadId",
            titleImageUrl = "",
            boardName = "二次元裏",
            boardUrl = "https://may.2chan.net/b/",
            lastVisitedEpochMillis = 1L,
            replyCount = 10
        )

        fun saved(threadId: String) = SavedThread(
            threadId = threadId,
            boardId = "b",
            boardName = "board",
            title = "title-$threadId",
            storageId = buildThreadStorageId("b", threadId),
            thumbnailPath = null,
            savedAt = 1L,
            postCount = 1,
            imageCount = 0,
            videoCount = 0,
            totalSize = 1L,
            status = SaveStatus.COMPLETED
        )
    }
}
