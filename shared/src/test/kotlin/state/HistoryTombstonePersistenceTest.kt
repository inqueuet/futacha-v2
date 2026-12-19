package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.test.*

/**
 * B2 of docs/shared-history-tabs-plan-2026-11-09.md: history deletions survive a restart (audit F3, F8). 12-S3 (design
 * part 2, 3-5): the cases that do not look at the store's own files run on each subclass's store -
 * [HistoryTombstonePersistenceTest] the split files, HistoryTombstonePersistenceRoomTest the history tables.
 */
abstract class HistoryTombstonePersistenceCases {
    internal val storage = FakePlatformStateStorage()
    internal val files = InMemoryFileSystem()
    protected val json = Json { ignoreUnknownKeys = true }
    protected fun now() = Clock.System.now().toEpochMilliseconds()
    protected fun entry(no: Int, visited: Long = now() - 60_000) = ThreadHistoryEntry(
        no.toString(), "b", "題$no", "", "may", "https://may.2chan.net/b/res/$no.htm",
        lastVisitedEpochMillis = visited, replyCount = 3
    )
    /** A store on what this class keeps the history in; a new one on the same place after a restart. */
    internal abstract fun historyStore(tag: String): AppStateHistoryStore
    /** Added to the history's wall clock (the tests move it past the deletions' 10-minute retention). */
    protected var clockAheadMillis = 0L
    private fun store() = AppStateStore(storage, historyStore("tombstones"), historyNowMillis = { now() + clockAheadMillis })
    protected suspend fun <T> withStore(block: suspend (AppStateStore) -> T): T {
        val store = store()
        try { return block(store) } finally { store.close() }
    }
    /** What the start-up / mode-switch merges do: add a copy read from the other store. */
    protected suspend fun AppStateStore.mergeCopy(vararg rows: ThreadHistoryEntry) =
        updateHistory { current -> current + rows.filter { row -> current.none { it.threadId == row.threadId } } }

    @Test fun aDeletedRowDoesNotComeBackFromAnOldCopyAfterARestart() = runBlocking {
        val old = entry(1)
        withStore { it.setHistory(listOf(old, entry(2))); it.removeHistoryEntry(old) }
        withStore { restarted ->
            restarted.mergeCopy(old)
            assertEquals(listOf("2"), restarted.readHistory().map { it.threadId })
        }
    }

    @Test fun deletingARowThisStoreDoesNotHoldStillKeepsItsTombstone() = runBlocking {
        val onlyInTheCopy = entry(5)
        withStore { it.removeHistoryEntries(listOf(onlyInTheCopy)) }
        withStore { restarted ->
            restarted.mergeCopy(onlyInTheCopy)
            assertTrue(restarted.readHistory().isEmpty())
        }
    }

    @Test fun aLateOpenWithATicketTakenBeforeTheDeletionIsRefused() = runBlocking {
        withStore { store ->
            val row = entry(1)
            store.setHistory(listOf(row))
            val request = store.askHistoryOpen(row.threadId, row.boardId, row.boardUrl)
            store.removeHistoryEntry(row)
            assertEquals(HistoryOpenOutcome.DeletedSince, store.prependOrReplaceHistoryEntry(row.copy(lastVisitedEpochMillis = now()), request))
            assertTrue(store.readHistory().isEmpty())
            // Opened again after the deletion: it goes in.
            store.openNow(row.copy(lastVisitedEpochMillis = now()))
            assertEquals(listOf("1"), store.readHistory().map { it.threadId })
        }
    }

    @Test fun anOpenGoesInEvenWithTheDeletionsTimeOrAClockSetBack() = runBlocking {
        val row = entry(1, visited = now())
        withStore { it.setHistory(listOf(row)); it.removeHistoryEntry(row) }
        withStore { restarted ->
            restarted.openNow(row.copy(lastVisitedEpochMillis = 1L))
            assertEquals(listOf("1"), restarted.readHistory().map { it.threadId })
        }
        // The open lifted the tombstone for good.
        withStore { again -> assertEquals(listOf("1"), again.readHistory().map { it.threadId }) }
    }

