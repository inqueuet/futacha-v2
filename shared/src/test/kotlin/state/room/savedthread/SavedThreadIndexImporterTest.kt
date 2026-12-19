package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseSavedThreadTables
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.history.HistorySourceMover
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S2 (design part 2, 1-3 steps 5-7, 4-4 and 4-6): the auto-save index's import - the rows in index.json's order with
 * every field, totalSize and lastUpdated, what today's reader drops kept in saved_thread_skipped, the backup when
 * index.json cannot be read, both unreadable stopping the import, the comparison inside the transaction (a difference
 * rolls everything back), the failure count and its limit, the kill points, and 20,000 entries written by today's
 * writer.
 */
@RunWith(RobolectricTestRunner::class)
class SavedThreadIndexImporterTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val database = HistoryTestDatabase("saved-thread-import-test.db")
    private val tables = FutachaDatabaseSavedThreadTables(database.opened.database)
    private val files = InMemoryFileSystem()
    private val moved = mutableListOf<String>()
    private val index = "$AUTO_SAVE_DIRECTORY/index.json"

    @AfterTest fun close() = database.close()

    /** Today's repository on index.json (nothing routes it to the tables here). */
    private fun repository() = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)

    private fun thread(no: Int, savedAt: Long = 1_000L + no) = SavedThread(
        threadId = no.toString(), boardId = "b", boardName = "虹裏", title = "題$no", storageId = "b__$no",
        thumbnailPath = "b__$no/thumb.jpg", savedAt = savedAt, postCount = no, imageCount = 2, videoCount = 1,
        totalSize = 100L + no, status = SaveStatus.PARTIAL, incompleteMediaCount = 1, isHtmlMissing = no % 2 == 0,
        autoSaveContinuationStalledAtMillis = 7L * no, mediaSize = 90L, mediaEvicted = no % 3 == 0,
    )

    /** A mover that takes the index files out, as the real one moves them aside. */
    private val mover = object : HistorySourceMover {
        override suspend fun moveAside(creationNumber: String) {
            val number = creationNumber
            moved += number
            runBlocking {
                files.delete(index)
                files.delete("$index.backup")
            }
        }
    }

    private fun importer(checkpoint: (SavedThreadIndexImporter.Point) -> Unit = {}) =
        SavedThreadIndexImporter(tables, repository(), mover, nowMillis = { 42L }, checkpoint = checkpoint)

    private fun tableIndex() = offMain {
        SavedThreadIndex(
            threads = tables.dao.rows().map { it.toSavedThread() },
            totalSize = tables.dao.meta(SavedThreadTables.META_TOTAL_SIZE)!!.toLong(),
            lastUpdated = tables.dao.meta(SavedThreadTables.META_LAST_UPDATED)!!.toLong(),
        )
    }
    private fun rowCount() = offMain { tables.dao.rowCount() }
    private fun mark() = offMain { tables.importMark(SavedThreadTables.SOURCE) }
    private fun failures() = offMain { tables.dao.meta(SavedThreadTables.META_IMPORT_FAILURES) }
    private fun skipped() = offMain { tables.dao.skipped(SavedThreadTables.SOURCE) }
    private suspend fun sourceThere() = files.exists(index)

    /** index.json as today's writer leaves it. */
    private suspend fun seed(vararg threads: SavedThread) {
        val repository = repository()
        threads.forEach { repository.addThreadToIndex(it, startedAtMillis = Long.MAX_VALUE).getOrThrow() }
    }

    private suspend fun writeIndex(path: String, value: SavedThreadIndex) {
        files.writeString(path, json.encodeToString(SavedThreadIndex.serializer(), value)).getOrThrow()
    }

    @Test fun theRowsComeInIndexJsonsOrderWithEveryFieldAndTheFilesGoAside() = runBlocking {
        seed(thread(1), thread(2), thread(3))
        val expected = repository().loadIndex()
        assertEquals(SavedThreadIndexImporter.Outcome.Imported(rows = 3, skipped = 0), importer().run())
        assertEquals(expected, tableIndex())
        assertNotNull(mark())
        assertEquals(1, moved.size)
        assertTrue(!sourceThere())
    }

    @Test fun whatTheReaderDropsIsKeptInSavedThreadSkipped() = runBlocking {
        val invalid = thread(2).copy(totalSize = -1L)
        val olderTwin = thread(3, savedAt = 10L)
        val newerTwin = thread(3, savedAt = 5_000L).copy(title = "新しい方")
        writeIndex(index, SavedThreadIndex(listOf(thread(1), invalid, olderTwin, newerTwin, thread(4)), totalSize = 999L, lastUpdated = 77L))
        val expected = repository().readIndexFilesForImport()
        assertEquals(SavedThreadIndexImporter.Outcome.Imported(rows = 3, skipped = 2), importer().run())
        // A repaired read stamps lastUpdated with the time of the read; the rest is what the reader returned.
        val imported = tableIndex()
        assertEquals(expected.threads, imported.threads)
        assertEquals(expected.totalSize, imported.totalSize)
        assertTrue(imported.lastUpdated >= expected.lastUpdated)
        assertEquals(
            listOf("index.json#1" to SavedThreadIndexImporter.REASON_INVALID, "index.json#2" to SavedThreadIndexImporter.REASON_DUPLICATE),
            skipped().map { it.name.substringAfterLast('/') to it.reason },
        )
        val raw = offMain { tables.dao.skippedRawPart(SavedThreadTables.SOURCE, skipped()[0].name, 0, Int.MAX_VALUE) }
        assertEquals(invalid, json.decodeFromString(SavedThread.serializer(), raw!!.decodeToString()), "the dropped entry is kept as it was")
    }

    @Test fun theBackupComesInWhenIndexJsonCannotBeRead() = runBlocking {
        writeIndex("$index.backup", SavedThreadIndex(listOf(thread(1), thread(2)), totalSize = 203L, lastUpdated = 9L))
        files.writeString(index, "{broken").getOrThrow()
        val expected = repository().readIndexFilesForImport()
        assertEquals(listOf(thread(1), thread(2)), expected.threads)
        assertIs<SavedThreadIndexImporter.Outcome.Imported>(importer().run())
        assertEquals(expected, tableIndex())
        assertTrue(!files.exists("$index.backup"), "the backup goes aside with index.json")
    }

    @Test fun bothFilesUnreadableStopTheImportAndCountIt() = runBlocking {
        files.writeString(index, "{broken").getOrThrow()
        files.writeString("$index.backup", "{broken too").getOrThrow()
        val outcome = importer().run()
        assertIs<SavedThreadIndexImporter.Outcome.Failed>(outcome)
        assertEquals(1, outcome.failures)
        assertNull(mark())
        assertEquals(0, rowCount())
        assertEquals("1", failures())
        assertTrue(sourceThere() && moved.isEmpty(), "nothing moves while the index stays on its file")
    }

    @Test fun aDifferenceInTheComparisonRollsEverythingBack() = runBlocking {
        seed(thread(1), thread(2))
        val outcome = importer {
            if (it == SavedThreadIndexImporter.Point.INSIDE_IMPORT) {
                val first = tables.dao.rows().first()
                tables.dao.updateRows(listOf(first.copy(title = "書き換え")))
            }
        }.run()
        assertIs<SavedThreadIndexImporter.Outcome.Failed>(outcome)
        assertNull(mark())
        assertEquals(0, rowCount())
        assertEquals(emptyList(), skipped())
        assertTrue(sourceThere())
        assertEquals(SavedThreadIndexImporter.Outcome.Imported(rows = 2, skipped = 0), importer().run())
        assertNull(failures(), "a successful import clears the count")
    }

    @Test fun theOrderIsPartOfTheComparison() = runBlocking {
        seed(thread(1), thread(2), thread(3))
        val outcome = importer {
            if (it == SavedThreadIndexImporter.Point.INSIDE_IMPORT) {
                val rows = tables.dao.rows()
                tables.dao.setSortKey(rows.first().resolvedStorageId, rows.last().sortKey + 1)
            }
        }.run()
        assertIs<SavedThreadIndexImporter.Outcome.Failed>(outcome)
        assertEquals(0, rowCount())
    }

    @Test fun killedInsideTheImportNothingIsWrittenAndTheNextStartImports() = runBlocking {
        seed(thread(1), thread(2), thread(3))
        assertFailsWith<CheckpointStop> {
            importer { if (it == SavedThreadIndexImporter.Point.INSIDE_IMPORT) throw CheckpointStop("killed") }.run()
        }
        assertNull(mark())
        assertEquals(0, rowCount())
        assertNull(failures(), "a killed process counts nothing")
        assertTrue(sourceThere())
        val expected = repository().loadIndex()
        assertEquals(SavedThreadIndexImporter.Outcome.Imported(rows = 3, skipped = 0), importer().run())
        assertEquals(expected, tableIndex())
    }

    @Test fun killedAfterTheImportTheTablesAreUsedAndTheFilesGoAsideNextTime() = runBlocking {
        seed(thread(1), thread(2), thread(3))
        val expected = repository().loadIndex()
        assertFailsWith<CheckpointStop> {
            importer { if (it == SavedThreadIndexImporter.Point.IMPORTED) throw CheckpointStop("killed") }.run()
        }
        assertNotNull(mark())
        assertTrue(sourceThere() && moved.isEmpty())
        assertIs<SavedThreadIndexImporter.Outcome.AlreadyImported>(importer().run())
        assertTrue(!sourceThere() && moved.size == 1)
        assertEquals(expected, tableIndex())
    }

    @Test fun killedAfterTheFilesWentAsideTheNextStartFindsItDone() = runBlocking {
        seed(thread(1), thread(2), thread(3))
        val expected = repository().loadIndex()
        assertFailsWith<CheckpointStop> {
            importer { if (it == SavedThreadIndexImporter.Point.MOVED_ASIDE) throw CheckpointStop("killed") }.run()
        }
        assertNotNull(mark())
        assertTrue(!sourceThere())
        assertIs<SavedThreadIndexImporter.Outcome.AlreadyImported>(importer().run())
        assertEquals(expected, tableIndex())
    }

    @Test fun tenFailuresStopTheAutomaticTries() = runBlocking {
        files.writeString(index, "{broken").getOrThrow()
        files.writeString("$index.backup", "{broken").getOrThrow()
        repeat(SavedThreadIndexImporter.MAX_FAILURES) { assertIs<SavedThreadIndexImporter.Outcome.Failed>(importer().run()) }
        assertEquals(SavedThreadIndexImporter.Outcome.GaveUp(SavedThreadIndexImporter.MAX_FAILURES), importer().run())
        writeIndex(index, SavedThreadIndex(listOf(thread(1)), totalSize = 101L, lastUpdated = 1L))
        assertIs<SavedThreadIndexImporter.Outcome.GaveUp>(importer().run(), "a readable file alone does not start it again")
        offMain { tables.inTransaction { tables.dao.deleteMeta(SavedThreadTables.META_IMPORT_FAILURES) } }
        assertIs<SavedThreadIndexImporter.Outcome.Imported>(importer().run(), "もう一度試す resets the count")
        Unit
    }

    @Test fun nothingToImportStillMarksTheSource() = runBlocking {
        assertEquals(SavedThreadIndexImporter.Outcome.Imported(rows = 0, skipped = 0), importer().run())
        assertNotNull(mark())
        assertEquals(0, rowCount())
    }

    @Test fun twentyThousandEntriesWrittenByTodaysWriterComeInAlike() = runBlocking {
        // Today's writer (SavedThreadIndex's serializer, as saveSavedThreadIndexUnlocked writes it) at the entry cap.
        val threads = (1..20_000).map { no -> thread(no, savedAt = 2_000_000L - no) }
        writeIndex(index, SavedThreadIndex(threads, totalSize = threads.sumOf { it.totalSize }, lastUpdated = 5L))
        val expected = repository().loadIndex()
        assertEquals(20_000, expected.threads.size)
        val started = System.nanoTime()
        assertEquals(SavedThreadIndexImporter.Outcome.Imported(rows = 20_000, skipped = 0), importer().run())
        println("12-S2 import of 20,000 entries (JVM, Robolectric): ${(System.nanoTime() - started) / 1_000_000} ms")
        assertEquals(expected, tableIndex())
    }
}
