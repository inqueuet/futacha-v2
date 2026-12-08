package com.valoser.futacha.shared.state.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S0 (design 8-4): the migration's order stopped at every point (an exception here; a real process kill in the
 * instrumented MigrationKillInstrumentedTest), then started again: nothing is lost, nothing is imported twice.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationRehearsalTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private class Killed : RuntimeException()

    private fun fixture(name: String): Triple<MigrationRehearsal, File, DatabaseFingerprint> {
        val base = File(context.noBackupFilesDir, "rehearsal-$name").apply { deleteRecursively(); mkdirs() }
        val source = File(base, "legacy.db")
        SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
            db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY, title TEXT NOT NULL, body TEXT)")
            db.execSQL("CREATE TABLE setting(k TEXT PRIMARY KEY NOT NULL, v TEXT) WITHOUT ROWID")
            db.execSQL("CREATE INDEX history_title ON history(title)")
            db.beginTransaction()
            for (i in 1..300) db.execSQL("INSERT INTO history(id, title, body) VALUES(?, ?, ?)", arrayOf<Any?>(i * 3, "スレ $i 🐱", if (i % 7 == 0) null else "本文".repeat(i % 40)))
            for (i in 1..50) db.execSQL("INSERT INTO setting(k, v) VALUES(?, ?)", arrayOf<Any?>("key$i", "値$i"))
            db.execSQL("DELETE FROM history WHERE id % 11 = 0")
            db.setTransactionSuccessful(); db.endTransaction()
            db.version = 14
        }
        val before = DatabaseFingerprint.of(source)
        val rehearsal = MigrationRehearsal(context, source, File(base, "target.db"), MigrationNumberFile(File(base, "number")),
            File(base, "pre-room"), File(base, "aside"), nowMillis = { 1_000L })
        return Triple(rehearsal, base, before)
    }

    private fun assertComplete(base: File, before: DatabaseFingerprint, rehearsal: MigrationRehearsal) {
        assertFalse(File(base, "legacy.db").exists(), "the source was moved aside")
        val aside = File(base, "aside/legacy.db")
        assertEquals(emptyList(), before.differencesFrom(DatabaseFingerprint.of(aside)), "the moved source is unchanged")
        val target = DatabaseFingerprint.of(File(base, "target.db"))
        val imported = DatabaseFingerprint(target.tables - MigrationStamp.TABLE)
        assertEquals(emptyList(), before.differencesFrom(imported), "the import has every row once, rowids kept")
        val number = MigrationNumberFile(File(base, "number")).read()!!
        val state = SQLiteDatabase.openDatabase(File(base, "target.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT creation_number, number_in_file, imported_version FROM ${MigrationStamp.TABLE}", null)
                .use { it.moveToFirst(); Triple(it.getString(0), it.getInt(1), it.getInt(2)) }
        }
        assertEquals(Triple(number, 1, 1), state)
        val copies = File(base, "pre-room").listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(listOf(rehearsal.copyFile(number).name), copies, "one complete copy and no partial one")
        assertEquals(emptyList(), before.differencesFrom(DatabaseFingerprint.of(rehearsal.copyFile(number))))
    }

    @Test fun anUninterruptedRunImportsOnceAndASecondRunChangesNothing() {
        val (rehearsal, base, before) = fixture("plain")
        assertEquals(MigrationRehearsal.Outcome.Done, rehearsal.run())
        assertComplete(base, before, rehearsal)
        assertEquals(MigrationRehearsal.Outcome.Done, rehearsal.run())
        assertComplete(base, before, rehearsal)
    }

    @Test fun aStopAtEveryPointThenAStartLosesNothingAndImportsOnce() {
        MigrationRehearsal.Point.entries.forEach { point ->
            val (rehearsal, base, before) = fixture(point.name)
            var reached = false
            val first = runCatching { rehearsal.run { if (it == point) { reached = true; throw Killed() } } }
            assertTrue(reached && first.exceptionOrNull() is Killed, "$point was reached and stopped the run")
            assertEquals(MigrationRehearsal.Outcome.Done, rehearsal.run(), "$point: the next start finishes")
            assertComplete(base, before, rehearsal)
        }
    }

    @Test fun aNewTargetAfterAnImportStopsInsteadOfImportingAgain() {
        val (rehearsal, base, _) = fixture("remade")
        val _ = runCatching { rehearsal.run { if (it == MigrationRehearsal.Point.IMPORTED) throw Killed() } }
        listOf("", "-journal", "-wal", "-shm").forEach { File(base, "target.db$it").delete() } // set aside and made again
        val outcome = rehearsal.run()
        assertTrue(outcome is MigrationRehearsal.Outcome.Stopped, "$outcome")
        assertTrue(File(base, "legacy.db").exists(), "the source stays where it was")
    }

    @Test fun aMissingSourceBeforeTheImportStops() {
        val (rehearsal, base, _) = fixture("nosource")
        val _ = runCatching { rehearsal.run { if (it == MigrationRehearsal.Point.NUMBER_IN_FILE) throw Killed() } }
        File(base, "legacy.db").delete()
        assertTrue(rehearsal.run() is MigrationRehearsal.Outcome.Stopped)
    }
}