    @Test fun importsTheUserChoseGoInAfterARestart() = runBlocking {
        val archived = entry(1)
        val ftt = entry(2)
        withStore { it.setHistory(listOf(archived, ftt)); it.removeHistoryEntries(listOf(archived, ftt)) }
        withStore { restarted ->
            val ticket = restarted.beginHistoryImport()
            restarted.mergeImportedHistory(listOf(archived), ticket)
            restarted.importHistoryEntries(listOf(ftt))
            assertEquals(setOf("1", "2"), restarted.readHistory().map { it.threadId }.toSet())
        }
    }

    @Test fun aBackgroundRefreshDoesNotCreateATombstonedRow() = runBlocking {
        val row = entry(1)
        withStore { it.setHistory(listOf(row)); it.removeHistoryEntry(row) }
        withStore { restarted ->
            restarted.upsertHistoryEntry(row.copy(replyCount = 9, lastVisitedEpochMillis = now() + 1_000))
            restarted.mergeHistoryEntries(listOf(row.copy(replyCount = 9)))
            assertTrue(restarted.history.first().isEmpty())
        }
    }

    // The open's counter-examples (the owner's design plan, history section): each is one order of "the person asked",
    // "a deletion" and "the write lands". 1 and 2 are a pair: a store that refused every open would pass 1 alone.

    private fun AppStateStore.ask(row: ThreadHistoryEntry) = askHistoryOpen(row.threadId, row.boardId, row.boardUrl)
    protected suspend fun AppStateStore.ids() = readHistory().map { it.threadId }

