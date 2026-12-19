package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Restoring or reopening one history row excepts that row alone from the last clear of everything. It used to lift
 * the clear itself, so another row deleted by the clear (one no per-row mark named, held only by the other store's
 * copy) came back at the next import.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ClearedHistoryExceptionTest {
    private val boardUrl = "https://may.2chan.net/b/"
    private val key = compatBoardKey(boardUrl)
    private val board = ClassicBoard(key, "虹裏", boardUrl, boardUrl, 0)
    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    private fun row(no: Int, visited: Long) =
        ClassicHistoryEntry(url(no), url(no), key, "虹裏", "$no", "スレ$no", contentUpdatedAtEpochMillis = visited, lastVisitedEpochMillis = visited)
    private fun modern(no: Int, visited: Long) = com.valoser.futacha.shared.model.ThreadHistoryEntry(
        threadId = "$no", boardId = "may", title = "スレ$no", titleImageUrl = "",
        boardName = "虹裏", boardUrl = boardUrl, lastVisitedEpochMillis = visited, replyCount = 1)

    private enum class Except { RESTORE, REOPEN }

    private fun withStore(block: suspend (store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore, clock: LongArray) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("cleared-history").toFile()
        val clock = longArrayOf(1_000L)
        val store = androidCompatibilityStore(JvmFileSystem(directory)) { clock[0] }
        try {
            store.initialize()
            store.upsertBoard(board)
            block(store, clock)
        } finally { store.close(); directory.deleteRecursively() }
    }

    private suspend fun except(store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore, how: Except, no: Int, visited: Long) {
        when (how) {
            Except.RESTORE -> store.importSettingsBackup(
                encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1, boards = listOf(board), history = listOf(row(no, visited))))
            )
            Except.REOPEN -> {
                store.forgetHistoryTombstones(listOf(url(no)))
                store.recordHistoryVisit(row(no, visited))
            }
        }
    }

    @Test fun aRowExceptedFromAClearNeverBringsBackAnotherRowTheClearDeleted() {
        for (how in Except.entries) withStore { store, clock ->
            store.recordHistoryVisit(row(1, 500))
            clock[0] = 2_000
            store.clearHistory()
            clock[0] = 3_000
            except(store, how, 1, 500)
            // Row 2 was visited before the clear, and only the other store's copy still holds it: it stays out.
            assertEquals(0, store.importModernHistory(listOf(modern(2, 1_500))), "$how")
            assertEquals(listOf("1"), store.history.first().map { it.threadNo }, "$how")
            // A row visited after the clear still comes in.
            assertEquals(1, store.importModernHistory(listOf(modern(3, 2_500))), "$how")
        }
    }

    @Test fun theExceptedRowItselfTakesTheCopysNewerVisit() {
        for (how in Except.entries) withStore { store, clock ->
            store.recordHistoryVisit(row(1, 500))
            clock[0] = 2_000
            store.clearHistory()
            clock[0] = 3_000
            except(store, how, 1, 500)
            assertEquals(1, store.importModernHistory(listOf(modern(1, 1_500))), "$how")
            assertEquals(1_500L, store.history.first().single().lastVisitedEpochMillis, "$how")
        }
    }

    @Test fun aLaterClearDeletesTheExceptedRowToo() {
        for (how in Except.entries) withStore { store, clock ->
            store.recordHistoryVisit(row(1, 500))
            clock[0] = 2_000
            store.clearHistory()
            clock[0] = 3_000
            except(store, how, 1, 500)
            clock[0] = 4_000
            store.clearHistory()
            assertEquals(0, store.importModernHistory(listOf(modern(1, 3_500), modern(2, 1_500))), "$how")
            assertEquals(emptyList(), store.history.first(), "$how")
        }
    }

    /**
     * A reopen whose visit never reached this store leaves an exception with no row: the next clear has no row to mark,
     * and its own time must cover the row again (the exception is from the clear before).
     */
    @Test fun aLaterClearEndsAnExceptionThatHasNoRow() = withStore { store, clock ->
        clock[0] = 2_000
        store.clearHistory()
        clock[0] = 3_000
        store.forgetHistoryTombstones(listOf(url(1)))
        clock[0] = 4_000
        store.clearHistory()
        assertEquals(0, store.importModernHistory(listOf(modern(1, 3_500))), "visited before the second clear")
        assertEquals(emptyList(), store.history.first())
        assertEquals(1, store.importModernHistory(listOf(modern(1, 4_500))), "visited after it")
    }

    /** By order, not by clock: the same millisecond, or a clock set back between the clear and the reopen. */
    @Test fun anExceptionMadeAfterTheClearHoldsWhateverTheClockSays() {
        for (how in Except.entries) for (afterClear in listOf(2_000L, 1_000L)) withStore { store, clock ->
            store.recordHistoryVisit(row(1, 500))
            clock[0] = 2_000
            store.clearHistory()
            clock[0] = afterClear
            except(store, how, 1, 500)
            assertEquals(1, store.importModernHistory(listOf(modern(1, 1_500))), "$how at $afterClear")
            assertEquals(0, store.importModernHistory(listOf(modern(2, 1_500))), "$how at $afterClear: another row stays out")
        }
    }

    @Test fun theDeletionTimeOfARow() {
        assertNull(classicHistoryDeletedAt(null, 2_000L, kept = true))
        assertEquals(2_000L, classicHistoryDeletedAt(null, 2_000L, kept = false))
        assertEquals(2_500L, classicHistoryDeletedAt(2_500L, 2_000L, kept = true), "the row's own deletion still counts")
        assertEquals(2_500L, classicHistoryDeletedAt(2_500L, null, kept = false))
    }
}
