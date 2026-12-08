package com.valoser.futacha

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.room.DatabaseFingerprint
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import com.valoser.futacha.shared.state.room.MigrationRehearsal
import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.state.room.compat.BoardImportRehearsal
import com.valoser.futacha.shared.state.room.compat.HistoryImportRehearsal
import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-S0 (design 8-4): the kill tests. A separate debug process ([MigrationKillTestService]) runs the migration's
 * order on throwaway files and kills its own Linux process at each stop point (after the copy, inside the import's
 * transaction, after the import, while moving the source aside, and around the creation number). The next start, in
 * this process, must finish with every row once, one complete copy, and the source moved aside unchanged.
 */
class MigrationKillInstrumentedTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val processName get() = context.packageName + ":migration_kill_test"

    @After fun cleanup() {
        context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("kill-") }.forEach { it.deleteRecursively() }
    }

    private fun seed(dir: File): DatabaseFingerprint {
        dir.deleteRecursively(); dir.mkdirs()
        val source = File(dir, "legacy.db")
        SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
            db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY, title TEXT NOT NULL, body TEXT)")
            db.execSQL("CREATE TABLE setting(k TEXT PRIMARY KEY NOT NULL, v TEXT) WITHOUT ROWID")
            db.execSQL("CREATE INDEX history_title ON history(title)")
            db.beginTransaction()
            // Enough rows that the import's transaction spills to the file before the kill.
            for (i in 1..3_000) db.execSQL("INSERT INTO history(id, title, body) VALUES(?, ?, ?)",
                arrayOf<Any?>(i * 3, "スレ $i 🐱", if (i % 7 == 0) null else "本文".repeat(i % 120)))
            for (i in 1..200) db.execSQL("INSERT INTO setting(k, v) VALUES(?, ?)", arrayOf<Any?>("key$i", "値$i"))
            db.execSQL("DELETE FROM history WHERE id % 11 = 0")
            db.setTransactionSuccessful(); db.endTransaction()
            db.version = 14
        }
        return DatabaseFingerprint.of(source)
    }

    private fun killTestProcessAlive(): Boolean =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName == processName }

    private fun killAt(point: MigrationRehearsal.Point) {
        val name = "kill-${point.name}"
        val dir = File(context.noBackupFilesDir, name)
        val before = seed(dir)
        val marker = File(dir, MigrationKillTestService.MARKER)
        assertNotNull(context.startService(Intent().setClassName(context.packageName, "com.valoser.futacha.MigrationKillTestService")
            .putExtra(MigrationKillTestService.EXTRA_BASE, name).putExtra(MigrationKillTestService.EXTRA_POINT, point.name)))
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var state = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            state = runCatching { if (marker.exists()) marker.readText() else "" }.getOrDefault("")
            if (state.isNotEmpty()) break
            Thread.sleep(25)
        }
        assertTrue("$point: the kill process stopped at its point ($state)", state.startsWith("killed-at=$point"))
        val gone = SystemClock.elapsedRealtime() + 10_000
        while (killTestProcessAlive() && SystemClock.elapsedRealtime() < gone) Thread.sleep(50)
        assertFalse("$point: the kill process is gone", killTestProcessAlive())

        val rehearsal = MigrationKillTestService.rehearsal(context, dir)
        assertEquals("$point: the next start finishes", MigrationRehearsal.Outcome.Done, rehearsal.run())

        assertFalse("$point: the source was moved aside", File(dir, "legacy.db").exists())
        assertEquals("$point: the moved source is unchanged", emptyList<String>(), before.differencesFrom(DatabaseFingerprint.of(File(dir, "aside/legacy.db"))))
        val target = DatabaseFingerprint.of(File(dir, "target.db"))
        assertEquals("$point: every row once, rowids kept", emptyList<String>(), before.differencesFrom(DatabaseFingerprint(target.tables - MigrationStamp.TABLE)))
        val number = MigrationNumberFile(File(dir, "number")).read()
        assertNotNull("$point: the number file", number)
        val stamp = SQLiteDatabase.openDatabase(File(dir, "target.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT creation_number, number_in_file, imported_version FROM ${MigrationStamp.TABLE}", null)
                .use { it.moveToFirst(); Triple(it.getString(0), it.getInt(1), it.getInt(2)) }
        }
        assertEquals("$point: the records agree", Triple(number, 1, 1), stamp)
        assertEquals("$point: one complete copy and no partial one", listOf(rehearsal.copyFile(number!!).name),
            File(dir, "pre-room").listFiles().orEmpty().map { it.name }.sorted())
        assertEquals("$point: the copy matches", emptyList<String>(), before.differencesFrom(DatabaseFingerprint.of(rehearsal.copyFile(number))))
    }

    /**
     * 12-S6 (design §5): the board import killed inside its transaction, after it, after the copy and after
     * `boards_json` was set to `"[]"`. The next start ends with the list on the table, `boards_json` `"[]"` and one
     * copy of the raw value.
     */
    private fun killBoardImportAt(point: BoardImportRehearsal.Point) {
        val name = "kill-boards-${point.name}"
        val dir = File(context.noBackupFilesDir, name)
        val boards = listOf(
            BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/", ""),
            BoardSummary("may", "虹裏", "", "https://may.2chan.net/b/", "", pinned = true),
            BoardSummary("may2", "虹裏 2つ目", "その他", "http://may.2chan.net/b/futaba.php", "説明"),
        )
        val raw = kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(BoardSummary.serializer()), boards
        )
        val rehearsal = BoardImportRehearsal(context, dir)
        rehearsal.seed(raw)
        try {
            val marker = File(dir, MigrationKillTestService.MARKER)
            assertNotNull(context.startService(Intent().setClassName(context.packageName, "com.valoser.futacha.MigrationKillTestService")
                .putExtra(MigrationKillTestService.EXTRA_BASE, name).putExtra(MigrationKillTestService.EXTRA_BOARD_POINT, point.name)))
            val deadline = SystemClock.elapsedRealtime() + 30_000
            var state = ""
            while (SystemClock.elapsedRealtime() < deadline) {
                state = runCatching { if (marker.exists()) marker.readText() else "" }.getOrDefault("")
                if (state.isNotEmpty()) break
                Thread.sleep(25)
            }
            assertTrue("$point: the kill process stopped at its point ($state)", state.startsWith("killed-at=$point"))
            val gone = SystemClock.elapsedRealtime() + 10_000
            while (killTestProcessAlive() && SystemClock.elapsedRealtime() < gone) Thread.sleep(50)
            assertFalse("$point: the kill process is gone", killTestProcessAlive())
            marker.delete()

            val next = runBlocking { rehearsal.run() }
            assertEquals("$point", BoardImportRehearsal.State(true, boards, "[]", listOf(rehearsal.keptForm(raw))), next)
        } finally {
            rehearsal.delete()
        }
    }

    /**
     * 12-S7 (design 5 and 8-5): としあき(仮)'s history import killed inside its transaction and after its commit. The next
     * start ends with the same list on history_entry's rows, compat_history empty, the mark written once and no failure
     * counted (a kill is not a failed comparison).
     */
    private fun killHistoryImportAt(point: HistoryImportRehearsal.Point) {
        val name = "kill-history-${point.name}"
        val dir = File(context.noBackupFilesDir, name)
        dir.deleteRecursively(); dir.mkdirs()
        val rehearsal = HistoryImportRehearsal(context, name)
        try {
            val seeded = runBlocking { rehearsal.seed() }
            assertEquals("$point: seeded on compat_history (below the 200 cap)", 150L, seeded.compatHistoryRows)
            val marker = File(dir, MigrationKillTestService.MARKER)
            assertNotNull(context.startService(Intent().setClassName(context.packageName, "com.valoser.futacha.MigrationKillTestService")
                .putExtra(MigrationKillTestService.EXTRA_BASE, name).putExtra(MigrationKillTestService.EXTRA_HISTORY_POINT, point.name)))
            val deadline = SystemClock.elapsedRealtime() + 30_000
            var state = ""
            while (SystemClock.elapsedRealtime() < deadline) {
                state = runCatching { if (marker.exists()) marker.readText() else "" }.getOrDefault("")
                if (state.isNotEmpty()) break
                Thread.sleep(25)
            }
            assertTrue("$point: the kill process stopped at its point ($state)", state.startsWith("killed-at=$point"))
            val gone = SystemClock.elapsedRealtime() + 10_000
            while (killTestProcessAlive() && SystemClock.elapsedRealtime() < gone) Thread.sleep(50)
            assertFalse("$point: the kill process is gone", killTestProcessAlive())

            val next = runBlocking { rehearsal.run() }
            assertEquals("$point", HistoryImportRehearsal.State(true, seeded.history, 0L, true, 0L), next)
            assertEquals("$point: a second start keeps it", next, runBlocking { rehearsal.run() })
        } finally {
            rehearsal.delete()
        }
    }

    @Test fun theHistoryImportKilledInsideItsTransaction() = killHistoryImportAt(HistoryImportRehearsal.Point.INSIDE_IMPORT)
    @Test fun theHistoryImportKilledAfterItsCommit() = killHistoryImportAt(HistoryImportRehearsal.Point.IMPORTED)

    @Test fun theBoardImportKilledInsideItsTransaction() = killBoardImportAt(BoardImportRehearsal.Point.INSIDE_IMPORT)
    @Test fun theBoardImportKilledAfterItsCommit() = killBoardImportAt(BoardImportRehearsal.Point.IMPORTED)
    @Test fun theBoardImportKilledAfterTheCopy() = killBoardImportAt(BoardImportRehearsal.Point.COPIED)
    @Test fun theBoardImportKilledAfterTheValueWasMoved() = killBoardImportAt(BoardImportRehearsal.Point.MOVED_ASIDE)

    @Test fun killedAfterTheNumberInTheDatabase() = killAt(MigrationRehearsal.Point.NUMBER_IN_DATABASE)
    @Test fun killedAfterTheNumberInTheFile() = killAt(MigrationRehearsal.Point.NUMBER_IN_FILE)
    @Test fun killedAfterTheCopyBeforeItsRename() = killAt(MigrationRehearsal.Point.COPY_WRITTEN)
    @Test fun killedAfterTheCopy() = killAt(MigrationRehearsal.Point.COPY_RENAMED)
    @Test fun killedInsideTheImport() = killAt(MigrationRehearsal.Point.INSIDE_IMPORT)
    @Test fun killedAfterTheImport() = killAt(MigrationRehearsal.Point.IMPORTED)
    @Test fun killedWhileMovingTheSourceAside() = killAt(MigrationRehearsal.Point.MAIN_FILE_ASIDE)
}
