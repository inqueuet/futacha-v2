package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseRowSetTables
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S4 (design part 2, 1-3 steps 5-7 and 5-1): futacha's own-post marks move from the DataStore value into own_post -
 * the map in its order, the comparison inside the transaction (a difference rolls the rows and the mark back), the
 * failure count and its limit, the kill points, the value kept under pre-room/ and emptied, and a restore's file
 * taken in again.
 */
@RunWith(RobolectricTestRunner::class)
class OwnPostImporterTest {
    private val database = HistoryTestDatabase("own-post-import-test.db")
    private val tables = FutachaDatabaseRowSetTables(database.opened.database)
    private val root = File(database.context.cacheDir, "own-post-import-test").apply { deleteRecursively(); mkdirs() }
    private val dataDirectory = File(root, "data")
    private val preRoom = File(root, "pre-room")
    private val marker = File(root, "room-sources/own_post.moved")
    private var value: String? = null
    private val source = OwnPostSource(
        readValue = { value },
        writeValue = { value = it },
        dataDirectory = dataDirectory,
        preRoomDirectory = preRoom,
        movedMarker = marker,
    )

    @AfterTest fun close() {
        database.close()
        root.deleteRecursively()
    }

    private fun importer(checkpoint: (OwnPostImporter.Point) -> Unit = {}) =
        OwnPostImporter(tables, source, nowMillis = { 42L }, checkpoint = checkpoint)

    private fun rows() = offMain { tables.dao.ownPosts() }
    private fun tableMap() = OwnPostRows.toMap(rows()).toList()
    private fun mark() = offMain { tables.importMark(RowSetTables.SOURCE_OWN_POST) }
    private fun failures() = offMain { tables.dao.importFailures(RowSetTables.SOURCE_OWN_POST) }
    private fun kept(): List<File> = preRoom.walkTopDown().filter { it.isFile }.toList()

    private val map = linkedMapOf("may:b:300" to listOf("301", "305"), "img:b:100" to listOf("100"), "may:b:200" to listOf("201"))
    private val stored = RoomOwnPostStore.encode(map)

    @Test fun theMapComesInItsOrderAndTheValueIsKeptAsideAndEmptied() = runBlocking {
        value = stored
        assertEquals(OwnPostImporter.Outcome.Imported(rows = 4), importer().run())
        assertEquals(map.toList(), tableMap())
        assertNotNull(mark())
        assertEquals(OwnPostSource.EMPTY, value)
        assertEquals(listOf(stored), kept().map { it.readText() })
        assertTrue(kept().single().path.contains("/${RowSetTables.SOURCE_OWN_POST}/"))
        assertTrue(marker.exists())
        assertFalse(source.inPlace())
        assertEquals(stored, RoomOwnPostStore(tables).json.first(), "the store gives the value as it was")
    }

    @Test fun anUnreadableValueStopsTheImportAndCountsIt() = runBlocking {
        value = "{broken"
        val outcome = importer().run()
        assertIs<OwnPostImporter.Outcome.Failed>(outcome)
        assertEquals(1, outcome.failures)
        assertNull(mark())
        assertEquals(emptyList(), rows())
        assertEquals(1, failures())
        assertEquals("{broken", value, "the value stays where it is")
        assertTrue(kept().isEmpty() && !marker.exists() && source.inPlace())
    }

    @Test fun aDifferenceInTheComparisonRollsEverythingBack() = runBlocking {
        value = stored
        val outcome = importer {
            if (it == OwnPostImporter.Point.INSIDE_IMPORT) tables.dao.deleteOwnPost("img:b:100", "100")
        }.run()
        assertIs<OwnPostImporter.Outcome.Failed>(outcome)
        assertNull(mark())
        assertEquals(emptyList(), rows())
        assertEquals(stored, value)
        assertEquals(OwnPostImporter.Outcome.Imported(rows = 4), importer().run())
        assertNull(failures(), "a successful import clears the count")
    }

    @Test fun theOrderIsPartOfTheComparison() = runBlocking {
        value = stored
        val outcome = importer {
            if (it == OwnPostImporter.Point.INSIDE_IMPORT) {
                tables.dao.deleteOwnPost("may:b:300", "301")
                tables.dao.insertOwnPosts(listOf(OwnPostEntity("may:b:300", "301", 99L)))
            }
        }.run()
        assertIs<OwnPostImporter.Outcome.Failed>(outcome)
        assertEquals(emptyList(), rows())
    }

    @Test fun killedInsideTheImportNothingIsWrittenAndTheNextStartImports() = runBlocking {
        value = stored
        assertFailsWith<CheckpointStop> {
            importer { if (it == OwnPostImporter.Point.INSIDE_IMPORT) throw CheckpointStop("killed") }.run()
        }
        assertNull(mark())
        assertEquals(emptyList(), rows())
        assertNull(failures(), "a killed process counts nothing")
        assertEquals(stored, value)
        assertEquals(OwnPostImporter.Outcome.Imported(rows = 4), importer().run())
        assertEquals(map.toList(), tableMap())
    }