    @Test fun anOpenAskedBeforeItsRowWasDeletedDoesNotBringItBack() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            val asked = store.ask(a)
            store.removeHistoryEntry(a)
            assertEquals(HistoryOpenOutcome.DeletedSince, store.prependOrReplaceHistoryEntry(a.copy(lastVisitedEpochMillis = now()), asked))
            assertTrue(store.ids().isEmpty())
            // Nor does an old copy from another mode afterwards: the deletion still stands.
            store.mergeCopy(a)
            assertTrue(store.ids().isEmpty())
        }
    }

    @Test fun anOpenAskedAfterItsRowWasDeletedBringsItBack() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            store.removeHistoryEntry(a)
            val asked = store.ask(a)
            assertEquals(HistoryOpenOutcome.Saved, store.prependOrReplaceHistoryEntry(a.copy(lastVisitedEpochMillis = now()), asked))
            assertEquals(listOf("1"), store.ids())
        }
    }

    @Test fun anotherRowsDeletionDoesNotStopAnOpen() = runBlocking {
        withStore { store ->
            val a = entry(1)
            val b = entry(2)
            store.setHistory(listOf(b))
            val asked = store.ask(a)
            store.removeHistoryEntry(b)
            assertEquals(HistoryOpenOutcome.Saved, store.prependOrReplaceHistoryEntry(a, asked))
            assertEquals(listOf("1"), store.ids())
            store.mergeCopy(b)
            assertEquals(listOf("1"), store.ids())
        }
    }

    @Test fun aClearAfterTheOpenWasAskedWinsAndAnOpenAfterItGoesIn() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a, entry(2)))
            val asked = store.ask(a)
            val _ = store.clearHistory()
            assertEquals(HistoryOpenOutcome.DeletedSince, store.prependOrReplaceHistoryEntry(a.copy(lastVisitedEpochMillis = now()), asked))
            assertTrue(store.ids().isEmpty())
            assertEquals(HistoryOpenOutcome.Saved, store.openNow(a.copy(lastVisitedEpochMillis = now())))
            assertEquals(listOf("1"), store.ids())
        }
    }

    @Test fun anOpenAskedForOneThreadCannotWriteAnother() = runBlocking {
        withStore { store ->
            val asked = store.ask(entry(1))
            assertEquals(HistoryOpenOutcome.OtherThread, store.prependOrReplaceHistoryEntry(entry(2), asked))
            assertTrue(store.ids().isEmpty())
        }
    }

    @Test fun aReopenKeepsTheSameRuleForTheRowsItBringsBack() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            val asked = store.askHistoryReopen()
            store.removeHistoryEntry(a)
            assertEquals(HistoryOpenOutcome.DeletedSince, store.prependOrReplaceHistoryEntry(a.copy(lastVisitedEpochMillis = now()), asked))
            // としあき(仮)'s lift of the deletion, asked before it, leaves it too.
            store.forgetHistoryTombstones(listOf(a), asked)
            store.mergeCopy(a)
            assertTrue(store.ids().isEmpty())
            // Asked after the deletion: both bring it back.
            store.forgetHistoryTombstones(listOf(a), store.askHistoryReopen())
            store.mergeCopy(a)
            assertEquals(listOf("1"), store.ids())
        }
    }

    // One thread, two board ids (the board's own and the address-derived one, or a board added again): the deletion of
    // one stops the other, by the thread URL kept with it (2026-12-15: matched by board id and number alone).

    private fun underAnotherBoardId(row: ThreadHistoryEntry) = row.copy(boardId = "may-b-added-again")

    @Test fun aDeletedRowDoesNotComeBackUnderAnotherBoardIdOfItsThreadAlsoAfterARestart() = runBlocking {
        val deleted = entry(1)
        withStore { store ->
            store.setHistory(listOf(deleted, entry(2)))
            store.removeHistoryEntry(deleted)
            store.mergeCopy(underAnotherBoardId(deleted))
            assertEquals(listOf("2"), store.ids())
        }
        withStore { restarted ->
            restarted.mergeCopy(underAnotherBoardId(deleted))
            assertEquals(listOf("2"), restarted.ids())
        }
    }

    @Test fun aRowOnABoardThatIsNotASiteBoardIsNeverTakenForAnotherBoardsRow() = runBlocking {
        val elsewhere = ThreadHistoryEntry("7", "x", "題", "", "x", "https://example.com/x/res/7.htm", lastVisitedEpochMillis = now() - 60_000, replyCount = 1)
        withStore { store ->
            store.setHistory(listOf(elsewhere))
            store.removeHistoryEntry(elsewhere)
            store.mergeCopy(elsewhere)
            assertTrue(store.ids().isEmpty(), "the same key is still the same row")
            // No URL is guessed for it: another board id is another board's thread.
            store.mergeCopy(elsewhere.copy(boardId = "y"))
            assertEquals(listOf("7"), store.ids())
        }
    }

    @Test fun aDeletionKeptBeforeTheThreadUrlWasKeptStillMatchesByItsKeyAndGuessesNoUrl() = runBlocking {
        val deleted = entry(1)
        historyStore("tombstones").tombstonePersistence().also { it.read() }.write(
            PersistedHistoryTombstones(version = 1, entries = listOf(PersistedHistoryTombstone("b::1", now() - 1_000, deleted.lastVisitedEpochMillis, threadUrl = null)))
        )
        withStore { restarted ->
            restarted.mergeCopy(deleted)
            assertTrue(restarted.ids().isEmpty(), "matched by its key")
            restarted.mergeCopy(underAnotherBoardId(deleted))
            assertEquals(listOf("1"), restarted.ids(), "a record without a URL does not guess one")
        }
    }

    @Test fun anOpenAskedBeforeItsThreadWasDeletedUnderAnotherBoardIdDoesNotBringItBack() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            val asked = store.ask(underAnotherBoardId(a))
            store.removeHistoryEntry(a)
            assertEquals(HistoryOpenOutcome.DeletedSince, store.prependOrReplaceHistoryEntry(underAnotherBoardId(a).copy(lastVisitedEpochMillis = now()), asked))
            assertTrue(store.ids().isEmpty())
        }
    }

    @Test fun anImportStartedBeforeTheThreadWasDeletedUnderAnotherBoardIdLeavesItOut() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            val ticket = store.beginHistoryImport()
            try {
                store.removeHistoryEntry(a)
                val merged = store.mergeImportedHistory(listOf(underAnotherBoardId(a)), ticket)
                assertEquals(1, merged.skippedCount)
                assertTrue(store.ids().isEmpty())
            } finally {
                store.endHistoryImport(ticket)
            }
        }
    }

    @Test fun aReopenUnderAnotherBoardIdBringsTheThreadBackAndForgetsBothRecords() = runBlocking {
        val a = entry(1)
        withStore { store ->
            store.setHistory(listOf(a))
            store.removeHistoryEntry(a)
            // としあき(仮) reopens the thread as its own board id says, and the copy comes in under the other one.
            store.forgetHistoryTombstones(listOf(a), store.askHistoryReopen())
            store.mergeCopy(underAnotherBoardId(a))
            assertEquals(listOf("1"), store.ids())
            store.removeHistoryEntry(underAnotherBoardId(a))
        }
        withStore { restarted ->
            // Brought back and deleted again: the later deletion stands, under either board id.
            restarted.mergeCopy(a)
            assertTrue(restarted.ids().isEmpty())
        }
    }

    // Deletions dropped to keep the list short (more than 1,024): what they stopped stays stopped.

    private val manyOthers = (10_000 until 10_000 + 1_101).map { entry(it) }

    @Test fun anOpenAskedBeforeItsRowsDeletionWasDroppedFromMemoryIsRefused() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            val asked = store.ask(a)
            store.removeHistoryEntry(a)
            clockAheadMillis = 11 * 60_000L // past the 10 minutes, so the oldest deletion (a's) may be dropped
            // Exactly as many as the kept record holds: only the memory's trim drops anything (a's deletion).
            store.removeHistoryEntries(manyOthers.take(MAX_PERSISTED_HISTORY_TOMBSTONES))
            assertEquals(HistoryOpenOutcome.DeletedSince, store.prependOrReplaceHistoryEntry(a.copy(lastVisitedEpochMillis = now()), asked))
            assertTrue(store.ids().isEmpty())
            // Nor does an old copy from another mode: the dropped deletion's time is kept as the floor.
            store.mergeCopy(a)
            assertTrue(store.ids().isEmpty())
            // An open asked now is a new request and goes in.
            assertEquals(HistoryOpenOutcome.Saved, store.prependOrReplaceHistoryEntry(a.copy(lastVisitedEpochMillis = now()), store.ask(a)))
        }
    }

    @Test fun aReopenAskedBeforeItsRowsDeletionWasDroppedFromMemoryDoesNotBringItBack() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.setHistory(listOf(a))
            val reopen = store.askHistoryReopen()
            store.removeHistoryEntry(a)
            clockAheadMillis = 11 * 60_000L
            store.removeHistoryEntries(manyOthers)
            store.forgetHistoryTombstones(listOf(a), reopen)
            store.mergeCopy(a)
            assertTrue(store.ids().isEmpty())
        }
    }

    @Test fun aDeletionDroppedFromTheKeptRecordStillStopsAnOldCopyAfterARestart() = runBlocking {
        val a = entry(1)
        withStore { store ->
            store.setHistory(listOf(a))
            store.removeHistoryEntry(a)
            clockAheadMillis = 1_000L // the others are deleted later: a's is the oldest, the one the cap drops
            store.removeHistoryEntries(manyOthers.take(MAX_PERSISTED_HISTORY_TOMBSTONES))
        }
        withStore { restarted ->
            restarted.mergeCopy(a)
            assertTrue(restarted.ids().isEmpty(), "a copy visited before the dropped deletion is not brought back")
            // A thread visited after everything that was dropped is a new visit and comes in.
            restarted.mergeCopy(entry(2, visited = now() + clockAheadMillis + 1_000))
            assertEquals(listOf("2"), restarted.ids())
        }
    }

    // The opens kept for としあき(仮)'s store: applied by whoever listens, whenever it starts, whatever happened before.

    private fun urlOf(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    protected suspend fun AppStateStore.open(row: ThreadHistoryEntry) =
        assertEquals(HistoryOpenOutcome.Saved, prependOrReplaceHistoryEntry(row.copy(lastVisitedEpochMillis = now()), ask(row)))

    /** Applies the kept opens with recording stand-ins for としあき(仮)'s store; the URLs whose deletion it forgot. */
    private suspend fun AppStateStore.applyRecorded(
        forget: suspend (Collection<String>) -> Unit = {},
    ): List<String> {
        val forgot = mutableListOf<String>()
        com.valoser.futacha.shared.state.shareddata.applyOtherModeOpens(this, { urls -> forget(urls); forgot += urls }) { }
        return forgot
    }

    @Test fun opensMadeWithNoOneListeningAreKeptPastARestartAndAppliedOnce() = runBlocking {
        val rows = (1..70).map { entry(it) } // more than the notice queue held
        withStore { store -> rows.forEach { store.open(it) } }
        withStore { restarted ->
            assertEquals(rows.map { urlOf(it.threadId.toInt()) }.toSet(), restarted.applyRecorded().toSet())
            assertEquals(emptyList(), restarted.applyRecorded(), "applied once")
        }
        withStore { again -> assertEquals(emptyList(), again.applyRecorded(), "and the acknowledgement was kept") }
    }

    @Test fun anOpenWhoseApplyFailedIsAppliedByTheNextTry() = runBlocking {
        withStore { store ->
            store.open(entry(1))
            assertFailsWith<IllegalStateException> { store.applyRecorded(forget = { error("test: the other store failed") }) }
        }
        withStore { restarted -> assertEquals(listOf(urlOf(1)), restarted.applyRecorded()) }
    }

    @Test fun aThreadOpenedAgainWhileItsOpenIsAppliedStaysKept() = runBlocking {
        withStore { store ->
            store.open(entry(1))
            store.applyRecorded(forget = { store.open(entry(1)) })
            assertEquals(listOf(urlOf(1)), store.applyRecorded(), "the later open was not acknowledged by the earlier read")
        }
    }

    @Test fun anOpenWhoseRowIsGoneIsDroppedWithoutTouchingTheOtherStore() = runBlocking {
        withStore { store ->
            val a = entry(1)
            store.open(a)
            store.removeHistoryEntry(store.readHistory().single())
            assertEquals(emptyList(), store.applyRecorded())
            assertEquals(emptyList(), store.otherModeOpens().getOrThrow())
        }
    }

    @Test fun theOtherModesAreToldOnlyOfASavedOpen() = runBlocking {
        withStore { store ->
            val told = java.util.concurrent.CopyOnWriteArrayList<String>()
            val listening = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
                store.historyOpens.collect { rows -> rows.mapTo(told) { it.threadId } }
            }
            try {
                val a = entry(1)
                store.setHistory(listOf(a))
                val asked = store.ask(a)
                store.removeHistoryEntry(a)
                val _ = store.prependOrReplaceHistoryEntry(a, asked)
                val blank = a.copy(threadId = " ")
                assertEquals(HistoryOpenOutcome.NotSaved, store.prependOrReplaceHistoryEntry(blank, store.ask(blank)))
                assertTrue(told.isEmpty(), "told of $told")
                val _ = store.openNow(entry(3))
                kotlinx.coroutines.withTimeout(5_000) { while (told.isEmpty()) kotlinx.coroutines.delay(10) }
                // Only the saved open: the refused one before it was never told.
                assertEquals(listOf("3"), told.toList())
            } finally {
                listening.cancel()
            }
        }
    }

}

