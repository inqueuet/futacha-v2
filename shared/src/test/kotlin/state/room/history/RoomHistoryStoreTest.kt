package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadStatus
import com.valoser.futacha.shared.model.ThreadViewedSnapshot
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.AppStateHistoryScrollUpdateRequest
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S3 (design part 2, 3-2, 3-4 and 3-5): the history on the tables.
 *
 * - Every field round-trips; every field of the model has a column.
 * - A write touches only the rows that changed; opening a thread again rewrites that row's sort_key alone.
 * - The same history operations give the same lists on the tables as on the files, after each step and after a
 *   restart (a scripted run through AppStateStore on both).
 * - The deletion scenarios of HistoryTombstonePersistenceTest and the reading position of ReadingPositionRestartTest,
 *   on the tables.
 */
@RunWith(RobolectricTestRunner::class)
class RoomHistoryStoreTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val database = HistoryTestDatabase("history-store-test.db")
    private val storage = FakePlatformStateStorage()

    @AfterTest fun close() = database.close()

    private fun now() = Clock.System.now().toEpochMilliseconds()
    private fun entry(no: Int, visited: Long = now() - 60_000) = ThreadHistoryEntry(
        no.toString(), "b", "題$no", "", "may", "https://may.2chan.net/b/res/$no.htm",
        lastVisitedEpochMillis = visited, replyCount = 3
    )

    private fun roomStore(maxEntries: Int = 20_000) = RoomHistoryStore(database.tables, null, json, "test", maxEntries)
    private fun appStore(history: AppStateHistoryStore = roomStore()) = AppStateStore(storage, history)
    private suspend fun <T> withStore(block: suspend (AppStateStore) -> T): T {
        val store = appStore()
        try { return block(store) } finally { store.close() }
    }
    private fun rows() = offMain { database.tables.dao.entries() }

    @Test fun everyFieldOfTheModelHasAColumn() {
        val fields = (0 until ThreadHistoryEntry.serializer().descriptor.elementsCount)
            .map(ThreadHistoryEntry.serializer().descriptor::getElementName).toSet()
        assertEquals(fields, HISTORY_FIELD_COLUMNS.keys, "a field of ThreadHistoryEntry without a column (or a column for a field that went)")
        val columns = HistoryTables.createStatements.first()
        HISTORY_FIELD_COLUMNS.values.flatten().forEach { column -> assertTrue("`$column`" in columns, "$column is not in history_entry") }
    }

    @Test fun everyFieldRoundTrips() = runBlocking {
        val full = ThreadHistoryEntry(
            threadId = "123", boardId = "img", title = "題", titleImageUrl = "https://x/t.jpg", boardName = "虹裏",
            boardUrl = "https://img.2chan.net/b/futaba.php", lastVisitedEpochMillis = 1_700_000_000_123, replyCount = 42,
            lastReadItemIndex = 7, lastReadItemOffset = -3, lastReadPostId = "p9", hasAutoSave = true,
            isAutoRefreshDisabled = true, lastConfirmedAliveEpochMillis = 1_700_000_000_000, hasSelfPost = true,
            lastSelfPostEpochMillis = 1_699_999_999_999, threadStatus = ThreadStatus(isDead = true, isAdminDeleted = true),
            lastViewedSnapshot = ThreadViewedSnapshot(postCount = 40, lastPostId = null, viewedAtEpochMillis = 5),
        )
        val empty = ThreadHistoryEntry("1", title = "", titleImageUrl = "", boardName = "", boardUrl = "", lastVisitedEpochMillis = 0, replyCount = 0)
        val noStatus = full.copy(threadId = "124", threadStatus = ThreadStatus(), lastViewedSnapshot = ThreadViewedSnapshot(1, "q", 2))
        roomStore().persistHistorySnapshot(listOf(full, empty, noStatus))
        database.reopen()
        assertEquals(listOf(full, empty, noStatus), roomStore().readHistorySnapshot(null) { null })
        val canonical = rows().first { it.threadId == "123" }.canonicalThreadUrl
        assertEquals(full.toCompatHistoryEntry()?.canonicalUrl, canonical)
        assertTrue(canonical.orEmpty().contains("123"), "canonical thread URL: $canonical")
        assertTrue(rows().all { it.inApp == 1 && it.inCompat == 0 })
    }

    @Test fun openingAThreadAgainRewritesItsSortKeyAlone() = runBlocking {
        val store = roomStore()
        val (a, b, c) = listOf(entry(1), entry(2), entry(3))
        store.persistHistorySnapshot(listOf(a, b, c))
        assertEquals(listOf(0L, 1L, 2L), rows().map { it.sortKey })
        store.persistHistorySnapshot(listOf(b.copy(replyCount = 9), a, c))
        assertEquals(listOf("2" to -1L, "1" to 0L, "3" to 2L), rows().map { it.threadId to it.sortKey })
        store.persistHistorySnapshot(listOf(b.copy(replyCount = 9), a, c, entry(4)))
        assertEquals(listOf("2" to -1L, "1" to 0L, "3" to 2L, "4" to 3L), rows().map { it.threadId to it.sortKey })
        store.persistHistorySnapshot(listOf(entry(5), b.copy(replyCount = 9), c))
        assertEquals(listOf("5" to -2L, "2" to -1L, "3" to 2L), rows().map { it.threadId to it.sortKey })
        assertEquals(9, rows().first { it.threadId == "2" }.replyCount)
    }

    @Test fun sortKeysKeepTheLongestIncreasingRunAtTheEnd() {
        assertContentEquals(longArrayOf(0, 1, 2), RoomHistoryStore.assignSortKeys(listOf(null, null, null)))
        assertContentEquals(longArrayOf(4, 5, 6), RoomHistoryStore.assignSortKeys(listOf(null, 5, null)))
        assertContentEquals(longArrayOf(-1, 0, 2, 3), RoomHistoryStore.assignSortKeys(listOf(1, 0, 2, null)))
        assertContentEquals(longArrayOf(1, 2, 9), RoomHistoryStore.assignSortKeys(listOf(3, 2, 9)))
        assertContentEquals(longArrayOf(), RoomHistoryStore.assignSortKeys(emptyList()))
    }

    @Test fun aRepeatedIdentityKeepsItsFirstPlaceAndItsLastContents() = runBlocking {
        val store = roomStore()
        store.persistHistorySnapshot(listOf(entry(1), entry(2), entry(1).copy(replyCount = 77)))
        assertEquals(listOf("1" to 77, "2" to 3), rows().map { it.threadId to it.replyCount })
    }

    @Test fun anEmptyHistoryClearsTheRowsAndWhatTheImportKept() = runBlocking {
        offMain { database.tables.inTransaction { database.tables.dao.insertSkipped(listOf(HistorySkippedEntity("history", "k", "missing", ByteArray(0)))) } }
        val store = roomStore()
        store.persistHistorySnapshot(listOf(entry(1)))
        store.persistHistorySnapshot(emptyList())
        assertEquals(emptyList(), rows())
        assertEquals(emptyList(), offMain { database.tables.dao.skipped("history") })
    }

    @Test fun changesMoveOncePerWrite() = runBlocking {
        val store = roomStore()
        val before = store.changes.value
        store.persistHistorySnapshot(listOf(entry(1)))
        store.persistHistorySnapshot(listOf(entry(1)))
        assertEquals(before + 2, store.changes.value)
    }

    /**
     * The same operations through AppStateStore on the files and on the tables give the same history after every step,
     * and again after both are opened anew (with a limit of 3, so trimming runs too).
     */
    @Test fun theTablesGiveTheSameHistoryAsTheFilesStepByStep() = runBlocking {
        val files = InMemoryFileSystem()
        val fileStorage = FakePlatformStateStorage()
        fun onFiles() = AppStateStore(fileStorage, AppStateHistoryFileStore(files, json, "files", maxEntries = 3))
        fun onTables() = AppStateStore(storage, roomStore(maxEntries = 3))
        // One clock reading per step, taken at its first use (after the clear for "set again"), for both stores.
        val mergedAt by lazy { now() }
        val setAgainAt by lazy { now() }
        val steps: List<Pair<String, suspend (AppStateStore) -> Unit>> = listOf(
            "set" to { s -> s.setHistory(listOf(entry(1, 10), entry(2, 20))) },
            "prepend" to { s -> s.prependOrReplaceHistoryEntry(entry(3, 30)) },
            "reopen first" to { s -> s.prependOrReplaceHistoryEntry(entry(1, 40)) },
            "add beyond the limit" to { s -> s.prependOrReplaceHistoryEntry(entry(4, 50)) },
            "upsert" to { s -> s.upsertHistoryEntry(entry(3, 30).copy(replyCount = 12)) },
            "scroll" to { s ->
                s.updateHistoryScrollPositionImmediately(AppStateHistoryScrollUpdateRequest(
                    threadId = "4", boardId = "b", index = 5, offset = 6, postId = "x",
                    title = "題4", titleImageUrl = "", boardName = "may", boardUrl = "https://may.2chan.net/b/res/4.htm", replyCount = 3))
            },
            "remove" to { s -> s.removeHistoryEntry(entry(1)) },
            "merge" to { s -> s.mergeHistoryEntries(listOf(entry(1, 10), entry(7, mergedAt))) },
            "restore reversed" to { s -> s.restoreHistory { it.reversed() } },
            "clear" to { s -> s.clearHistory() },
            "set again" to { s -> s.setHistory(listOf(entry(8, setAgainAt), entry(9, setAgainAt))) },
        )
        var fileStore = onFiles()
        var tableStore = onTables()
        try {
            steps.forEach { (label, step) ->
                step(fileStore)
                step(tableStore)
                assertEquals(fileStore.readHistory(), tableStore.readHistory(), "after $label")
                assertEquals(fileStore.history.first(), tableStore.history.first(), "after $label (flow)")
                fileStore.close(); tableStore.close()
                database.reopen()
                fileStore = onFiles(); tableStore = onTables()
                assertEquals(fileStore.readHistory(), tableStore.readHistory(), "after $label and a restart")
            }
        } finally {
            fileStore.close(); tableStore.close()
        }
    }

    // HistoryTombstonePersistenceTest and ReadingPositionRestartTest run on the tables through their Room subclasses (9380df7);
    // the restart scenarios are not repeated here. Only what the tables alone show stays.

    @Test fun aClearIsStoredAsItsTimeAlone() = runBlocking {
        withStore { it.setHistory((1..3).map { entry(it) }); it.clearHistory() }
        val kept = RoomHistoryTombstones(database.tables).read()
        assertTrue(kept.clearedAtMillis > 0)
        assertTrue(kept.entries.isEmpty(), "a clear is its time, not a row per entry")
    }
}
