package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.state.WatchAlertNotificationLedger
import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseRowSetTables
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S4 (design part 2, 1-3 steps 5-7 and 5-2): the background work's notified ledger moves from SharedPreferences into
 * watch_alert_ledger - the entries the ledger reads (the older versions' identities too), the comparison inside the
 * transaction, the failure count and its limit, the kill points - and the table store gives the ledger the same
 * answers as SharedPreferences for the same writes.
 */
@RunWith(RobolectricTestRunner::class)
class WatchAlertLedgerImporterTest {
    private val database = HistoryTestDatabase("watch-alert-ledger-test.db")
    private val tables = FutachaDatabaseRowSetTables(database.opened.database)
    private val moved = mutableListOf<String>()

    private class MemoryStore(var entries: String? = null, var legacy: Set<String> = emptySet()) : WatchAlertLedgerStore {
        override fun read(): String? = entries
        override fun legacyKeys(): Set<String> = legacy
        override fun write(serialized: String) {
            entries = serialized
            legacy = emptySet()
        }
    }

    private val source = MemoryStore()
    private val mover = object : HistorySourceMover {
        override suspend fun moveAside(creationNumber: String) { moved += creationNumber }
    }

    @AfterTest fun close() = database.close()

    private fun importer(failing: Boolean = false, checkpoint: (WatchAlertLedgerImporter.Point) -> Unit = {}) =
        WatchAlertLedgerImporter(
            tables = tables,
            source = if (failing) object : WatchAlertLedgerStore by source { override fun read(): String = error("unreadable") } else source,
            mover = mover,
            nowMillis = { 42L },
            checkpoint = checkpoint,
        )

    private fun run(importer: WatchAlertLedgerImporter) = offMain { kotlinx.coroutines.runBlocking { importer.run() } }
    private fun rows() = offMain { tables.dao.ledger() }
    private fun mark() = offMain { tables.importMark(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) }
    private fun failures() = offMain { tables.dao.importFailures(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) }

    private fun match(no: Int) = CatalogWatchAlertMatch("$no", "b", "虹裏", "https://example.invalid/b/", "題$no", "", 1, 0L)

    private val stored = "100\tb::1\n100\tb::2\n200\tb::3"

    @Test fun theEntriesComeInTheLedgersOrderAndTheFileGoesAside() {
        source.entries = stored
        assertEquals(WatchAlertLedgerImporter.Outcome.Imported(rows = 3), run(importer()))
        assertEquals(stored, offMain { RoomWatchAlertLedgerStore(tables).read() })
        assertNotNull(mark())
        assertEquals(1, moved.size)
    }

    @Test fun theOlderVersionsIdentitiesComeInAtTimeZero() {
        source.legacy = setOf("b::7", "b::8")
        assertEquals(WatchAlertLedgerImporter.Outcome.Imported(rows = 2), run(importer()))
        assertEquals(setOf("b::7", "b::8"), rows().map { it.identityKey }.toSet())
        assertTrue(rows().all { it.notifiedAt == 0L })
    }

    @Test fun anUnreadableSourceStopsTheImportAndCountsIt() {
        val outcome = run(importer(failing = true))
        assertIs<WatchAlertLedgerImporter.Outcome.Failed>(outcome)
        assertEquals(1, failures())
        assertNull(mark())
        assertTrue(moved.isEmpty())
    }

    @Test fun aDifferenceInTheComparisonRollsEverythingBack() {
        source.entries = stored
        val outcome = run(importer { if (it == WatchAlertLedgerImporter.Point.INSIDE_IMPORT) tables.dao.deleteLedger("b::2") })
        assertIs<WatchAlertLedgerImporter.Outcome.Failed>(outcome)
        assertNull(mark())
        assertEquals(emptyList(), rows())
        assertTrue(moved.isEmpty())
        assertEquals(WatchAlertLedgerImporter.Outcome.Imported(rows = 3), run(importer()))
        assertNull(failures(), "a successful import clears the count")
    }

    @Test fun killedInsideTheImportNothingIsWritten() {
        source.entries = stored
        assertFailsWith<CheckpointStop> {
            run(importer { if (it == WatchAlertLedgerImporter.Point.INSIDE_IMPORT) throw CheckpointStop("killed") })
        }
        assertNull(mark())
        assertEquals(emptyList(), rows())
        assertNull(failures())
        assertEquals(WatchAlertLedgerImporter.Outcome.Imported(rows = 3), run(importer()))
    }

    @Test fun killedAfterTheImportTheTableIsUsedAndTheFileGoesAsideNextTime() {
        source.entries = stored
        assertFailsWith<CheckpointStop> {
            run(importer { if (it == WatchAlertLedgerImporter.Point.IMPORTED) throw CheckpointStop("killed") })
        }
        assertNotNull(mark())
        assertTrue(moved.isEmpty())
        assertIs<WatchAlertLedgerImporter.Outcome.AlreadyImported>(run(importer()))
        assertEquals(1, moved.size)
        assertEquals(3, rows().size)
    }

    @Test fun killedAfterTheFileWentAsideTheNextRunFindsItDone() {
        source.entries = stored
        assertFailsWith<CheckpointStop> {
            run(importer { if (it == WatchAlertLedgerImporter.Point.MOVED_ASIDE) throw CheckpointStop("killed") })
        }
        assertIs<WatchAlertLedgerImporter.Outcome.AlreadyImported>(run(importer()))
        assertEquals(3, rows().size)
    }

    @Test fun tenFailuresStopTheAutomaticTries() {
        repeat(WatchAlertLedgerImporter.MAX_FAILURES) { assertIs<WatchAlertLedgerImporter.Outcome.Failed>(run(importer(failing = true))) }
        assertEquals(WatchAlertLedgerImporter.Outcome.GaveUp(WatchAlertLedgerImporter.MAX_FAILURES), run(importer()))
        offMain { tables.inTransaction { tables.dao.deleteImportFailures(RowSetTables.SOURCE_WATCH_ALERT_LEDGER) } }
        assertIs<WatchAlertLedgerImporter.Outcome.Imported>(run(importer()), "もう一度試す resets the count")
    }

    @Test fun theTableAnswersAsSharedPreferencesForTheSameRuns() {
        source.entries = stored
        run(importer())
        val room = RoomWatchAlertLedgerStore(tables)
        val before = MemoryStore(stored)
        var now = 1_000L
        listOf(listOf(1, 4, 5), listOf(5, 6), (10..40).toList(), listOf(2, 41)).forEach { batch ->
            val matches = batch.map(::match)
            offMain {
                assertEquals(
                    WatchAlertNotificationLedger.filterNewMatches(before.read(), before.legacyKeys(), matches),
                    WatchAlertNotificationLedger.filterNewMatches(room.read(), room.legacyKeys(), matches),
                )
                listOf(before, room).forEach { store ->
                    store.write(WatchAlertNotificationLedger.markMatches(store.read(), store.legacyKeys(), matches, now, maxEntries = 20))
                }
            }
            assertEquals(
                WatchAlertNotificationLedger.readEntries(before.read()),
                WatchAlertNotificationLedger.readEntries(offMain { room.read() }),
            )
            now += 1_000L
        }
        assertEquals(before.read(), offMain { room.read() }, "the same text")
    }
}
