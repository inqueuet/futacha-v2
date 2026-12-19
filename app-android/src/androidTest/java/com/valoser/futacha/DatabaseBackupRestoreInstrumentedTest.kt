@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.valoser.futacha

import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.DatabaseFingerprint
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress
import com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 12-S1 (design part 2, 1-4 and 1-5) on a device: the daily backup through a store on the largest seeded fixture
 * (compat-db rows/14.sql) - its time is reported as "futacha-backup" status lines - restoring it after the file was
 * damaged, the stop screen's "控えから戻す" (only after the warning) and the "準備中" screen. Scratch files only.
 */
class DatabaseBackupRestoreInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testAssets = instrumentation.context.assets
    private val name = "backup-device.db"
    private val base = File(context.noBackupFilesDir, "backup-device")
    private val backups = File(base, "db-backup")

    @After fun cleanUp() {
        context.deleteDatabase(name)
        base.deleteRecursively()
    }

    private fun statements(asset: String) = testAssets.open(asset).bufferedReader().readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }

    private fun seeded(): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            (statements("schema/14.sql") + statements("rows/14.sql")).forEach(db::execSQL)
        }
        return file
    }

    private fun report(line: String) {
        android.util.Log.i("Phase12Backup", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("futacha-backup", line) })
    }

    @Test fun theDailyBackupOfTheSeededFixtureIsTimedAndRestoresAfterDamage() = runBlocking {
        val file = seeded()
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val day = CompatUserDataBackup.INTERVAL_MILLIS
        val start = System.currentTimeMillis()
        val results = (0 until 5).map { n -> checkNotNull(store.backUpUserDataIfDue(backups, nowMillis = start + n * (day + 60_000L))) }
        results.forEachIndexed { n, r -> report("fixture=rows/14.sql|run=$n|millis=${r.millis}|rows=${r.rows}|bytes=${r.file.length()}") }
        report("fixture=rows/14.sql|median_millis=${results.map { it.millis }.sorted()[results.size / 2]}|db_bytes=${file.length()}")
        assertEquals(CompatUserDataBackup.GENERATIONS, CompatUserDataBackup.backups(backups).size)
        val newest = CompatUserDataBackup.backups(backups).first()
        val cache = CompatDatabaseOpener.CACHE_TABLES + "android_metadata"
        assertEquals(emptyList<String>(), DatabaseFingerprint.of(file).differencesFrom(DatabaseFingerprint.of(newest), withoutRows = cache))
        store.closeForTest()

        // Damaged: the first page overwritten. Restore puts the backup in place and keeps the damaged file aside.
        java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(ByteArray(4096) { 0x33 }) }
        val damaged = file.readBytes()
        val source = checkNotNull(CompatDatabaseRestore.candidate(backups, File(base, "pre-room"), null))
        CompatDatabaseRestore.restore(source, file, File(base, "db-aside"), File(base, "pre-room"), File(base, "data"), null, nowMillis = 5L)
        assertTrue(File(base, "db-aside/$name-before-restore-5").readBytes().contentEquals(damaged))
        val again = AndroidCompatibilityStore(context, databaseName = name)
        again.initialize()
        assertTrue(again.isLoaded.value)
        again.closeForTest()
        assertEquals(emptyList<String>(), DatabaseFingerprint.of(newest).differencesFrom(DatabaseFingerprint.of(file), withoutRows = cache))
    }

    @Test fun theStopScreenRestoresOnlyAfterTheWarning() {
        val source = CompatDatabaseRestore.Source.PreRoom(File("/nonexistent"), "n")
        var restored: CompatDatabaseRestore.Source? = null
        val stopped = CompatDatabases.Status.Stopped("the number file has n but there is no database", null)
        val offered = androidx.compose.runtime.mutableStateOf<CompatDatabaseRestore.Source?>(null)
        rule.setContent { DatabaseStopScreen(stopped, retrying = false, onRetry = {}, restoreSource = offered.value, onRestore = { restored = it }) }
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(DATABASE_STOP_NO_BACKUP_TAG).assertExists()
        offered.value = source
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_TAG).assertIsEnabled().performClick()
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_WARNING_TAG).assertExists()
        rule.onNodeWithText(CompatDatabaseRestore.warning(source)).assertExists()
        rule.onNodeWithText("やめる").performClick()
        rule.waitForIdle()
        assertEquals(null, restored)
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_TAG).performClick()
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_CONFIRM_TAG).performClick()
        rule.waitForIdle()
        assertEquals(source, restored)
    }

    @Test fun aNewerAppsFileOffersNoRestoreAndSaysWhy() {
        val source = CompatDatabaseRestore.Source.PreRoom(File("/nonexistent"), "n")
        val stopped = CompatDatabases.Status.Stopped("version 18 is newer than this build reads (17)", null, newerFile = true)
        rule.setContent { DatabaseStopScreen(stopped, retrying = false, onRetry = {}, restoreSource = source) }
        rule.onNodeWithTag(DATABASE_STOP_NEWER_TAG).assertExists()
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_TAG).assertDoesNotExist()
        rule.onNodeWithTag(DATABASE_STOP_NO_BACKUP_TAG).assertDoesNotExist()
        rule.onNodeWithTag(DATABASE_STOP_RETRY_TAG).assertIsEnabled()
    }

    @Test fun thePreparingScreenTellsTheStep() {
        val progress = CompatMigrationProgress(CompatMigrationProgress.Step.SCHEMA, startedAtUptimeMillis = 0L)
        rule.setContent { DatabasePreparingScreen(progress) }
        rule.onNodeWithText("準備中").assertExists()
        rule.onNodeWithTag(DATABASE_PREPARING_STEP_TAG).assertExists()
        rule.onNodeWithText("2 / 2：データの形を新しくしています").assertExists()
        assertFalse(progress.shouldShow(999L))
    }

    /**
     * 12-S3 (design part 2, 1-3): on the device, pre-room/ goes after 30 days and 10 starts with every source done;
     * "控えから戻す" then has only the daily backups, and with none the stop screen says so.
     */
    @Test fun oncePreRoomIsDeletedTheStopScreenSaysThereIsNothingToRestoreWithoutABackup() {
        seeded()
        val preRoom = File(base, "pre-room")
        val numberFile = com.valoser.futacha.shared.state.room.MigrationNumberFile(File(base, "room-migration.number"))
        val opened = CompatDatabaseOpener(context, name, numberFile, preRoom, File(base, "db-aside"), usableSpace = { _, _ -> Long.MAX_VALUE }).open()
            as com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase.OnRoom
        val number = checkNotNull(numberFile.read())
        assertTrue(File(preRoom, "pre-room-$number.db").isFile)
        File(preRoom, "$number/history/files/history_store/manifest.json").also { it.parentFile!!.mkdirs() }.writeText("[]")
        val db = opened.database.openHelper.writableDatabase
        db.execSQL("INSERT INTO room_import(source, imported_at, rows) VALUES('history', 1, 1)")
        val sources = listOf(com.valoser.futacha.shared.state.room.compat.PreRoomCleanup.Source("history") { false })
        val day = 24L * 60 * 60 * 1000
        val outcomes = (0..10).map { start ->
            com.valoser.futacha.shared.state.room.compat.PreRoomCleanup(preRoom, sources, { 1_000L + if (start == 0) 0 else 30 * day }).runAtStart(db)
        }
        assertTrue(outcomes.last().toString(), outcomes.last() is com.valoser.futacha.shared.state.room.compat.PreRoomCleanup.Outcome.Cleaned)
        assertFalse(preRoom.exists())
        opened.close()
        val candidate = CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources)
        assertEquals(null, candidate)
        val stopped = CompatDatabases.Status.Stopped("the database was corrupt", null)
        rule.setContent { DatabaseStopScreen(stopped, retrying = false, onRetry = {}, restoreSource = candidate) }
        rule.onNodeWithTag(DATABASE_STOP_NO_BACKUP_TAG).assertExists()
        rule.onNodeWithTag(DATABASE_STOP_RESTORE_TAG).assertIsNotEnabled()
    }
}
