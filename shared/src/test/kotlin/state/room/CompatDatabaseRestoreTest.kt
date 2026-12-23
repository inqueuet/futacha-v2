package com.valoser.futacha.shared.state.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseStoppedException
import com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase
import com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import com.valoser.futacha.shared.state.room.compat.PreRoomCleanup
import java.io.File
import java.util.concurrent.Executors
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
 * 12-S1 (design part 2, 1-5): "控えから戻す" - the newest passing backup put in place under a temporary name, the
 * current file set aside (never deleted), the copy before the migration when there is no backup yet (the sources
 * moved back, the number file kept, so MigrationStamp.decide goes on to "import" and the migration runs again instead
 * of stopping), and a restore stopped at each point.
 */
@RunWith(RobolectricTestRunner::class)
class CompatDatabaseRestoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val base = File(context.noBackupFilesDir, "restore-test")
    private val preRoom = File(base, "pre-room")
    private val aside = File(base, "db-aside")
    private val backups = File(base, "db-backup")
    private val dataDir = File(base, "data")
    private val numberFile = MigrationNumberFile(File(base, "room-migration.number"))
    private val opened = mutableListOf<CompatOpenedDatabase>()
    private val cache = CompatDatabaseOpener.CACHE_TABLES

    @BeforeTest fun clean() { base.deleteRecursively(); base.mkdirs() }

    @AfterTest fun closeEverything() {
        opened.forEach { runCatching { it.close() } }
        base.deleteRecursively()
    }

    private fun resource(path: String) = File(root, "shared/src/test/resources/compat-db/$path")
    private fun statements(file: File) = file.readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }

    private fun <T> offMain(block: () -> T): T = Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause!! } finally { pool.shutdown() }
    }

    private fun seeded(name: String): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            (statements(resource("schema/14.sql")) + statements(resource("rows/14.sql"))).forEach(db::execSQL)
        }
        return file
    }

    private fun opener(name: String) = CompatDatabaseOpener(context, name, numberFile, preRoom, aside, nowMillis = { 1234L })

    private fun open(name: String): CompatOpenedDatabase = offMain { opener(name).open() }.also { opened += it }

    private fun closeAll() { opened.forEach { it.close() }; opened.clear() }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun SQLiteDatabase.scalar(sql: String): String? = rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun historyCount(file: File) = read(file) { it.scalar("SELECT COUNT(*) FROM compat_history")!!.toInt() }

    private fun backup(database: CompatOpenedDatabase, now: Long) =
        assertNotNull(offMain { CompatUserDataBackup.copy(database.writeSql(), backups, now) }).file

    private fun restore(source: CompatDatabaseRestore.Source, file: File, now: Long, checkpoint: (CompatDatabaseRestore.Point) -> Unit = {}) =
        CompatDatabaseRestore.restore(source, file, aside, preRoom, dataDir, numberFile, now, checkpoint)

    private fun stops(name: String): CompatDatabaseStoppedException {
        val error = runCatching { open(name) }.exceptionOrNull()
        return assertIs<CompatDatabaseStoppedException>(error, "expected a stop, got $error")
    }

    @Test fun theNewestPassingBackupIsPutInPlaceAndTheCurrentFileIsSetAside() {
        val name = "restore-backup.db"
        val file = seeded(name)
        val database = open(name)
        assertIs<CompatOpenedDatabase.OnRoom>(database)
        backup(database, 1_000_000L)
        val newest = backup(database, 1_000_000L + CompatUserDataBackup.INTERVAL_MILLIS)
        val historyAtBackup = historyCount(file)
        database.writeSql().execSQL("DELETE FROM compat_history")
        closeAll()
        // The number file is broken: the opening stops.
        val number = numberFile.read()!!
        numberFile.write("another-number")
        stops(name)
        numberFile.write(number)

        val source = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile))
        assertEquals(newest, source.file)
        assertTrue(CompatDatabaseRestore.warning(source).contains("失われます"))
        val currentBytes = file.readBytes()
        // An earlier restore of the same time (a clock set back) set its files aside under the plain name.
        assertTrue(aside.isDirectory || aside.mkdirs())
        val earlier = listOf("", "-wal").map { File(aside, "$name-before-restore-77$it") }.onEach { it.writeText("earlier") }
        restore(source, file, now = 77L)
        // The file that was there is kept, byte for byte, and so is the earlier one.
        assertTrue(earlier.all { it.readText() == "earlier" })
        val setAside = aside.listFiles().orEmpty().single { it !in earlier && Regex(Regex.escape(name) + "-before-restore-77-w[0-9a-z]+").matches(it.name) }
        assertTrue(setAside.readBytes().contentEquals(currentBytes))
        assertFalse(File(file.path + ".restoring").exists())
        assertEquals(number, numberFile.read(), "the number file is kept")
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file))
        cache.forEach { table -> assertEquals("0", read(file) { it.scalar("SELECT COUNT(*) FROM $table") }, table) }
    }

    @Test fun aBackupOfAnotherCreationNumberIsNotOffered() {
        val name = "restore-other-number.db"
        seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        closeAll()
        numberFile.write("not-this-database")
        assertNull(CompatDatabaseRestore.candidate(backups, preRoom, numberFile), "no backup and no copy before Room for that number")
    }

    @Test fun withoutABackupTheCopyBeforeTheMigrationComesBackAndTheMigrationRunsAgain() {
        val name = "restore-pre-room.db"
        val file = seeded(name)
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        closeAll()
        val number = numberFile.read()!!
        assertTrue(File(preRoom, "pre-room-$number.db").isFile)
        // A source moved aside by an import (later batches), kept at its path under the data directory.
        val kept = File(preRoom, "$number/history/files/history/history.json").also { it.parentFile!!.mkdirs(); it.writeText("[1]") }
        // The database is gone (set aside by hand, say): number file but no database stops.
        check(file.renameTo(File(base, "lost.db")))
        assertTrue(stops(name).reason.contains("no database"))

        val source = assertIs<CompatDatabaseRestore.Source.PreRoom>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile))
        assertEquals(number, source.creationNumber)
        assertEquals(
            "移行の前の状態に戻ります。移行の後に書かれた物（履歴・タブ・下書きなど）は失われます。オフラインのスレのキャッシュは消えます。",
            CompatDatabaseRestore.warning(source),
        )
        restore(source, file, now = 88L)
        assertEquals("[1]", File(dataDir, "files/history/history.json").readText(), "the source is back where it was")
        assertFalse(kept.exists())
        assertTrue(File(preRoom, "pre-room-$number.db").isFile, "the copy itself stays")
        assertEquals(number, numberFile.read(), "the number file is kept")
        assertEquals(14, read(file) { it.version })
        // The copy's number agrees with the file: decide goes on to import, not to a stop.
        val state = read(file) { MigrationStamp.read(it) }
        assertEquals(MigrationStamp.Decision.Import, MigrationStamp.decide(state, numberFile.read(), importVersion = 1))
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(FutachaDatabase.VERSION, read(file) { it.version })
        assertTrue(historyCount(file) > 0)
    }

    @Test fun twoSourceFilesOfOneNameInDifferentDirectoriesAreBothSetAside() {
        val name = "restore-same-names.db"
        val file = seeded(name)
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        closeAll()
        val number = numberFile.read()!!
        listOf("a", "b").forEach { dir ->
            File(preRoom, "$number/history/files/$dir/index.json").also { it.parentFile!!.mkdirs(); it.writeText("kept-$dir") }
            // Written there since: set aside before the kept file comes back, in the same millisecond as the other.
            File(dataDir, "files/$dir/index.json").also { it.parentFile!!.mkdirs(); it.writeText("current-$dir") }
        }
        check(file.renameTo(File(base, "lost-same-names.db")))
        val source = assertIs<CompatDatabaseRestore.Source.PreRoom>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile))
        restore(source, file, now = 89L)
        listOf("a", "b").forEach { dir -> assertEquals("kept-$dir", File(dataDir, "files/$dir/index.json").readText()) }
        val setAside = aside.listFiles().orEmpty().filter { it.name.contains("index.json") }
        assertEquals(setOf("current-a", "current-b"), setAside.map { it.readText() }.toSet(), "neither overwrote the other: $setAside")
        assertEquals(
            setOf("files%2Fa%2Findex.json-before-restore-89", "files%2Fb%2Findex.json-before-restore-89"),
            setAside.map { it.name }.toSet(),
        )
    }

    private var historyInPlace = false
    private val sources = listOf(PreRoomCleanup.Source("history") { historyInPlace })

    private fun markHistoryImported(database: CompatOpenedDatabase) =
        database.writeSql().execSQL("INSERT INTO ${MigrationStamp.IMPORT_TABLE}(source, imported_at, rows) VALUES('history', 1, 1)")

    /** 12-S3: what PreRoomCleanup leaves once every source was done for 30 days and 10 starts. */
    private fun preRoomCleanedUp() = check(preRoom.deleteRecursively())

    @Test fun oncePreRoomIsGoneTheBackupIsOfferedAndWithoutOneNothingIs() {
        val name = "restore-after-cleanup.db"
        val file = seeded(name)
        val database = open(name)
        markHistoryImported(database)
        backup(database, 1_000_000L)
        val historyAtBackup = historyCount(file)
        database.writeSql().execSQL("DELETE FROM compat_history")
        closeAll()
        preRoomCleanedUp()

        val source = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        assertEquals(emptySet(), source.unmarkedSources)
        restore(source, file, now = 91L)
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file))
        closeAll()
        // No backup either: nothing to offer (the stop screen says so), and nothing throws.
        check(backups.deleteRecursively())
        assertNull(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
    }

    @Test fun aBackupTakenBeforeTheHistoryMovedBringsItsMovedFilesBack() {
        val name = "restore-before-import.db"
        val file = seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        // The history is imported after the backup, and its files moved aside.
        markHistoryImported(database)
        closeAll()
        val number = numberFile.read()!!
        val kept = File(preRoom, "$number/history/files/history_store/manifest.json").also { it.parentFile!!.mkdirs(); it.writeText("[\"a\"]") }

        val source = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        assertEquals(setOf("history"), source.unmarkedSources)
        restore(source, file, now = 92L)
        assertEquals("[\"a\"]", File(dataDir, "files/history_store/manifest.json").readText(), "the history's files are back to be imported again")
        assertFalse(kept.exists())
        assertEquals("0", read(file) { it.scalar("SELECT COUNT(*) FROM ${MigrationStamp.IMPORT_TABLE}") })
    }

    @Test fun aBackupTakenBeforeTheHistoryMovedIsNotOfferedOncePreRoomIsGone() {
        val name = "restore-before-import-cleaned.db"
        seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        markHistoryImported(database)
        closeAll()
        preRoomCleanedUp()
        // Its history would come back empty: the files it needs are gone.
        assertNull(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        // With the history's files still in place (never moved), it is offered.
        historyInPlace = true
        assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
    }

    // P12-02: a compat-only user never makes the history's files, so its mark never comes; every daily backup was refused.
    @Test fun aSourceThatNeverHadFilesDoesNotRefuseTheBackupWhileTheCopyBeforeTheMigrationIsThere() {
        val name = "restore-never-had-history.db"
        val file = seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        val historyAtBackup = historyCount(file)
        database.writeSql().execSQL("DELETE FROM compat_history")
        closeAll()
        val number = numberFile.read()!!
        assertTrue(File(preRoom, "pre-room-$number.db").isFile, "the copy before the migration is still there")
        assertFalse(File(preRoom, "$number/history").exists(), "the history never had files to move")

        // Once PreRoomCleanup started (it deletes the copy first), the backup is passed over as before.
        val copy = File(preRoom, "pre-room-$number.db")
        val parked = File(base, "parked-copy.db")
        check(copy.renameTo(parked))
        assertNull(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        check(parked.renameTo(copy))

        val source = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        assertEquals(setOf("history"), source.unmarkedSources)
        restore(source, file, now = 93L)
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file), "the daily backup came back, not the copy before the migration")
        closeAll()
    }

    // Gemini 12-07 H-08: "clear all history" deleted pre-room-<number>.db at once, and every daily backup after it that
    // lacked a mark was refused for good (a compat-only user's history never gets one).
    @Test fun aBackupTakenAfterClearingAllHistoryIsOfferedThoughTheCopyBeforeTheMigrationIsGone() {
        val name = "restore-after-erase.db"
        seeded(name)
        val database = assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        val before = backup(database, 1_000_000L)
        offMain { PreRoomCleanup(preRoom, sources, { 2_000_000L }).eraseNow(database.database.openHelper.writableDatabase) }
        val number = numberFile.read()!!
        assertFalse(File(preRoom, "pre-room-$number.db").exists(), "the erase deleted the copy before the migration")
        // A backup that survived from before the erase still lacks what was erased: passed over.
        assertNull(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        check(before.delete())
        val after = backup(database, 3_000_000L)
        closeAll()
        val source = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        assertEquals(after, source.file)
        // The time of the erase goes with pre-room/ (PreRoomCleanup deletes it once every source is done).
        preRoomCleanedUp()
        assertNull(PreRoomCleanup.erasedAt(preRoom, number))
    }

    // Gemini 12-07 r2 R2-M09: a file system keeping whole seconds put a backup taken in the clear's second before it.
    @Test fun aBackupInTheSameSecondAsTheClearIsOffered() {
        val name = "restore-same-second.db"
        seeded(name)
        val database = assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        offMain { PreRoomCleanup(preRoom, sources, { 2_000_750L }).eraseNow(database.database.openHelper.writableDatabase) }
        val after = backup(database, 2_000_000L) // the same second, its milliseconds cut
        closeAll()
        val source = assertIs<CompatDatabaseRestore.Source.Backup>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources))
        assertEquals(after, source.file)
    }

    @Test fun deletingTheNumberFileInsteadWouldStop() {
        // Why the number file is kept: the copy says its number is in the file.
        val name = "restore-pre-room-no-number.db"
        val file = seeded(name)
        open(name); closeAll()
        val number = numberFile.read()!!
        val copy = File(preRoom, "pre-room-$number.db")
        val state = read(copy) { MigrationStamp.read(it) }
        assertIs<MigrationStamp.Decision.Stop>(MigrationStamp.decide(state, null, importVersion = 1))
        assertEquals(MigrationStamp.Decision.Import, MigrationStamp.decide(state, number, importVersion = 1))
        assertTrue(file.exists())
    }

    @Test fun aRestoreStoppedAtAnyPointLosesNothingAndTheNextOneFinishes() {
        // Nothing is kept aside here; a stop at each file moved back is noOpenAfterAStoppedRestoreRunsWithoutTheSourcesMovedAside.
        (CompatDatabaseRestore.Point.entries - CompatDatabaseRestore.Point.SOURCE_FILE_BACK).forEachIndexed { index, point ->
            clean()
            val name = "restore-kill-$index.db"
            val file = seeded(name)
            val database = open(name)
            backup(database, 1_000_000L)
            database.writeSql().execSQL("DELETE FROM compat_history")
            closeAll()
            val currentBytes = file.readBytes()
            val source = CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!
            val error = runCatching { restore(source, file, now = 10L + index) { if (it == point) throw IllegalStateException("killed at $point") } }
                .exceptionOrNull()
            assertEquals("killed at $point", error?.message)
            // The file that was there is at its place or set aside, whole.
            val where = listOf(file, File(aside, "$name-before-restore-${10L + index}")).filter { it.exists() && it.readBytes().contentEquals(currentBytes) }
            if (point != CompatDatabaseRestore.Point.PLACED) assertEquals(1, where.size, "$point: the current file is somewhere")
            else assertTrue(File(aside, "$name-before-restore-${10L + index}").readBytes().contentEquals(currentBytes), "$point")
            // Restore again (the stop screen offers it again) and open.
            val again = CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!
            restore(again, file, now = 100L + index)
            assertIs<CompatOpenedDatabase.OnRoom>(open(name), "$point")
            assertTrue(historyCount(file) > 0, "$point: the backup's history is back")
            assertTrue(aside.listFiles().orEmpty().any { it.readBytes().contentEquals(currentBytes) }, "$point: never deleted")
            closeAll()
        }
    }

    /**
     * Stopped at any point, at every single file moved back, with the database there or gone and the number file there or
     * lost: the next open either stops (and the restore is offered again) or opens with every source file back in its
     * place. It never opens while some are still kept aside: they would be imported as they are, as the whole history.
     */
    @Test fun noOpenAfterAStoppedRestoreRunsWithoutTheSourcesMovedAside() {
        val relatives = listOf("files/history/a.json", "files/history/b.json", "files/history/c/d.json")
        var opensAfterAStop = 0
        var stopsAfterAStop = 0
        val stopsAt = CompatDatabaseRestore.Point.entries.flatMap { point ->
            if (point == CompatDatabaseRestore.Point.SOURCE_FILE_BACK) relatives.indices.map { point to it } else listOf(point to 0)
        }
        for (fromBackup in listOf(false, true)) for (present in listOf(false, true)) for (numberLost in listOf(false, true)) {
            stopsAt.forEachIndexed { index, (point, nth) ->
                closeAll()
                clean()
                val where = "$point $nth, a backup: $fromBackup, the database there: $present, the number lost: $numberLost"
                val name = "restore-sweep-$fromBackup-$present-$numberLost-$index.db"
                val file = seeded(name)
                val database = open(name)
                if (fromBackup) backup(database, 1_000_000L)
                markHistoryImported(database)
                closeAll()
                val number = numberFile.read()!!
                fun kept(relative: String) = File(preRoom, "$number/history/$relative")
                relatives.forEach { relative -> kept(relative).also { it.parentFile!!.mkdirs(); it.writeText(relative) } }
                if (!present) CompatDatabaseRestore.companions(file).forEach { it.delete() }
                if (numberLost) check(File(base, "room-migration.number").delete())

                fun offered() = assertNotNull(CompatDatabaseRestore.candidate(backups, preRoom, numberFile, sources), where)
                var seen = 0
                val error = runCatching {
                    restore(offered(), file, now = 10L) { if (it == point && seen++ == nth) throw IllegalStateException("killed") }
                }.exceptionOrNull()
                assertEquals("killed", error?.message, where)

                val opening = runCatching { open(name) }
                fun inPlace() = relatives.all { File(dataDir, it).isFile && File(dataDir, it).readText() == it && !kept(it).exists() }
                if (opening.isSuccess && !(present && read(file) { it.scalar("SELECT COUNT(*) FROM ${MigrationStamp.IMPORT_TABLE}") } != "0")) {
                    opensAfterAStop++
                    assertTrue(inPlace(), "$where: opened without its sources")
                    assertTrue(historyCount(file) > 0, "$where: opened empty")
                } else {
                    // Stopped, or the person's own database (its import is done) opened again: the restore works as before.
                    if (opening.isFailure) { stopsAfterAStop++; assertIs<CompatDatabaseStoppedException>(opening.exceptionOrNull(), where) }
                    closeAll()
                    historyInPlace = relatives.any { File(dataDir, it).isFile }
                    restore(offered(), file, now = 20L)
                    historyInPlace = false
                    assertIs<CompatOpenedDatabase.OnRoom>(open(name), where)
                    assertTrue(inPlace(), "$where: restored again without its sources")
                }
                assertFalse(File(file.path + CompatDatabaseRestore.TEMP_SUFFIX).exists(), "$where: a copy is left to be adopted later")
                closeAll()
            }
        }
        assertTrue(opensAfterAStop > 0 && stopsAfterAStop > 0, "opened $opensAfterAStop, stopped $stopsAfterAStop")
    }

    /** Audit 2026-12-08 G01: stopped after the set-aside and before the rename, with the number file lost too. */
    @Test fun aRestoreStoppedBeforeItsRenameIsFinishedByTheNextOpenEvenWithoutTheNumberFile() {
        val name = "restore-stopped-before-rename.db"
        val file = seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        val historyAtBackup = historyCount(file)
        database.writeSql().execSQL("DELETE FROM compat_history")
        closeAll()
        val number = numberFile.read()!!
        val source = CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!
        val error = runCatching {
            restore(source, file, now = 55L) { if (it == CompatDatabaseRestore.Point.CURRENT_SET_ASIDE) throw IllegalStateException("killed") }
        }.exceptionOrNull()
        assertEquals("killed", error?.message)
        assertFalse(file.exists())
        assertTrue(File(base, "room-migration.number").delete())

        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file), "the backup's history, not a new empty file")
        assertFalse(File(file.path + ".restoring").exists())
        assertEquals(number, numberFile.read())
        closeAll()
    }

    /**
     * Phase 14 stage 1 (design 3-4): the restore the stop screen offers when the number file was lost, stopped just after
     * the restored file was put in place. The number file was written only after that rename, so the next open found a
     * file that says its number is in the file, no file, and stopped again. It is written before the rename now.
     */
    @Test fun aRestoreStoppedRightAfterItsRenameOpensWithoutTheNumberFile() {
        val name = "restore-stopped-after-rename.db"
        val file = seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        val historyAtBackup = historyCount(file)
        database.writeSql().execSQL("DELETE FROM compat_history")
        closeAll()
        val number = numberFile.read()!!
        assertTrue(File(base, "room-migration.number").delete())
        val source = CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!
        val error = runCatching {
            restore(source, file, now = 66L) { if (it == CompatDatabaseRestore.Point.PLACED) throw IllegalStateException("killed") }
        }.exceptionOrNull()
        assertEquals("killed", error?.message)

        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file), "the backup's history")
        assertEquals(number, numberFile.read())
        closeAll()
    }

    /** Audit 2026-12-08 G02: without a number only the newest copy before Room was looked at; a damaged one hid a good one. */
    @Test fun aDamagedNewestCopyBeforeRoomDoesNotHideAGoodOlderOne() {
        val name = "restore-pre-room-damaged-newest.db"
        seeded(name)
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        closeAll()
        val number = numberFile.read()!!
        val good = File(preRoom, "pre-room-$number.db")
        assertTrue(good.isFile)
        val damaged = File(preRoom, "pre-room-another-number.db").apply { writeBytes(ByteArray(4096) { 0x5A }) }
        check(damaged.setLastModified(good.lastModified() + 60_000L))
        assertTrue(File(base, "room-migration.number").delete())
        backups.listFiles().orEmpty().forEach { it.delete() }

        val source = assertIs<CompatDatabaseRestore.Source.PreRoom>(CompatDatabaseRestore.candidate(backups, preRoom, numberFile))
        assertEquals(good, source.file)
        assertEquals(number, source.creationNumber)
    }

    /**
     * External review 2026-12-08: with the database already gone (set aside as corrupt) a copy that failed part way (the
     * disk full) was the `.restoring` file, and the next open put it in place as it was. The copy is written under
     * another name and renamed only when whole; a leftover is deleted, never adopted, and the next restore finishes.
     */
    @Test fun aCopyStoppedWhileItWasWrittenIsNeverAdopted() {
        val name = "restore-copy-stopped.db"
        val file = seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        val historyAtBackup = historyCount(file)
        closeAll()
        CompatDatabaseRestore.companions(file).filter(File::exists).forEach { it.delete() }
        val source = CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!
        val copying = File(file.path + ".restoring-copy")
        val error = runCatching {
            restore(source, file, now = 77L) {
                if (it == CompatDatabaseRestore.Point.COPY_WRITTEN) {
                    // As if the copy had stopped part way: only its first page is there.
                    copying.writeBytes(copying.readBytes().copyOf(4096))
                    throw IllegalStateException("disk full")
                }
            }
        }.exceptionOrNull()
        assertEquals("disk full", error?.message)
        assertFalse(File(file.path + ".restoring").exists(), "a copy not written whole is not named as one")
        val partial = copying.readBytes()

        runCatching { open(name) }
        closeAll()
        assertFalse(copying.exists(), "the open deletes the leftover copy")
        assertFalse(file.exists() && file.readBytes().contentEquals(partial), "the part-written copy was put in place")

        CompatDatabaseRestore.companions(file).forEach { it.delete() }
        restore(CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!, file, now = 78L)
        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file))
        closeAll()
    }

    /**
     * External review 2026-12-08: the database was set aside before its -journal / -wal / -shm, so a restore stopped in
     * between left the old file's journals beside the restored copy the next open put in place. They are set aside first
     * now, and an open finishing a stopped restore sets aside any still there before the rename.
     */
    @Test fun theOldFilesJournalsAreNotLeftBesideTheRestoredCopy() {
        val name = "restore-stale-journal.db"
        val file = seeded(name)
        val database = open(name)
        backup(database, 1_000_000L)
        val historyAtBackup = historyCount(file)
        database.writeSql().execSQL("DELETE FROM compat_history")
        closeAll()
        val wal = File(file.path + "-wal")
        val journal = File(file.path + "-journal")
        val source = CompatDatabaseRestore.candidate(backups, preRoom, numberFile)!!
        val error = runCatching {
            restore(source, file, now = 88L) { if (it == CompatDatabaseRestore.Point.CURRENT_SET_ASIDE) throw IllegalStateException("killed") }
        }.exceptionOrNull()
        assertEquals("killed", error?.message)
        // What the old order left when stopped after the database itself went.
        wal.writeBytes(ByteArray(64) { 7 })
        journal.writeBytes(ByteArray(64) { 9 })

        assertIs<CompatOpenedDatabase.OnRoom>(open(name))
        assertEquals(historyAtBackup, historyCount(file))
        closeAll()
        assertTrue(File(aside, "$name-before-restore-1234-wal").readBytes().contentEquals(ByteArray(64) { 7 }), "the old -wal set aside")
        assertTrue(File(aside, "$name-before-restore-1234-journal").readBytes().contentEquals(ByteArray(64) { 9 }), "the old -journal set aside")
    }
}
