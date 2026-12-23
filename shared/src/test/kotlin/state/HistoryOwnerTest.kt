package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.classic.mergeCompatibilityHistory
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ui.dismissHistoryEntries
import com.valoser.futacha.shared.ui.dismissHistoryEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The history has one owner that keeps only what it wrote: what one operation could not write never reaches the disk
 * through another, a deletion is told done only when it was, and a deletion stays kept until the rows it hid are gone.
 *
 * Each case below failed on the history before 2026-12-15 (an outside review's experiments, written again here):
 * the cache was replaced while a change was prepared, three locks covered three parts of it, and a read failure was
 * told as a deletion done.
 */
class HistoryOwnerTest {
    private val boards = listOf(BoardSummary("b", "board", "", "https://may.2chan.net/b/", ""))

    private fun row(id: String) = ThreadHistoryEntry(
        id, "b", "title-$id", "", "board", "https://may.2chan.net/b/", lastVisitedEpochMillis = 100, replyCount = 1,
    )

    /** A history store whose reads and writes a test can refuse, pause or count. */
    private class Faults(val backing: AppStateHistoryStore) : AppStateHistoryStore by backing {
        @Volatile var pauseBefore = false
        @Volatile var pauseAfter = false
        val paused = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        @Volatile var holdFirst = false
        @Volatile var rejects = 0
        @Volatile var writes = 0
        @Volatile var unreadable = false
        @Volatile var tombstoneReadFailures = 0
        @Volatile var tombstoneWriteFailures = 0
        /** The write (counted from 1) to refuse; -1: none. */
        @Volatile var refuseAt = -1

        override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) {
            if (holdFirst && writes == 0) { paused.complete(Unit); release.await() }
            if (pauseBefore) { paused.complete(Unit); release.await() }
            check(++writes > rejects && writes != refuseAt) { "test: write refused" }
            backing.persistHistorySnapshot(history)
            if (pauseAfter) { paused.complete(Unit); release.await() }
        }

        override suspend fun readHistorySnapshot(
            clearLegacyHistoryJson: (suspend () -> Unit)?,
            readLegacyHistoryJson: suspend () -> String?,
        ): List<ThreadHistoryEntry> {
            if (unreadable) throw AppStateHistoryUnavailableException()
            return backing.readHistorySnapshot(clearLegacyHistoryJson, readLegacyHistoryJson)
        }

        override fun tombstonePersistence(): AppStateHistoryTombstonePersistence {
            val real = backing.tombstonePersistence()
            return object : AppStateHistoryTombstonePersistence {
                override suspend fun read(): PersistedHistoryTombstones {
                    if (tombstoneReadFailures > 0) { tombstoneReadFailures--; error("test: deletions unreadable") }
                    return real.read()
                }

                override suspend fun write(tombstones: PersistedHistoryTombstones) {
                    if (tombstoneWriteFailures > 0) { tombstoneWriteFailures--; error("test: deletions not kept") }
                    real.write(tombstones)
                }

                override suspend fun readOtherModeOpens() = real.readOtherModeOpens()
                override suspend fun writeOtherModeOpens(opens: PersistedOtherModeOpens) = real.writeOtherModeOpens(opens)
            }
        }
    }

    private class Disk {
        val fs = InMemoryFileSystem()
        fun store(): AppStateHistoryStore = AppStateHistoryFileStore(fs, Json { ignoreUnknownKeys = true }, "test")
        suspend fun rows() = store().readHistorySnapshot { "[]" }.map { it.threadId }
        suspend fun deletions() = store().tombstonePersistence().read().entries.size
    }

    private suspend fun <T> withStore(
        history: AppStateHistoryStore,
        onAllHistoryCleared: (suspend () -> Unit)? = null,
        storage: FakePlatformStateStorage = FakePlatformStateStorage(),
        block: suspend (AppStateStore) -> T,
    ): T {
        val store = AppStateStore(storage, history, onAllHistoryCleared = onAllHistoryCleared)
        try {
            return block(store)
        } finally {
            store.close()
        }
    }

    /**
     * Runs a test's body on a thread of its own and fails it at [limitMillis]: a change stuck at its commit point
     * (which no cancel stops) fails the test instead of hanging the whole run.
     */
    private fun bounded(limitMillis: Long = 60_000, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        var failure: Throwable? = null
        val thread = Thread({ try { runBlocking { block() } } catch (e: Throwable) { failure = e } }, "history-owner-test")
        thread.isDaemon = true
        thread.start()
        thread.join(limitMillis)
        check(!thread.isAlive) { "the test did not end within $limitMillis ms" }
        failure?.let { throw it }
    }

    /** What an old copy of [entry] from another mode brings back, read by a new store (a restart). */
    private suspend fun oldCopyAfterRestart(disk: Disk, entry: ThreadHistoryEntry): List<String> = withStore(disk.store()) { next ->
        next.updateHistory { mergeCompatibilityHistory(it, listOf(checkNotNull(entry.toCompatHistoryEntry())), boards) }
        next.readHistory().map { it.threadId }
    }

    @Test fun aDeleteOfAHistoryThatCannotBeReadIsNotToldDoneAndNothingFollowsIt() = bounded {
        for (kind in listOf("remove", "removeMany", "clear", "dismiss", "dismissMany")) {
            val disk = Disk()
            val a = row("111")
            val storage = FakePlatformStateStorage()
            withStore(disk.store(), storage = storage) { seed ->
                seed.setHistory(listOf(a, row("222")))
                seed.addSelfPostIdentifier("111", "5", "b")
            }
            val faults = Faults(disk.store())
            var cleared = 0
            withStore(faults, onAllHistoryCleared = { cleared++ }, storage = storage) { store ->
                faults.unreadable = true
                val told = when (kind) {
                    "remove" -> store.removeHistoryEntry(a)
                    "removeMany" -> store.removeHistoryEntries(listOf(a))
                    "clear" -> store.clearHistory()
                    "dismiss" -> { dismissHistoryEntry(store, null, entry = a); null }
                    else -> { dismissHistoryEntries(store, null, entries = listOf(a)); null }
                }
                if (told != null) assertFalse(told, "$kind: told done though the history could not be read")
                assertEquals(0, cleared, "$kind: what follows a clear ran")
                assertEquals(1, store.selfPostIdentifiersByThread.first().size, "$kind: the own posts of the row went")
            }
            assertEquals(listOf("111", "222"), disk.rows(), kind)
        }
    }

    @Test fun aDeletionThatCannotBeKeptLeavesItsRowsAndIsNotToldDone() = bounded {
        // Before: a failed write of the deletions was logged and the rows went: an old copy from another mode came back
        // after the next start, and the removal was told done.
        for (kind in listOf("remove", "removeMany", "clear")) {
            val disk = Disk()
            val faults = Faults(disk.store())
            withStore(faults) { store ->
                store.setHistory(listOf(row("111"), row("222")))
                faults.tombstoneWriteFailures = 1
                val told = when (kind) {
                    "remove" -> store.removeHistoryEntry(row("111"))
                    "removeMany" -> store.removeHistoryEntries(listOf(row("111")))
                    else -> store.clearHistory()
                }
                assertFalse(told, "$kind: told done though its deletion was not kept")
                assertNotNull(store.lastStorageError.value, kind)
            }
            assertEquals(listOf("111", "222"), disk.rows(), kind)
            assertEquals(0, disk.deletions(), kind)
        }
    }

    @Test fun aChangeWhoseRunTookAnothersIsMadeWithNoFurtherChange() = bounded {
        // A scroll save is asked and its run not added yet; a removal is asked and its run takes the scroll save first.
        // The scroll save is then given up, so no run of its own ever comes: the removal's run makes the removal too.
        val disk = Disk()
        val faults = Faults(disk.store())
        withStore(faults) { store ->
            store.setHistory(listOf(row("1"), row("2")))
            coroutineScope {
                val asked = CompletableDeferred<Unit>()
                store.historyOperations.betweenAskAndRunForTest = {
                    store.historyOperations.betweenAskAndRunForTest = null
                    asked.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
                val scroll = launch {
                    val _ = store.historyOperations.persistHistoryScrollPosition(AppStateHistoryScrollUpdateRequest(
                        threadId = "1", index = 5, offset = 0, boardId = "b", title = "title-1", titleImageUrl = "", boardName = "board",
                        boardUrl = "https://may.2chan.net/b/", replyCount = 1, forcePersist = true))
                }
                withTimeout(5_000) { asked.await() }
                faults.pauseBefore = true
                val removal = async { store.removeHistoryEntry(row("2")) }
                withTimeout(5_000) { faults.paused.await() }
                scroll.cancel()
                delay(100)
                faults.pauseBefore = false
                faults.release.complete(Unit)
                assertTrue(withTimeout(10_000) { removal.await() }, "the removal")
            }
        }
        assertEquals(listOf("1"), disk.rows())
    }

    @Test fun changesThatWaitTogetherAreWrittenOnceAndAllOrNone() = bounded {
        // As before 2026-12-15, changes that wait behind a write are written together; a removal between them runs alone
        // and in its place, and a refused write refuses every change it held. Since 2026-12-21 a change whose caller was
        // cancelled while it waited is written all the same (the owners finish what they were asked for: a screen that
        // left no longer drops the change it made); before, it was dropped.
        for (refuseTheGroup in listOf(false, true)) {
            val disk = Disk()
            val faults = Faults(disk.store())
            withStore(faults) { store ->
                store.setHistory((1..6).map { row("$it") })
                faults.writes = 0
                faults.holdFirst = true
                faults.refuseAt = if (refuseTheGroup) 2 else -1
                coroutineScope {
                    val first = launch { store.upsertHistoryEntry(row("1").copy(replyCount = 9)) }
                    withTimeout(5_000) { faults.paused.await() }
                    val group = (2..3).map { i -> launch { store.upsertHistoryEntry(row("$i").copy(replyCount = 9)) } }
                    delay(100)
                    val removal = async { store.removeHistoryEntry(row("3")) }
                    delay(100)
                    val after = listOf(4, 6).map { i -> launch { store.upsertHistoryEntry(row("$i").copy(replyCount = 9)) } }
                    val cancelled = launch { store.upsertHistoryEntry(row("5").copy(replyCount = 7)) }
                    delay(100)
                    cancelled.cancel()
                    faults.release.complete(Unit)
                    (listOf(first) + group + after + cancelled).forEach { it.join() }
                    assertTrue(removal.await(), "the removal waiting between the groups")
                }
                assertEquals(4, faults.writes, "held write, first group, removal, second group")
            }
            val expected = listOf("1" to 9, "2" to if (refuseTheGroup) 1 else 9, "4" to 9, "5" to 7, "6" to 9)
            assertEquals(expected, disk.store().readHistorySnapshot { "[]" }.map { it.threadId to it.replyCount }, "refused=$refuseTheGroup")
        }
    }

    @Test fun anOpenStoppedBeforeItsWriteLeavesNothingTheNextWriteTakesUp() = bounded {
        // Before: the open replaced the cache while it was prepared, so a cancel before its write (while another write
        // held the disk) left 111 for the next write, of anything, to put on disk. Since 2026-12-21 an open whose caller
        // goes while it waits is written in its turn, as asked (the owners finish what they were asked for), and a
        // refused one is still left out of the cache and of every later write. A cancel after the write keeps 111.
        for ((mode, expected) in listOf(
            "cancelBefore" to listOf("333", "111", "222"),
            "cancelAfter" to listOf("333", "111", "222"),
            "refused" to listOf("333", "222"),
            "saved" to listOf("333", "111", "222"),
        )) {
            val disk = Disk()
            val faults = Faults(disk.store())
            withStore(faults) { store ->
                store.setHistory(listOf(row("222")))
                faults.writes = 0
                faults.holdFirst = mode == "cancelBefore"
                faults.pauseAfter = mode == "cancelAfter"
                faults.rejects = if (mode == "refused") 1 else 0
                val a = row("111")
                coroutineScope {
                    // Another change holds the disk: the open waits for it, and is cancelled while it waits.
                    val blocker = if (faults.holdFirst) launch { store.upsertHistoryEntry(row("222").copy(title = "new")) } else null
                    if (blocker != null) withTimeout(5_000) { faults.paused.await() }
                    val write = async { store.prependOrReplaceHistoryEntry(a, store.askHistoryOpen(a.threadId, a.boardId, a.boardUrl)) }
                    if (blocker != null || faults.pauseAfter) {
                        if (blocker != null) delay(200) else withTimeout(5_000) { faults.paused.await() }
                        write.cancel() // its caller goes; the open itself waits for its turn
                        faults.release.complete(Unit)
                        blocker?.join()
                        write.join()
                        faults.holdFirst = false
                        faults.pauseAfter = false
                    } else {
                        val _ = write.await()
                    }
                }
                val c = row("333")
                assertEquals(HistoryOpenOutcome.Saved, store.prependOrReplaceHistoryEntry(c, store.askHistoryOpen(c.threadId, c.boardId, c.boardUrl)))
            }
            assertEquals(expected, disk.rows(), mode)
        }
    }

    @Test fun anOpenWhoseWriteWasRefusedIsNotWrittenByAnUpdateMadeMeanwhile() = bounded {
        val disk = Disk()
        val faults = Faults(disk.store())
        val a = row("111")
        val b = row("222")
        withStore(faults) { store ->
            store.setHistory(listOf(b))
            faults.writes = 0
            faults.rejects = 1
            faults.holdFirst = true
            coroutineScope {
                val open = async { store.prependOrReplaceHistoryEntry(a, store.askHistoryOpen(a.threadId, a.boardId, a.boardUrl)) }
                withTimeout(5_000) { faults.paused.await() }
                val update = async { store.mergeHistoryEntries(listOf(b.copy(replyCount = 7))) }
                // The update asked while the open's write was held (before: it was prepared on the open's list then).
                delay(300)
                faults.release.complete(Unit)
                assertEquals(HistoryOpenOutcome.NotSaved, open.await())
                update.await()
            }
        }
        val rows = disk.store().readHistorySnapshot { "[]" }.map { it.threadId to it.replyCount }
        assertEquals(listOf("222" to 7), rows, "the refused open was written, or the update was lost")
    }

    @Test fun rowsBroughtInWhoseWriteWasRefusedKeepTheirDeletion() = bounded {
        for (kind in listOf("import", "archive")) {
            val disk = Disk()
            val a = row("111")
            val faults = Faults(disk.store())
            withStore(faults) { store ->
                store.setHistory(listOf(a, row("222")))
                assertTrue(store.removeHistoryEntry(a))
                faults.writes = 0
                faults.rejects = 2
                runCatching {
                    when (kind) {
                        "import" -> store.importHistoryEntries(listOf(a))
                        else -> store.mergeImportedHistory(listOf(a), store.beginHistoryImport())
                    }
                }
            }
            assertEquals(listOf("222"), disk.rows(), kind)
            assertEquals(1, disk.deletions(), "$kind: the deletion was forgotten though the row was not written")
            assertEquals(listOf("222"), oldCopyAfterRestart(disk, a), "$kind: an old copy brought the row back")
        }
    }

    @Test fun anArchiveImportTellsWhatItWroteAndOnlyThat() = bounded {
        for ((kind, expectSuccess, expectTold) in listOf(
            Triple("normal", true, listOf("111")),
            Triple("once", true, listOf("111")),
            Triple("twice", false, emptyList()),
            Triple("read", false, emptyList()),
        )) {
            val disk = Disk()
            val a = row("111")
            val archive = withStore(disk.store()) { seed ->
                seed.setHistory(listOf(a, row("222")))
                assertTrue(seed.removeHistoryEntry(a))
                exportAppHistoryArchive(seed, disk.fs, emptyList(), "test", 1_000L, selectedEntries = listOf(a)).getOrThrow()
            }
            val faults = Faults(disk.store())
            val told = mutableListOf<String>()
            val success = withStore(faults) { store ->
                coroutineScope {
                    val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                        store.historyOpens.collect { rows -> told.addAll(rows.map { it.threadId }) }
                    }
                    faults.unreadable = kind == "read"
                    faults.rejects = when (kind) { "once" -> 1; "twice" -> 2; else -> 0 }
                    val repository = SavedThreadRepository(disk.fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
                    val result = importAppHistoryArchive(store, disk.fs, repository, archive.archiveDirectory)
                    yield()
                    collector.cancelAndJoin()
                    result.isSuccess
                }
            }
            assertEquals(expectSuccess, success, "$kind: the answer does not match what was written")
            assertEquals(expectTold, told, "$kind: told of rows not written")
            val written = "111" in disk.rows()
            assertEquals(expectSuccess, written, "$kind: written ${disk.rows()}")
            if (!written) assertEquals(listOf("222"), oldCopyAfterRestart(disk, a), "$kind: an old copy brought the row back")
        }
    }

    @Test fun deletionsThatCouldNotBeReadAreNeverWrittenOver() = bounded {
        val disk = Disk()
        val a = row("111")
        val b = row("222")
        withStore(disk.store()) { seed ->
            seed.setHistory(listOf(a, b))
            assertTrue(seed.removeHistoryEntry(a))
        }
        assertEquals(1, disk.deletions())
        val faults = Faults(disk.store())
        faults.tombstoneReadFailures = 1
        withStore(faults) { store ->
            // Refused while the deletions cannot be read (a deletion written then would replace the kept ones), or
            // done once they could: either way the deletion of 111 is still kept after.
            val _ = store.removeHistoryEntry(b)
            val _ = store.removeHistoryEntry(b)
        }
        assertEquals(2, disk.deletions(), "a deletion kept before was written over")
        assertEquals(emptyList(), oldCopyAfterRestart(disk, a), "the old copy of a deleted row came back")
    }

    @Test fun aSeededHistoryForgetsEveryDeletionOfItsRows() = bounded {
        val disk = Disk()
        val a = row("111")
        val b = row("222")
        withStore(disk.store()) { store ->
            store.setHistory(listOf(a, b))
            assertTrue(store.removeHistoryEntry(a))
            assertTrue(store.removeHistoryEntry(b))
            store.setHistory(listOf(a, b))
        }
        assertEquals(0, disk.deletions())
    }

    @Test fun aReopenAskedOnceOpensOnlyTheRowsItWasFirstUsedFor() = bounded {
        val disk = Disk()
        withStore(disk.store()) { store ->
            val request = store.askHistoryReopen()
            assertEquals(HistoryOpenOutcome.Saved, store.prependOrReplaceHistoryEntry(row("111"), request))
            assertEquals(HistoryOpenOutcome.Saved, store.prependOrReplaceHistoryEntry(row("111"), request), "the same row again")
            assertEquals(HistoryOpenOutcome.OtherThread, store.prependOrReplaceHistoryEntry(row("222"), request))
        }
        assertEquals(listOf("111"), disk.rows())
    }

    @Test fun aLiftForRowsAnotherModeWillWriteDoesNotOutliveTheProcessWithoutThem() = bounded {
        // としあき(仮) asks to forget a deletion, then writes the visit in its own store. When that write never comes
        // (refused, cancelled, killed), the deletion is still kept on disk: an old copy cannot come back after.
        val disk = Disk()
        val a = row("111")
        withStore(disk.store()) { store ->
            store.setHistory(listOf(a, row("222")))
            assertTrue(store.removeHistoryEntry(a))
            store.forgetHistoryTombstones(listOf(a), store.askHistoryReopen())
        }
        assertEquals(1, disk.deletions(), "the lift was kept before the row was")
        assertEquals(listOf("222"), oldCopyAfterRestart(disk, a))
    }

    @Test fun aLiftForRowsAnotherModeWritesLetsThatRowComeIn() = bounded {
        // The same lift followed by the row (as としあき(仮)'s visit reaches the shared history copy) brings it in.
        val disk = Disk()
        val a = row("111")
        withStore(disk.store()) { store ->
            store.setHistory(listOf(a, row("222")))
            assertTrue(store.removeHistoryEntry(a))
            store.forgetHistoryTombstones(listOf(a), store.askHistoryReopen())
            store.updateHistory { mergeCompatibilityHistory(it, listOf(checkNotNull(a.toCompatHistoryEntry())), boards) }
            assertTrue("111" in store.readHistory().map { it.threadId })
        }
        assertEquals(0, disk.deletions())
    }
}