class HistoryTombstonePersistenceTest : HistoryTombstonePersistenceCases() {
    override fun historyStore(tag: String): AppStateHistoryStore = AppStateHistoryFileStore(files, json, tag)

    @Test fun anUnreadableListOfOpensIsKeptAsideAndNeverWrittenOver() = runBlocking {
        files.writeString("private/history_other_mode_opens.json", "{not json").getOrThrow()
        files.writeString("private/history_other_mode_opens.json.backup", "{not json").getOrThrow()
        withStore { store ->
            store.open(entry(1))
            assertEquals("{not json", files.readString("private/history_other_mode_opens.json.unreadable").getOrThrow())
            assertEquals(listOf("https://may.2chan.net/b/res/1.htm"), store.otherModeOpens().getOrThrow().map { it.threadUrl })
        }
    }

    @Test fun aClearIsKeptAcrossARestartAsItsTimeAlone() = runBlocking {
        val rows = (1..3).map { entry(it) }
        withStore { it.setHistory(rows); it.clearHistory() }
        val kept = AppStateHistoryTombstoneFile(files, json, "read").read()
        assertTrue(kept.clearedAtMillis > 0)
        assertTrue(kept.entries.isEmpty(), "a clear is its time, not a row per entry")
        withStore { restarted ->
            restarted.mergeCopy(*rows.toTypedArray())
            assertTrue(restarted.readHistory().isEmpty())
            // A row visited after the clear is a new visit and comes in.
            restarted.mergeCopy(entry(9, visited = now() + 1_000))
            assertEquals(listOf("9"), restarted.readHistory().map { it.threadId })
        }
    }

