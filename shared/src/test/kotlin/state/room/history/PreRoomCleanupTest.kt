package com.valoser.futacha.shared.state.room.history

import androidx.sqlite.db.SupportSQLiteDatabase
import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore
import com.valoser.futacha.shared.state.room.compat.PreRoomCleanup
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S3 (design part 2, 1-3 "控えを消す条件" and 3-3): `pre-room/` and the `*_skipped` tables go once every source of
 * the number has been done (imported and moved aside) for 30 days AND 10 starts after the start that first saw it
 * done; the day and the count are room_migration_state's columns; a source not done clears the count; a run stopped
 * at any point finishes on the next start, and "控えから戻す" never finds a copy whose moved-aside sources are half gone.
 */
@RunWith(RobolectricTestRunner::class)
class PreRoomCleanupTest {
    private val database = HistoryTestDatabase("pre-room-cleanup-test.db")
    private val base = File(database.context.noBackupFilesDir, "pre-room-cleanup-test")
    private val preRoom = File(base, "pre-room")
    private val backups = File(base, "db-backup")
    private var historyInPlace = false
    private val sources = listOf(PreRoomCleanup.Source(HistoryTables.SOURCE) { historyInPlace })
    private val day = 24L * 60 * 60 * 1000
    private val t0 = 1_000_000_000L
    private lateinit var number: String

    @BeforeTest fun seed() {
        base.deleteRecursively()
        number = checkNotNull(offMain { database.tables.creationNumber() })
        File(preRoom, "pre-room-$number.db").also { it.parentFile!!.mkdirs() }.writeText("copy")
        File(preRoom, "$number/history/files/history_store/manifest.json").also { it.parentFile!!.mkdirs() }.writeText("[]")
        offMain {
            database.tables.inTransaction {
                database.tables.dao.insertSkipped(listOf(HistorySkippedEntity(HistoryTables.SOURCE, "entries/x.json", "missing", ByteArray(0))))
            }
        }
    }

    @AfterTest fun close() {
        database.close()
        base.deleteRecursively()
    }

    private fun db(): SupportSQLiteDatabase = database.opened.database.openHelper.writableDatabase

    private fun markImported() = offMain { database.tables.inTransaction { database.tables.writeImportMark(HistoryTables.SOURCE, t0, 1) } }

    private fun run(at: Long, checkpoint: (PreRoomCleanup.Point) -> Unit = {}): PreRoomCleanup.Outcome =
        offMain { PreRoomCleanup(preRoom, sources, { at }, checkpoint).runAtStart(db()) }

    private fun state(column: String): String? = offMain {
        db().query("SELECT $column FROM ${MigrationStamp.TABLE} WHERE id=1").use { if (it.moveToFirst()) it.getString(0) else null }
    }

    private fun skippedRows(): Int = offMain { database.tables.dao.skipped(HistoryTables.SOURCE).size }

    private fun assertKept(why: String) {
        assertTrue(File(preRoom, "pre-room-$number.db").isFile, "$why: the copy stays")
        assertTrue(File(preRoom, "$number/history").isDirectory, "$why: the moved-aside source stays")
        assertEquals(1, skippedRows(), "$why: history_skipped stays")
    }

    private fun assertCleaned(why: String) {
        assertFalse(preRoom.exists(), "$why: pre-room/ is gone")
        assertEquals(0, skippedRows(), "$why: history_skipped is empty")
        assertNotNull(state("pre_room_cleaned_at"), why)
    }

    /** Done at [t0], then [starts] more starts at [at]. */
    private fun doneThen(starts: Int, at: Long) {
        markImported()
        assertEquals(PreRoomCleanup.Outcome.Waiting(t0, 0), run(t0))
        repeat(starts) { run(at) }
    }

    /** P12-15 / R-5 / S-3: clearing all history deletes it at once, without the 30 days and 10 starts. */
    @Test fun anEraseAfterEverySourceIsDoneDeletesItAtOnceAndMarksItCleaned() {
        markImported()
        offMain { PreRoomCleanup(preRoom, sources, { t0 }).eraseNow(db()) }
        assertCleaned("erased")
        assertEquals(PreRoomCleanup.Outcome.AlreadyCleaned, run(t0 + day))
    }

    /** A source still in place is read there by its import: the erase deletes the copies but does not mark it cleaned. */
    @Test fun anEraseBeforeEverySourceIsDoneDeletesTheCopiesAndLeavesTheCleanUpToCome() {
        markImported()
        historyInPlace = true
        offMain { PreRoomCleanup(preRoom, sources, { t0 }).eraseNow(db()) }
        // Gemini 12-07 H-08: only the time of the erase is left, for the daily backups taken after it.
        assertEquals(listOf("erased-$number"), preRoom.list().orEmpty().toList(), "the copies and sources are gone")
        assertEquals(t0, PreRoomCleanup.erasedAt(preRoom, number))
        assertEquals(0, skippedRows(), "history_skipped is empty")
        assertNull(state("pre_room_cleaned_at"), "not marked: a source moved aside later is cleaned the usual way")
        historyInPlace = false
        assertEquals(PreRoomCleanup.Outcome.Waiting(t0 + day, 0), run(t0 + day))
    }

