package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.AppStateHistoryTombstoneFile
import com.valoser.futacha.shared.state.PersistedHistoryTombstone
import com.valoser.futacha.shared.state.PersistedHistoryTombstones
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import com.valoser.futacha.shared.util.FileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S3 (design part 2, 1-3 steps 5-7, 3-3 and 3-5): the history's import - the rows in the manifest's order with every
 * field, the deletions, what the reader dropped kept in history_skipped, the mark in the same transaction, the
 * comparison inside it (a difference rolls everything back), an entry that cannot be read now stopping the import,
 * the failure count and its limit, the old history_json, and the kill points inside the import, after it and after the
 * files were moved aside.
 */
@RunWith(RobolectricTestRunner::class)
class HistorySourceImporterTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val database = HistoryTestDatabase("history-import-test.db")
    private val files = FlakyReadFileSystem()
    private var legacy: String? = "[]"
    private val moved = mutableListOf<String>()

    @AfterTest fun close() = database.close()

    /** An entry file that is there but cannot be read for a while (a provider hiccup). */
    private class FlakyReadFileSystem(val delegate: InMemoryFileSystem = InMemoryFileSystem()) : FileSystem by delegate {
        var unreadablePath: String? = null
        override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
            if (path == unreadablePath) Result.failure(IllegalStateException("provider unavailable")) else delegate.readByteStream(path, block)
        /** Writes under this folder fail (a full disk). */
        var unwritableUnder: String? = null
        private fun refused(path: String) = unwritableUnder?.let { path.contains(it) } == true
        override suspend fun writeString(path: String, content: String): Result<Unit> =
            if (refused(path)) Result.failure(IllegalStateException("no space")) else delegate.writeString(path, content)
        override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
            if (refused(path)) Result.failure(IllegalStateException("no space")) else delegate.writeBytes(path, bytes)
    }

    private fun entry(no: Int, visited: Long = 1_000L + no) = ThreadHistoryEntry(
        no.toString(), "b", "題$no", "", "may", "https://may.2chan.net/b/res/$no.htm",
        lastVisitedEpochMillis = visited, replyCount = no, lastReadItemIndex = no * 2, lastReadPostId = "p$no",
    )

    /** The file of deletions as an old build left it: written, as every write is, after it was read. */
    private suspend fun seedFile() = AppStateHistoryTombstoneFile(files, json, "seed").also { it.read(); it.readOtherModeOpens() }

    /** The files store as an old build left it. */
    private suspend fun seed(history: List<ThreadHistoryEntry>, tombstones: PersistedHistoryTombstones? = null) {
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(history)
        tombstones?.let { seedFile().write(it) }
    }

    private suspend fun entryPaths(): List<String> =
        files.delegate.listFiles("private/history_store/entries").map { "private/history_store/entries/$it" }

    /** A mover that takes the files out of the in-memory file system, as the real one moves them aside. */
    private val mover = object : HistorySourceMover {
        override suspend fun moveAside(creationNumber: String) {
            val number = creationNumber
            moved += number
            runBlocking {
                files.delegate.deleteRecursively("private/history_store")
                files.delegate.delete("private/history_tombstones.json")
                files.delegate.delete("private/history_tombstones.json.backup")
                files.delegate.delete("private/history_other_mode_opens.json")
                files.delegate.delete("private/history_other_mode_opens.json.backup")
            }
        }
    }

    private fun importer(checkpoint: (HistorySourceImporter.Point) -> Unit = {}) = HistorySourceImporter(
        tables = database.tables,
        fileStore = AppStateHistoryFileStore(files, json, "import"),
        json = json,
        readLegacyHistoryJson = { legacy },
        clearLegacyHistoryJson = { legacy = "[]" },
        mover = mover,
        nowMillis = { 42L },
        checkpoint = checkpoint,
    )

    private fun tableRows() = offMain { database.tables.dao.entries() }
    private fun tableHistory() = tableRows().map { it.toThreadHistoryEntry(json) }
    private fun mark() = offMain { database.tables.importMark(HistoryTables.SOURCE) }
    private fun failures() = offMain { database.tables.dao.meta(HistoryTables.META_IMPORT_FAILURES) }
    private suspend fun sourceThere() = files.delegate.exists("private/history_store/manifest.json")

    private val deletions = PersistedHistoryTombstones(
        clearedAtMillis = 500L,
        entries = listOf(PersistedHistoryTombstone("b|90", 900L, 10L), PersistedHistoryTombstone("b|91", 800L, 20L)),
    )

    @Test fun theRowsComeInTheManifestsOrderWithTheDeletionsAndTheFilesGoAside() = runBlocking {
        val history = listOf(entry(3), entry(1), entry(2).copy(hasAutoSave = true, title = "改"))
        seed(history, deletions)
        val opens = com.valoser.futacha.shared.state.PersistedOtherModeOpens(urls = listOf("https://may.2chan.net/b/res/3.htm"))
        seedFile().writeOtherModeOpens(opens)
        legacy = json.encodeToString(ListSerializer(ThreadHistoryEntry.serializer()), listOf(entry(9)))
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 3, skipped = 0), importer().run())
        assertEquals(opens, RoomHistoryTombstones(database.tables).readOtherModeOpens(), "the opens kept for the other mode move too")
        assertTrue(!files.delegate.exists("private/history_other_mode_opens.json"), "and their file goes aside")
        assertEquals(history, tableHistory())
        assertEquals(listOf(0L, 1L, 2L), tableRows().map { it.sortKey })
        assertEquals(listOf("b::3", "b::1", "b::2"), tableRows().map { it.identity })
        assertEquals(deletions, RoomHistoryTombstones(database.tables).read())
        assertEquals(42L, mark())
        assertEquals(listOf(offMain { database.tables.creationNumber() }), moved)
        assertTrue(!sourceThere(), "the files were moved aside")
        assertEquals("[]", legacy)
        assertIs<HistorySourceImporter.Outcome.AlreadyImported>(importer().run())
        assertEquals(history, tableHistory())
    }

    @Test fun everyFileTheFilesStoreWritesIsMovedAside() = runBlocking {
        // Each kind of file the history's file store writes: rows, the manifest, the deletions, the opens kept for the
        // other mode (each with its backup). A file the move does not take would stay behind once the tables are used.
        val all = InMemoryFileSystem()
        val store = AppStateHistoryFileStore(all, json, "all")
        store.persistHistorySnapshot(listOf(entry(1), entry(2)))
        // A damaged copy of each is set aside by the read before the write.
        all.writeString("private/history_tombstones.json", "damaged").getOrThrow()
        all.writeString("private/history_other_mode_opens.json", "damaged").getOrThrow()
        store.tombstonePersistence().apply { read(); write(deletions) }
        store.tombstonePersistence().apply { readOtherModeOpens(); writeOtherModeOpens(com.valoser.futacha.shared.state.PersistedOtherModeOpens(urls = listOf("u"))) }
        val written = all.allFilePaths().map { it.substringAfter("private/") }
        assertTrue(written.any { "other_mode_opens" in it } && written.any { "tombstones" in it }, "every kind was written: $written")
        assertTrue(written.count { it.endsWith(".unreadable") } == 2, "and set aside: $written")
        val moved = FileHistorySourceMover.RELATIVE_PATHS.map { it.removePrefix("private/") }
        val left = written.filterNot { path -> moved.any { path == it || path.startsWith("$it/") } }
        assertEquals(emptyList(), left, "files the move to the tables leaves behind")
    }

    @Test fun whatTheReaderDropsIsKeptInHistorySkipped() = runBlocking {
        seed((1..5).map(::entry))
        val paths = entryPaths().sorted()
        val (missing, broken, huge) = Triple(paths[0], paths[1], paths[2])
        files.delegate.delete(missing)
        files.delegate.writeString(broken, "{not json")
        files.delegate.writeString(huge, "x".repeat(2 * 1024 * 1024 + 1))
        val expected = AppStateHistoryFileStore(files, json, "reader").readHistorySnapshot(null) { legacy }
        assertEquals(2, expected.size)
        val outcome = importer().run()
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 2, skipped = 3), outcome)
        assertEquals(expected, tableHistory())
        val skipped = offMain { database.tables.dao.skipped(HistoryTables.SOURCE) }.associateBy { it.name }
        fun key(path: String) = path.substringAfterLast('/').removeSuffix(".json")
        fun raw(path: String, offset: Int, length: Int) =
            offMain { database.tables.dao.skippedRawPart(HistoryTables.SOURCE, key(path), offset, length) }!!.decodeToString()
        assertEquals(HistorySkippedSummary(key(missing), "missing", 0), skipped.getValue(key(missing)))
        assertEquals(HistorySkippedSummary(key(broken), "undecodable", 9), skipped.getValue(key(broken)))
        assertEquals("{not json", raw(broken, 0, 100))
        assertEquals(HistorySkippedSummary(key(huge), "too_large", 2 * 1024 * 1024 + 1), skipped.getValue(key(huge)))
        assertEquals("xxxx", raw(huge, 2 * 1024 * 1024 - 3, 100))
    }

    /** The files kept aside are held together until stored: the memory check counts the ones already kept. */
    @Test fun manyLargeFilesKeptAsideAreCheckedTogether() = runBlocking<Unit> {
        seed((1..6).map(::entry))
        entryPaths().sorted().take(5).forEach { files.delegate.writeString(it, "x".repeat(2 * 1024 * 1024 + 1)) }
        val store = AppStateHistoryFileStore(files, json, "reader")
        val expected = store.readHistorySnapshot(null) { legacy }
        val real = com.valoser.futacha.shared.util.HeapHeadroom.available
        try {
            // Each file alone (about 4 MiB with its copy) is under what is left; five together are not.
            com.valoser.futacha.shared.util.HeapHeadroom.available = { 10L * 1024 * 1024 }
            assertFailsWith<com.valoser.futacha.shared.util.NotEnoughMemoryException> { store.readImportSource(expected) }
        } finally {
            com.valoser.futacha.shared.util.HeapHeadroom.available = real
        }
    }

    @Test fun anEntryThatCannotBeReadNowStopsTheImportUntilItCan() = runBlocking {
        seed((1..3).map(::entry), deletions)
        files.unreadablePath = entryPaths().first()
        val failed = importer().run()
        assertEquals(1, (failed as HistorySourceImporter.Outcome.Failed).failures)
        assertNull(mark())
        assertEquals(emptyList(), tableRows())
        assertEquals("1", failures())
        assertTrue(sourceThere() && moved.isEmpty(), "the files stay")
        files.unreadablePath = null
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 3, skipped = 0), importer().run())
        assertNull(failures(), "a successful import forgets the count")
    }

    /**
     * The deletions, or the opens kept for the other mode, that cannot be read now stop the move: moved as none, they
     * would be lost with their file (the tables are read from then on), and deleted rows of another mode could come back.
     */
    @Test fun deletionsThatCannotBeReadNowStopTheImportUntilTheyCan() = runBlocking {
        seed((1..2).map(::entry), deletions)
        files.unreadablePath = "private/history_tombstones.json"
        assertIs<HistorySourceImporter.Outcome.Failed>(importer().run())
        assertNull(mark())
        assertTrue(sourceThere() && files.delegate.exists("private/history_tombstones.json"), "the files stay")
        files.unreadablePath = null
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 2, skipped = 0), importer().run())
        assertEquals(deletions, RoomHistoryTombstones(database.tables).read())
    }

    @Test fun opensThatCannotBeReadNowStopTheImportUntilTheyCan() = runBlocking {
        seed((1..2).map(::entry), deletions)
        val opens = com.valoser.futacha.shared.state.PersistedOtherModeOpens(urls = listOf("https://may.2chan.net/b/res/1.htm"))
        seedFile().writeOtherModeOpens(opens)
        files.unreadablePath = "private/history_other_mode_opens.json"
        assertIs<HistorySourceImporter.Outcome.Failed>(importer().run())
        assertNull(mark())
        files.unreadablePath = null
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 2, skipped = 0), importer().run())
        assertEquals(opens, RoomHistoryTombstones(database.tables).readOtherModeOpens())
        assertEquals(deletions, RoomHistoryTombstones(database.tables).read())
    }

    @Test fun aDifferenceInTheComparisonRollsEverythingBack() = runBlocking {
        seed((1..3).map(::entry), deletions)
        val outcome = importer { point ->
            if (point == HistorySourceImporter.Point.INSIDE_IMPORT) {
                database.opened.database.openHelper.writableDatabase.execSQL("UPDATE history_entry SET title='変' WHERE identity='b::2'")
            }
        }.run()
        assertIs<HistorySourceImporter.Outcome.Failed>(outcome)
        assertTrue("row 1" in outcome.reason, outcome.reason)
        assertNull(mark())
        assertEquals(emptyList(), tableRows())
        assertEquals(PersistedHistoryTombstones(), RoomHistoryTombstones(database.tables).read())
        assertTrue(sourceThere())
    }

    @Test fun theOrderIsPartOfTheComparison() = runBlocking {
        seed((1..3).map(::entry))
        val outcome = importer { point ->
            if (point == HistorySourceImporter.Point.INSIDE_IMPORT) {
                database.opened.database.openHelper.writableDatabase.execSQL("UPDATE history_entry SET sort_key=-1 WHERE identity='b::3'")
            }
        }.run()
        assertIs<HistorySourceImporter.Outcome.Failed>(outcome)
        assertNull(mark())
        assertEquals(emptyList(), tableRows())
    }

    @Test fun killedInsideTheImportNothingIsWrittenAndTheNextStartImports() = runBlocking {
        seed((1..3).map(::entry), deletions)
        assertFailsWith<CheckpointStop> {
            importer { if (it == HistorySourceImporter.Point.INSIDE_IMPORT) throw CheckpointStop("killed") }.run()
        }
        assertNull(mark())
        assertEquals(emptyList(), tableRows())
        assertNull(failures(), "a killed process counts nothing")
        assertTrue(sourceThere())
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 3, skipped = 0), importer().run())
        assertEquals((1..3).map(::entry), tableHistory())
    }

    @Test fun killedAfterTheImportTheTablesAreUsedAndTheFilesGoAsideNextTime() = runBlocking {
        seed((1..3).map(::entry), deletions)
        assertFailsWith<CheckpointStop> {
            importer { if (it == HistorySourceImporter.Point.IMPORTED) throw CheckpointStop("killed") }.run()
        }
        assertNotNull(mark())
        assertTrue(sourceThere() && moved.isEmpty())
        assertIs<HistorySourceImporter.Outcome.AlreadyImported>(importer().run())
        assertTrue(!sourceThere() && moved.size == 1)
        assertEquals((1..3).map(::entry), tableHistory())
    }

    @Test fun killedAfterTheFilesWentAsideTheNextStartFindsItDone() = runBlocking {
        seed((1..3).map(::entry), deletions)
        assertFailsWith<CheckpointStop> {
            importer { if (it == HistorySourceImporter.Point.MOVED_ASIDE) throw CheckpointStop("killed") }.run()
        }
        assertNotNull(mark())
        assertTrue(!sourceThere())
        assertIs<HistorySourceImporter.Outcome.AlreadyImported>(importer().run())
        assertEquals((1..3).map(::entry), tableHistory())
        assertEquals(deletions, RoomHistoryTombstones(database.tables).read())
    }

    @Test fun tenFailuresStopTheAutomaticTries() = runBlocking {
        seed((1..3).map(::entry))
        offMain { database.tables.inTransaction { database.tables.dao.setMeta(HistoryMetaEntity(HistoryTables.META_IMPORT_FAILURES, "10")) } }
        assertEquals(HistorySourceImporter.Outcome.GaveUp(10), importer().run())
        assertNull(mark())
        assertTrue(sourceThere())
        offMain { database.tables.inTransaction { database.tables.dao.deleteMeta(HistoryTables.META_IMPORT_FAILURES) } }
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 3, skipped = 0), importer().run())
    }

    @Test fun theOldHistoryJsonAloneComesInAndIsEmptied() = runBlocking {
        val history = (1..4).map(::entry)
        legacy = json.encodeToString(ListSerializer(ThreadHistoryEntry.serializer()), history)
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 4, skipped = 0), importer().run())
        assertEquals(history, tableHistory())
        assertEquals("[]", legacy)
    }

    /**
     * R-4: history only in history_json, and its split write fails. Moving it would empty history_json with nothing
     * put aside, so a later restore from a backup would bring an empty history. It stays and the try is counted.
     */
    @Test fun theOldHistoryJsonIsNotMovedWhenItsSplitWriteFails() = runBlocking {
        val history = (1..2).map(::entry)
        val raw = json.encodeToString(ListSerializer(ThreadHistoryEntry.serializer()), history)
        legacy = raw
        files.unwritableUnder = "history_store"
        val outcome = importer().run()
        assertTrue(outcome is HistorySourceImporter.Outcome.Failed, "outcome: $outcome")
        assertEquals(raw, legacy, "history_json is left as it was")
        assertEquals(emptyList(), tableRows())
        assertEquals("1", failures())
        // Once the files can be written, the next start moves it.
        files.unwritableUnder = null
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 2, skipped = 0), importer().run())
        assertEquals(history, tableHistory())
    }

    /** 12-S7 (design 3-1): the import replaces the table, so a row holding としあき(仮)'s values stops it (counted). */
    @Test fun rowsHoldingTheCompatListStopTheImport() = runBlocking {
        seed((1..2).map(::entry))
        val writable = database.opened.database.openHelper.writableDatabase
        offMain {
            writable.execSQL(
                "INSERT INTO history_entry(identity, sort_key, thread_id, board_id, board_url, board_name, title, title_image_url, " +
                    "last_visited_at, reply_count, last_read_item_index, last_read_item_offset, has_auto_save, auto_refresh_disabled, " +
                    "has_self_post, in_app, in_compat, compat_url, compat_board_key, compat_thread_no) " +
                    "VALUES('compat::u', 0, '9', 'may/b', '', '', '', '', 0, 0, 0, 0, 0, 0, 0, 0, 1, 'u', 'may/b', '9')"
            )
        }
        val outcome = importer().run()
        assertIs<HistorySourceImporter.Outcome.Failed>(outcome)
        assertTrue("としあき" in outcome.reason, outcome.reason)
        assertEquals("1", failures())
        assertNull(mark())
        assertEquals(1, offMain { writable.query("SELECT COUNT(*) FROM history_entry WHERE in_compat = 1").use { it.moveToFirst(); it.getInt(0) } })
        assertTrue(sourceThere())
    }

    @Test fun nothingToImportStillMarksTheSource() = runBlocking {
        legacy = null
        assertEquals(HistorySourceImporter.Outcome.Imported(rows = 0, skipped = 0), importer().run())
        assertNotNull(mark())
        assertEquals(emptyList(), tableRows())
    }
}