    /** A damaged or cut-short file reads its backup copy, so a clear is not lost with it. */
    @Test fun aDamagedFileReadsTheBackupCopy() = runBlocking {
        withStore { it.setHistory((1..3).map { n -> entry(n) }); it.clearHistory() }
        val written = AppStateHistoryTombstoneFile(files, json, "read").read()
        assertTrue(written.clearedAtMillis > 0)
        for (damaged in listOf("""{"clearedAtMillis":""", "", "[]")) {
            files.writeString("private/history_tombstones.json", damaged).getOrThrow()
            assertEquals(written, AppStateHistoryTombstoneFile(files, json, "read").read(), "main file: $damaged")
        }
    }

    /** A file of version 1 (no thread URLs) is read as it is; the next write is version 2 and keeps the new URLs. */
    @Test fun aVersionOneFileIsReadAndTheNextWriteKeepsEachThreadUrl() = runBlocking {
        val t = now() - 1_000
        files.writeString(
            "private/history_tombstones.json",
            """{"version":1,"clearedAtMillis":0,"entries":[{"key":"b::1","atMillis":$t,"lastVisitedEpochMillis":5}]}"""
        ).getOrThrow()
        withStore { store ->
            store.mergeCopy(entry(1))
            assertTrue(store.ids().isEmpty())
            store.setHistory(listOf(entry(2)))
            store.removeHistoryEntry(entry(2))
        }
        val kept = AppStateHistoryTombstoneFile(files, json, "read").read()
        assertEquals(PERSISTED_HISTORY_TOMBSTONES_VERSION, kept.version)
        assertEquals(
            mapOf("b::1" to null, "b::2" to "https://may.2chan.net/b/res/2.htm"),
            kept.entries.associate { it.key to it.threadUrl }
        )
    }