    @Test fun nothingIsCountedBeforeTheImportOrWhileTheFilesAreInPlace() {
        assertEquals(PreRoomCleanup.Outcome.NotDone, run(t0))
        markImported()
        historyInPlace = true
        repeat(20) { assertEquals(PreRoomCleanup.Outcome.NotDone, run(t0 + 100 * day)) }
        assertNull(state("sources_done_at"))
        assertEquals("0", state("starts_since_done"))
        assertKept("not done")
    }

    @Test fun thirtyDaysWithoutTenStartsKeepItAndTheTenthStartDeletesIt() {
        doneThen(starts = 9, at = t0 + 40 * day)
        assertEquals(t0.toString(), state("sources_done_at"))
        assertEquals("9", state("starts_since_done"))
        assertKept("9 starts")
        assertIs<PreRoomCleanup.Outcome.Cleaned>(run(t0 + 40 * day))
        assertCleaned("the 10th start")
        assertEquals(PreRoomCleanup.Outcome.AlreadyCleaned, run(t0 + 41 * day))
    }

    @Test fun tenStartsWithoutThirtyDaysKeepItUntilTheThirtiethDay() {
        doneThen(starts = 15, at = t0 + 30 * day - 1)
        assertKept("29 days")
        assertEquals(PreRoomCleanup.Outcome.Cleaned(skippedRows = 1), run(t0 + 30 * day))
        assertCleaned("30 days")
    }

    @Test fun aClockSetBackDoesNotDeleteIt() {
        doneThen(starts = 20, at = t0 - 400 * day)
        assertKept("clock set back")
    }

    @Test fun aSourceThatIsNotDoneAnyMoreStartsTheCountAgain() {
        doneThen(starts = 5, at = t0 + 10 * day)
        historyInPlace = true
        assertEquals(PreRoomCleanup.Outcome.NotDone, run(t0 + 11 * day))
        assertNull(state("sources_done_at"))
        assertEquals("0", state("starts_since_done"))
        historyInPlace = false
        assertEquals(PreRoomCleanup.Outcome.Waiting(t0 + 50 * day, 0), run(t0 + 50 * day))
        repeat(9) { run(t0 + 90 * day) }
        assertKept("counted again from the 50th day")
        assertIs<PreRoomCleanup.Outcome.Cleaned>(run(t0 + 90 * day))
    }

    @Test fun aStateTableFromBeforeTheColumnsGetsThem() {
        offMain {
            db().execSQL("DROP TABLE ${MigrationStamp.TABLE}")
            db().execSQL(
                "CREATE TABLE ${MigrationStamp.TABLE}(id INTEGER PRIMARY KEY CHECK(id=1), creation_number TEXT NOT NULL, " +
                    "number_in_file INTEGER NOT NULL DEFAULT 0, imported_version INTEGER, imported_at INTEGER, schema_failures INTEGER NOT NULL DEFAULT 0)"
            )
            db().execSQL("INSERT INTO ${MigrationStamp.TABLE}(id, creation_number) VALUES(1, ?)", arrayOf<Any>(number))
        }
        doneThen(starts = 10, at = t0 + 30 * day)
        assertCleaned("old table")
    }

    @Test fun aRunStoppedAtAnyPointFinishesOnTheNextStartAndNeverLeavesAHalfCopy() {
        PreRoomCleanup.Point.entries.forEach { point ->
            resetForNextPoint()
            doneThen(starts = 9, at = t0 + 40 * day)
            val error = runCatching { run(t0 + 40 * day) { if (it == point) throw IllegalStateException("killed at $point") } }.exceptionOrNull()
            assertEquals("killed at $point", error?.message)
            if (point != PreRoomCleanup.Point.COUNTED) {
                // The copy goes first: "控えから戻す" cannot bring it back without its moved-aside sources.
                assertFalse(File(preRoom, "pre-room-$number.db").exists(), "$point")
                assertNull(CompatDatabaseRestore.candidate(backups, preRoom, null, sources), "$point: no backup and no copy")
            }
            val next = run(t0 + 41 * day)
            if (point == PreRoomCleanup.Point.CLEANED) assertEquals(PreRoomCleanup.Outcome.AlreadyCleaned, next, "$point")
            else assertIs<PreRoomCleanup.Outcome.Cleaned>(next, "$point")
            assertCleaned("after $point")
        }
    }

    /** The state before any source was done again (and pre-room/ and the skipped row back) for the next kill point. */
    private fun resetForNextPoint() {
        offMain {
            db().execSQL("DELETE FROM ${MigrationStamp.IMPORT_TABLE}")
            db().execSQL("DELETE FROM ${HistoryTables.SKIPPED}")
            db().execSQL("UPDATE ${MigrationStamp.TABLE} SET sources_done_at=NULL, starts_since_done=0, pre_room_cleaned_at=NULL WHERE id=1")
        }
        historyInPlace = false
        seed()
    }
}