    @Test fun killedAfterTheImportTheTableIsUsedAndTheValueGoesAsideNextTime() = runBlocking {
        value = stored
        assertFailsWith<CheckpointStop> {
            importer { if (it == OwnPostImporter.Point.IMPORTED) throw CheckpointStop("killed") }.run()
        }
        assertNotNull(mark())
        assertEquals(stored, value)
        assertTrue(kept().isEmpty())
        assertIs<OwnPostImporter.Outcome.AlreadyImported>(importer().run())
        assertEquals(OwnPostSource.EMPTY, value)
        assertEquals(listOf(stored), kept().map { it.readText() })
        assertEquals(map.toList(), tableMap())
    }

    @Test fun killedAfterTheValueWentAsideTheNextStartFindsItDone() = runBlocking {
        value = stored
        assertFailsWith<CheckpointStop> {
            importer { if (it == OwnPostImporter.Point.MOVED_ASIDE) throw CheckpointStop("killed") }.run()
        }
        assertIs<OwnPostImporter.Outcome.AlreadyImported>(importer().run())
        assertEquals(listOf(stored), kept().map { it.readText() }, "kept once")
        assertEquals(map.toList(), tableMap())
    }

    @Test fun cutShortAfterEmptyingTheCopyIsNotOverwritten() = runBlocking {
        value = stored
        source.moveAside("7")
        marker.delete()
        source.moveAside("7")
        assertEquals(listOf(stored), kept().map { it.readText() })
        assertTrue(marker.exists())
    }

    // Phase 14 3-4 (kill-points.sh on the 269 data, boards.MOVED_ASIDE): the process ended after the copy was written and
    // before the value was emptied. The next start wrote the same value again as a second copy
    // (self_post_identifiers.json-<millis>). The copy already there holds exactly the value, so it is used.
    @Test fun killedAfterTheCopyBeforeTheValueWasEmptiedKeepsOneCopy() = runBlocking {
        value = stored
        val dying = OwnPostSource(
            readValue = { value },
            writeValue = { throw CheckpointStop("killed before the value was emptied") },
            dataDirectory = dataDirectory, preRoomDirectory = preRoom, movedMarker = marker,
        )
        assertFailsWith<CheckpointStop> { dying.moveAside("7") }
        assertEquals(listOf(stored), kept().map { it.readText() }, "the copy was written")
        source.moveAside("7")
        assertEquals(listOf(stored), kept().map { it.readText() }, "kept once")
        assertEquals(OwnPostSource.EMPTY, value)
        assertTrue(marker.exists())
    }

    // A value that changed after the first copy (written again before the next start) is still kept beside it.
    @Test fun aDifferentValueAfterAnUnfinishedMoveGetsItsOwnCopy() = runBlocking {
        value = stored
        val dying = OwnPostSource(
            readValue = { value },
            writeValue = { throw CheckpointStop("killed before the value was emptied") },
            dataDirectory = dataDirectory, preRoomDirectory = preRoom, movedMarker = marker,
        )
        assertFailsWith<CheckpointStop> { dying.moveAside("7") }
        val newer = RoomOwnPostStore.encode(map + ("may:b:400" to listOf("401")))
        value = newer
        source.moveAside("7")
        assertEquals(setOf(stored, newer), kept().map { it.readText() }.toSet())
        assertEquals(OwnPostSource.EMPTY, value)
    }

    @Test fun tenFailuresStopTheAutomaticTries() = runBlocking {
        value = "{broken"
        repeat(OwnPostImporter.MAX_FAILURES) { assertIs<OwnPostImporter.Outcome.Failed>(importer().run()) }
        assertEquals(OwnPostImporter.Outcome.GaveUp(OwnPostImporter.MAX_FAILURES), importer().run())
        value = stored
        assertIs<OwnPostImporter.Outcome.GaveUp>(importer().run(), "a readable value alone does not start it again")
        offMain { tables.inTransaction { tables.dao.deleteImportFailures(RowSetTables.SOURCE_OWN_POST) } }
        assertIs<OwnPostImporter.Outcome.Imported>(importer().run(), "もう一度試す resets the count")
        Unit
    }

    @Test fun nothingToImportStillMarksTheSourceAndKeepsAnEmptyCopy() = runBlocking {
        assertEquals(OwnPostImporter.Outcome.Imported(rows = 0), importer().run())
        assertNotNull(mark())
        assertEquals(listOf(""), kept().map { it.readText() })
        assertNull(RoomOwnPostStore(tables).json.first(), "no rows read as an absent value")
    }