    /** Neither copy readable: the next save keeps the damaged file aside instead of writing over the deletions it held. */
    @Test fun anUnreadableRecordIsKeptAsideBeforeItIsWrittenOver() = runBlocking {
        files.writeString("private/history_tombstones.json", "damaged").getOrThrow()
        files.writeString("private/history_tombstones.json.backup", "damaged too").getOrThrow()
        withStore { it.setHistory(listOf(entry(1), entry(2))); it.removeHistoryEntry(entry(1)) }
        assertEquals("damaged", files.readString("private/history_tombstones.json.unreadable").getOrThrow())
        assertTrue(AppStateHistoryTombstoneFile(files, json, "read").read().entries.isNotEmpty())
    }

    /** A read that fails is not read as no deletions (the move to the tables then took that as the truth). */
    @Test fun aFailedReadIsNotReadAsNoDeletions() = runBlocking {
        withStore { it.setHistory(listOf(entry(1), entry(2))); it.removeHistoryEntry(entry(1)) }
        val flaky = object : com.valoser.futacha.shared.util.FileSystem by files {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
                Result.failure(java.io.IOException("storage busy"))
        }
        assertTrue(runCatching { AppStateHistoryTombstoneFile(flaky, json, "read").read() }.isFailure)
        assertTrue(runCatching { AppStateHistoryTombstoneFile(flaky, json, "read").readOtherModeOpens() }.isFailure)
        assertEquals(listOf("b::1"), AppStateHistoryTombstoneFile(files, json, "read").read().entries.map { it.key })
    }

    /** Both copies damaged: the deletions they held are gone, so the floor is now: no copy visited before comes back. */
    @Test fun bothCopiesDamagedStartTheFloorAtNow() = runBlocking {
        files.writeString("private/history_tombstones.json", "damaged").getOrThrow()
        files.writeString("private/history_tombstones.json.backup", "damaged too").getOrThrow()
        val before = now()
        val read = AppStateHistoryTombstoneFile(files, json, "read").read()
        assertTrue(read.droppedBeforeMillis >= before, "${read.droppedBeforeMillis} < $before")
        assertEquals("damaged", files.readString("private/history_tombstones.json.unreadable").getOrThrow())
    }

    /** Every row is checked before any is dropped: blank keys and repeats in front do not push valid ones out. */
    @Test fun aReadKeepsTheNewestValidDeletionsAndRaisesTheFloorForTheRest() {
        val t = now()
        val junk = List(MAX_PERSISTED_HISTORY_TOMBSTONES) { PersistedHistoryTombstone(if (it % 2 == 0) "" else "dup", t, 0) }
        val valid = (1..MAX_PERSISTED_HISTORY_TOMBSTONES + 1).map { PersistedHistoryTombstone("k$it", it.toLong(), 0) }
        val (map, _, floor) = loadHistoryTombstones(PersistedHistoryTombstones(entries = junk + valid), t)
        assertEquals(MAX_PERSISTED_HISTORY_TOMBSTONES, map.size)
        // The newest "dup" takes one place: k1 and k2 go.
        assertTrue("k2" !in map && "k3" in map && "k${MAX_PERSISTED_HISTORY_TOMBSTONES + 1}" in map && "dup" in map)
        assertEquals(2L, floor, "the dropped k1 and k2 still stop their rows")
        val (all, _, none) = loadHistoryTombstones(PersistedHistoryTombstones(entries = valid.take(MAX_PERSISTED_HISTORY_TOMBSTONES)), t)
        assertEquals(MAX_PERSISTED_HISTORY_TOMBSTONES, all.size)
        assertEquals(0L, none, "at the limit nothing is dropped")
    }

    /** What is written is read back: a write over the read limit is trimmed, oldest first, with the floor raised. */
    @Test fun aWriteFitsWhatAReadAccepts() = runBlocking {
        val t = now()
        val long = "x".repeat(MAX_HISTORY_TOMBSTONE_KEY_LENGTH - 8)
        val entries = (1..MAX_PERSISTED_HISTORY_TOMBSTONES).map { PersistedHistoryTombstone("$long${it.toString().padStart(6, '0')}", t - it, 0) }
        val file = AppStateHistoryTombstoneFile(files, json, "write")
        file.read()
        file.write(PersistedHistoryTombstones(entries = entries))
        val read = AppStateHistoryTombstoneFile(files, json, "read").read()
        assertTrue(read.entries.isNotEmpty() && read.entries.size < entries.size, "${read.entries.size}")
        assertEquals(entries.take(read.entries.size).map { it.key }, read.entries.map { it.key }, "the newest are kept")
        assertEquals(t - read.entries.size - 1, read.droppedBeforeMillis, "the newest dropped is the floor")
        val urls = (1..4_096).map { "https://may.2chan.net/b/res/${"9".repeat(250)}$it.htm" }
        file.readOtherModeOpens()
        file.writeOtherModeOpens(PersistedOtherModeOpens(urls = urls))
        val opens = AppStateHistoryTombstoneFile(files, json, "read").readOtherModeOpens().urls
        assertTrue(opens.isNotEmpty() && opens.size < urls.size, "${opens.size}")
        assertEquals(urls.takeLast(opens.size), opens, "the newest opens are kept")
    }

    /** An open made while the kept list could not be read is newer than the list's: it goes after them when it is read. */
    @Test fun anOpenMadeWhileTheListWasUnreadableIsTheNewest() = runBlocking<Unit> {
        val a = "https://may.2chan.net/b/res/1.htm"
        val b = "https://may.2chan.net/b/res/2.htm"
        AppStateHistoryTombstoneFile(files, json, "seed").apply { readOtherModeOpens(); writeOtherModeOpens(PersistedOtherModeOpens(urls = listOf(a, b))) }
        var unreadable = true
        val flaky = object : com.valoser.futacha.shared.util.FileSystem by files {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
                if (unreadable && "other_mode_opens" in path) Result.failure(java.io.IOException("storage busy")) else files.readByteStream(path, block)
        }
        val store = AppStateStore(storage, AppStateHistoryFileStore(flaky, json, "flaky"), historyNowMillis = { now() })
        try {
            store.open(entry(1))
            unreadable = false
            assertEquals(listOf(b, a), store.otherModeOpens().getOrThrow().map { it.threadUrl })
        } finally {
            store.close()
        }
    }