    @Test fun aRestoredCopyIsTakenInAgainAndGoesAsideOnceMore() = runBlocking {
        value = stored
        importer().run()
        // 控えから戻す: a fresh 14 database and the kept value back under the data directory.
        val restored = File(dataDirectory, OwnPostSource.RELATIVE_COPY)
        restored.parentFile!!.mkdirs()
        kept().single().copyTo(restored)
        offMain {
            tables.inTransaction {
                tables.dao.deleteAllOwnPosts()
                database.opened.database.openHelper.writableDatabase.execSQL("DELETE FROM room_import WHERE source = ?", arrayOf<Any?>(RowSetTables.SOURCE_OWN_POST))
            }
        }
        assertTrue(source.inPlace())
        assertEquals(OwnPostImporter.Outcome.Imported(rows = 4), importer().run())
        assertEquals(map.toList(), tableMap())
        assertFalse(restored.exists(), "the file put back goes aside again")
        assertEquals(2, kept().size)
        assertFalse(source.inPlace())
    }

    @Test fun marksWrittenAtFourteenAfterARestoreAreMergedWithTheRestoredCopy() = runBlocking {
        value = stored
        importer().run()
        // 控えから戻す, then a start at 14 (the import did not run) wrote a new mark to DataStore.
        val restored = File(dataDirectory, OwnPostSource.RELATIVE_COPY)
        restored.parentFile!!.mkdirs()
        kept().single().copyTo(restored)
        offMain {
            tables.inTransaction {
                tables.dao.deleteAllOwnPosts()
                database.opened.database.openHelper.writableDatabase.execSQL("DELETE FROM room_import WHERE source = ?", arrayOf<Any?>(RowSetTables.SOURCE_OWN_POST))
            }
        }
        value = RoomOwnPostStore.encode(linkedMapOf("may:b:300" to listOf("309"), "dat:b:900" to listOf("901")))
        assertEquals(OwnPostImporter.Outcome.Imported(rows = 6), importer().run())
        assertEquals(
            listOf("may:b:300" to listOf("301", "305", "309"), "img:b:100" to listOf("100"), "may:b:200" to listOf("201"), "dat:b:900" to listOf("901")),
            tableMap(),
            "the restored marks and the newer ones, neither lost",
        )
        assertFalse(restored.exists())
    }

    private fun putBack(map: Map<String, List<String>>) {
        val restored = File(dataDirectory, OwnPostSource.RELATIVE_COPY)
        restored.parentFile!!.mkdirs()
        restored.writeText(RoomOwnPostStore.encode(map))
        marker.parentFile!!.mkdirs()
        marker.writeText("1")
    }

    @Test fun theMergedValueKeepsTheNewestTenThousandNumbersOfAThreadAsTodaysWriterDoes() = runBlocking {
        putBack(linkedMapOf("may:b:300" to (1..6_000).map { "$it" }, "img:b:100" to listOf("100")))
        value = RoomOwnPostStore.encode(linkedMapOf("may:b:300" to (6_001..12_000).map { "$it" } + "6000 "))
        val merged = kotlinx.serialization.json.Json.decodeFromString(kotlinx.serialization.serializer<Map<String, List<String>>>(), assertNotNull(source.read()))
        assertEquals(listOf("may:b:300", "img:b:100"), merged.keys.toList())
        assertEquals((2_001..12_000).map { "$it" }, merged.getValue("may:b:300"), "the newest 10,000, trimmed, no duplicates")
        assertEquals(listOf("100"), merged.getValue("img:b:100"))
    }

    @Test fun aMergedValueOverTodaysSizeLimitIsNotWrittenAndTheImportFails() = runBlocking {
        // Each side alone under 2 MiB, both together over it.
        fun half(prefix: String) = (1..1_100).associate { "$prefix:b:$it" to (1..120).map { n -> "${100_000 + n}" } }
        val older = half("may")
        val newer = RoomOwnPostStore.encode(half("img"))
        assertTrue(RoomOwnPostStore.encode(older).length < 2 * 1024 * 1024 && newer.length < 2 * 1024 * 1024)
        assertTrue(RoomOwnPostStore.encode(older).length + newer.length > 2 * 1024 * 1024)
        putBack(older)
        value = newer
        assertFailsWith<IllegalArgumentException> { source.read() }
        assertEquals(newer, value, "the stored value is left as it was")
        assertTrue(File(dataDirectory, OwnPostSource.RELATIVE_COPY).exists(), "the file put back stays")
        assertIs<OwnPostImporter.Outcome.Failed>(importer().run())
        assertEquals(newer, value)
        assertNull(mark())
    }

    @Test fun afterPreRoomWasCleanedUpLaterStartsDoNotMakeItAgain() = runBlocking {
        value = stored
        importer().run()
        assertTrue(marker.exists())
        preRoom.deleteRecursively() // PreRoomCleanup, 30 days and 10 starts later
        assertIs<OwnPostImporter.Outcome.AlreadyImported>(importer().run())
        assertFalse(preRoom.exists(), "pre-room/<number>/own_post/ is not made again")
        assertEquals(map.toList(), tableMap())
    }
}