    /** A repeat is a newer open: A, B, A keeps A as the newest, also past the limit. */
    @Test fun aRepeatedOpenKeepsItsLastPlace() {
        assertEquals(listOf("b", "a"), listOf("a", "b", "a").lastOccurrences())
        val urls = listOf("https://may.2chan.net/b/res/1.htm") + (2..MAX_PENDING_OTHER_MODE_OPENS + 1).map { "https://may.2chan.net/b/res/$it.htm" } +
            "https://may.2chan.net/b/res/1.htm"
        val kept = loadOtherModeOpens(PersistedOtherModeOpens(urls = urls))
        assertEquals("https://may.2chan.net/b/res/1.htm", kept.last())
        assertEquals(MAX_PENDING_OTHER_MODE_OPENS, kept.size)
    }

    @Test fun theKeptTombstonesAreCappedNewestFirstAndTiesKeepTheRecentlyRead() {
        val t = now()
        val map = (1..1_100).associate { no ->
            "k$no" to HistoryTombstone(atMillis = if (no <= 1_050) t else t - 10, sequence = no.toLong(), entryLastVisitedEpochMillis = no.toLong(), threadUrl = null)
        }
        val kept = selectPersistedHistoryTombstones(map, clearedAtMillis = 0, droppedBeforeMillis = 0, nowMillis = t)
        assertEquals(MAX_PERSISTED_HISTORY_TOMBSTONES, kept.entries.size)
        assertTrue(kept.entries.all { it.atMillis == t })
        assertEquals("k1050", kept.entries.first().key)
        assertFalse(kept.entries.any { it.key == "k1" || it.key == "k26" }, "the least recently read of the tie go")
        assertEquals(t, kept.droppedBeforeMillis, "what did not fit raises the floor to its newest deletion")
        val oldAt = t - PERSISTED_HISTORY_TOMBSTONE_RETENTION_MILLIS - 1
        val old = selectPersistedHistoryTombstones(mapOf("old" to HistoryTombstone(oldAt, 1, 0L, null)), 0, 0, t)
        assertTrue(old.entries.isEmpty())
        assertEquals(oldAt, old.droppedBeforeMillis, "what is past the 90 days raises it too")
        // What a clear covers raises nothing (the clear's time stops it), and a floor never goes down.
        val cleared = selectPersistedHistoryTombstones(mapOf("c" to HistoryTombstone(t - 5, 1, 0L, null)), clearedAtMillis = t, droppedBeforeMillis = 7, nowMillis = t)
        assertEquals(7, cleared.droppedBeforeMillis)
        val nothingDropped = selectPersistedHistoryTombstones(mapOf("k" to HistoryTombstone(t, 1, 0L, null)), 0, 0, t)
        assertEquals(0, nothingDropped.droppedBeforeMillis)
    }

    @Test fun loadedTombstonesStartAtSequenceZeroAndFutureTimesAreClamped() {
        val t = now()
        val (map, clearedAt, droppedBefore) = loadHistoryTombstones(
            PersistedHistoryTombstones(
                clearedAtMillis = t + 99_999, entries = listOf(PersistedHistoryTombstone("k", t + 99_999, 5)), droppedBeforeMillis = t + 99_999,
            ),
            t
        )
        assertEquals(HistoryTombstone(t, 0L, 5, null), map["k"])
        assertEquals(t, clearedAt)
        assertEquals(t, droppedBefore, "a floor in the future is clamped too, so a clock set back cannot hide rows forever")
    }

    @Test fun theTombstonesSurviveTheManifestBeingRebuilt() = runBlocking {
        val row = entry(1)
        withStore { it.setHistory(listOf(row, entry(2))); it.removeHistoryEntry(row) }
        files.deleteRecursively("private/history_store/manifest.json")
        files.deleteRecursively("private/history_store/manifest.json.backup")
        withStore { restarted ->
            restarted.mergeCopy(row)
            assertFalse(restarted.readHistory().any { it.threadId == "1" })
        }
    }
}
