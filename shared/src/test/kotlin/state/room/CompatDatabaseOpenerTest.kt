package com.valoser.futacha.shared.state.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseStoppedException
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatLegacyReason
import com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import java.io.File
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S1 (design part 2, 1-2, 1-3 steps 1-4 and 8, 1-4, 1-7 and 2-4): the compatibility database's opening sequence
 * on real files - a new install, files below 14, at 14 and newer, the creation numbers, the space check, the copy
 * before Room, the 14 -> 15 change failing, the foreign-key check, a corrupt file on each path - and the registry
 * that shares one opened database per file.
 */
@RunWith(RobolectricTestRunner::class)
class CompatDatabaseOpenerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val numberFile = File(context.noBackupFilesDir, "opener-test.number")
    private val preRoom = File(context.noBackupFilesDir, "pre-room")
    private val aside = File(context.noBackupFilesDir, "db-aside")
    private val garbage = ByteArray(8192) { (it * 31 + 7).toByte() }
    private val opened = mutableListOf<CompatOpenedDatabase>()

    @AfterTest fun closeEverything() {
        opened.forEach { runCatching { it.close() } }
        CompatDatabases.openerForTest = null
    }

    private fun resource(path: String) = File(root, "shared/src/test/resources/compat-db/$path")
    private fun statements(file: File) = file.readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }

    private fun <T> offMain(block: () -> T): T = Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause!! } finally { pool.shutdown() }
    }

    private fun seeded(name: String, version: Int, extra: List<String> = emptyList()): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            (statements(resource("schema/$version.sql")) + statements(resource("rows/$version.sql"))).forEach(db::execSQL)
            extra.forEach(db::execSQL)
        }
        return file
    }

    private fun opener(
        name: String,
        number: MigrationNumberFile? = MigrationNumberFile(numberFile),
        space: Long = Long.MAX_VALUE,
        checkpoint: (CompatDatabaseOpener.Point) -> Unit = {},
    ) = CompatDatabaseOpener(
        context, name, number, preRoom, aside, usableSpace = { _, _ -> space }, nowMillis = { 1234L }, checkpoint = checkpoint,
    )

    private fun open(opener: CompatDatabaseOpener): CompatOpenedDatabase = offMain { opener.open() }.also { opened += it }

    private fun stopped(opener: CompatDatabaseOpener): CompatDatabaseStoppedException {
        val error = runCatching { open(opener) }.exceptionOrNull()
        assertIs<CompatDatabaseStoppedException>(error, "expected a stop, got $error")
        return error
    }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun SQLiteDatabase.scalar(sql: String): String? = rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun SQLiteDatabase.tables(): Set<String> =
        rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun creationNumber(file: File) = read(file) { it.scalar("SELECT creation_number FROM room_migration_state WHERE id=1") }

    @Test fun aNewInstallIsMadeByTodaysHelperAtFourteenThenTakenToFifteenAndOpenedByRoom() {
        val name = "opener-new.db"
        context.deleteDatabase(name)
        val result = open(opener(name))
        assertIs<CompatOpenedDatabase.OnRoom>(result)
        val file = context.getDatabasePath(name)
        read(file) { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            // The helper's own column constraints (Room's createSql has none of them): Room did not make the tables.
            assertTrue(db.scalar("SELECT sql FROM sqlite_master WHERE name='compat_board'")!!.contains("UNIQUE"))
            assertTrue(db.scalar("SELECT sql FROM sqlite_master WHERE name='compat_workspace'")!!.contains("CHECK"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM compat_workspace"))
            assertTrue(setOf("room_master_table", "room_migration_state", "room_import").all { it in db.tables() })
        }
        val number = creationNumber(file)
        assertEquals(number, numberFile.readText().trim())
        assertEquals("1", read(file) { it.scalar("SELECT number_in_file FROM room_migration_state") })
        assertTrue(File(preRoom, "pre-room-$number.db").isFile, "the copy before Room")
        assertEquals(14, read(File(preRoom, "pre-room-$number.db")) { it.version })
    }

    @Test fun roomNeverCreatesTheFile() {
        val name = "opener-room-create.db"
        context.deleteDatabase(name)
        val database = CompatDatabaseOpener.build(context, name, aside, { 1L }, {})
        val error = runCatching { offMain { database.openHelper.writableDatabase } }.exceptionOrNull()
        runCatching { database.close() }
        assertNotNull(error, "Room's onCreate must be refused")
        assertTrue(generateSequence(error) { it.cause }.any { it.message.orEmpty().contains("never created here") }, "got $error")
        val file = context.getDatabasePath(name)
        if (file.exists()) read(file) { db -> assertEquals(emptySet(), db.tables() - "android_metadata", "Room made tables") }
    }

    @Test fun filesBelowFourteenAreUpgradedByTodaysHelperThenGoToRoomKeepingTheirRows() {
        listOf(1, 9, 13).forEach { version ->
            val name = "opener-seed-$version.db"
            val file = seeded(name, version)
            val result = open(opener(name, number = null))
            assertIs<CompatOpenedDatabase.OnRoom>(result, "v$version")
            read(file) { db ->
                assertEquals(FutachaDatabase.VERSION, db.version)
                assertTrue(db.scalar("SELECT COUNT(*) FROM compat_history")!!.toInt() > 0, "v$version rows kept")
            }
        }
    }

    // FutachaDatabase is at 18 since the deletions keep their thread URL (15, 16 and 17 frozen): 19 and up is a newer build's.
    @Test fun versionNineteenAndUpStopsAndIsLeftUntouched() {
        val name = "opener-19.db"
        val file = seeded(name, 14, listOf("PRAGMA user_version=19"))
        val bytes = file.readBytes()
        val stop = stopped(opener(name))
        assertNull(stop.setAside)
        assertTrue(stop.newerFile)
        assertTrue(stop.reason.contains("version 19"), stop.reason)
        assertContentEquals(bytes, file.readBytes())
        assertFalse(numberFile.exists(), "no number is written for a file this build does not open")
    }

    @Test fun aVersionFifteenFileThisMigrationDidNotMakeStopsAndIsLeftUntouched() {
        val name = "opener-15-foreign.db"
        val file = seeded(name, 14, listOf("ALTER TABLE compat_tab ADD COLUMN future_flag INTEGER NOT NULL DEFAULT 0", "PRAGMA user_version=15"))
        val bytes = file.readBytes()
        val stop = stopped(opener(name))
        assertTrue(stop.reason.contains("without a creation number"), stop.reason)
        assertContentEquals(bytes, file.readBytes())
    }

    @Test fun aNumberFileWithoutItsDatabaseStopsAndMakesNothing() {
        val name = "opener-lost.db"
        context.deleteDatabase(name)
        numberFile.writeText("some-number")
        val stop = stopped(opener(name))
        assertTrue(stop.reason.contains("no database"), stop.reason)
        assertFalse(context.getDatabasePath(name).exists(), "no new database in place of the lost one")
    }

    @Test fun creationNumbersThatDisagreeStop() {
        val name = "opener-numbers.db"
        context.deleteDatabase(name)
        open(opener(name)).close()
        numberFile.writeText("another-number")
        val stop = stopped(opener(name))
        assertTrue(stop.reason.contains("differ"), stop.reason)
        // And a database made again under an existing number file (the old one set aside, a new one made).
        val other = "opener-numbers-2.db"
        seeded(other, 14)
        assertTrue(stopped(opener(other)).reason.contains("no creation number"))
    }

    @Test fun aStopBetweenTheNumberInTheDatabaseAndTheFileIsFinishedOnTheNextStart() {
        val name = "opener-half-number.db"
        context.deleteDatabase(name)
        val first = runCatching {
            open(opener(name, checkpoint = { if (it == CompatDatabaseOpener.Point.NUMBER_IN_DATABASE) error("killed") }))
        }.exceptionOrNull()
        assertEquals("killed", first?.message)
        assertFalse(numberFile.exists())
        assertIs<CompatOpenedDatabase.OnRoom>(open(opener(name)))
        assertEquals(creationNumber(context.getDatabasePath(name)), numberFile.readText().trim())
    }

    @Test fun notEnoughSpaceKeepsTheFileAtFourteenOnTodaysHelperAndTheNextStartTriesAgain() {
        val name = "opener-space.db"
        val file = seeded(name, 14)
        val result = open(opener(name, space = 1024))
        assertIs<CompatOpenedDatabase.OnHelper>(result)
        val reason = assertIs<CompatLegacyReason.NoSpace>(result.reason)
        // Without the caches, x1.2, plus 50 MiB.
        val contents = read(file) { db -> PreRoomCopy.requiredBytes(db, CompatDatabaseOpener.CACHE_TABLES, marginBytes = 0) }
        assertEquals(contents + 50L * 1024 * 1024, reason.requiredBytes)
        assertEquals(14, read(file) { it.version })
        assertTrue(preRoom.listFiles().orEmpty().none { it.name.startsWith("pre-room-") }, "no copy without space")
        // The store runs on the helper as before 12-S1.
        assertTrue(result.readSql().rawQuery("SELECT COUNT(*) FROM compat_board", null).use { it.moveToFirst(); it.getInt(0) } > 0)
        result.close()
        assertIs<CompatOpenedDatabase.OnRoom>(open(opener(name)))
        assertEquals(FutachaDatabase.VERSION, read(file) { it.version })
    }

    @Test fun theRequiredSpaceLeavesTheCachesOut() {
        val name = "opener-space-cache.db"
        val file = seeded(name, 14)
        val before = read(file) { PreRoomCopy.requiredBytes(it, CompatDatabaseOpener.CACHE_TABLES) }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE compat_post SET post_json = post_json || '${"x".repeat(10_000)}'")
        }
        assertEquals(before, read(file) { PreRoomCopy.requiredBytes(it, CompatDatabaseOpener.CACHE_TABLES) })
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE compat_history SET title = title || 'xxxxxxxxxx'")
        }
        assertTrue(read(file) { PreRoomCopy.requiredBytes(it, CompatDatabaseOpener.CACHE_TABLES) } > before)
    }

    @Test fun aFailedSchemaChangeStaysAtFourteenIsCountedAndRetriedNextStart() {
        val name = "opener-change-fails.db"
        val file = seeded(name, 14)
        val failing = opener(name) { if (it == CompatDatabaseOpener.Point.INSIDE_SCHEMA_CHANGE) error("disk full") }
        val result = open(failing)
        assertIs<CompatOpenedDatabase.OnHelper>(result)
        assertEquals(CompatLegacyReason.SchemaChangeFailed(1, tried = true), result.reason)
        result.close()
        read(file) { db ->
            assertEquals(14, db.version, "rolled back with the transaction")
            assertEquals("0", db.scalar("SELECT COUNT(*) FROM sqlite_master WHERE name='compat_board_canonical_url_idx'"))
            assertEquals("1", db.scalar("SELECT schema_failures FROM room_migration_state"))
        }
        assertIs<CompatOpenedDatabase.OnRoom>(open(opener(name)))
        read(file) { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals("0", db.scalar("SELECT schema_failures FROM room_migration_state"))
        }
    }

    @Test fun tenFailedSchemaChangesStopTheAutomaticRetries() {
        val name = "opener-change-ten.db"
        val file = seeded(name, 14)
        var tries = 0
        repeat(CompatDatabaseOpener.MAX_SCHEMA_FAILURES) {
            open(opener(name) { if (it == CompatDatabaseOpener.Point.INSIDE_SCHEMA_CHANGE) { tries++; error("disk full") } }).close()
        }
        val eleventh = open(opener(name) { if (it == CompatDatabaseOpener.Point.INSIDE_SCHEMA_CHANGE) tries++ })
        assertEquals(CompatLegacyReason.SchemaChangeFailed(10, tried = false), (eleventh as CompatOpenedDatabase.OnHelper).reason)
        assertEquals(10, tries)
        assertEquals(14, read(file) { it.version })
    }

    @Test fun moreRowsWithoutAParentAfterTheChangeStopAndRollBack() {
        val name = "opener-fk.db"
        // A row without a parent an old version left: it is there before, so it alone does not stop.
        val file = seeded(name, 14, listOf("PRAGMA foreign_keys=OFF", "INSERT INTO compat_catalog_dropped(board_key, thread_id, item_json, dropped_at) VALUES('gone', '1', '{}', 0)"))
        val old = open(opener(name, number = null))
        assertIs<CompatOpenedDatabase.OnRoom>(old)
        old.close()

        val other = "opener-fk-grow.db"
        val otherFile = seeded(other, 14)
        val growing = opener(other, number = null).apply {
            // Inside the change's transaction, on its own connection (foreign keys off there): what a faulty change
            // would leave behind.
            insideSchemaChangeForTest = { db ->
                db.execSQL("INSERT INTO compat_catalog_dropped(board_key, thread_id, item_json, dropped_at) VALUES('orphan', '1', '{}', 0)")
            }
        }
        val stop = stopped(growing)
        assertTrue(stop.reason.contains("without a parent"), stop.reason)
        read(otherFile) { db ->
            assertEquals(14, db.version, "rolled back")
            assertEquals("0", db.scalar("SELECT COUNT(*) FROM compat_catalog_dropped WHERE board_key='orphan'"))
        }
    }

    private fun assertSetAsideAndNothingLeft(stop: CompatDatabaseStoppedException, name: String, original: ByteArray?) {
        val setAside = assertNotNull(stop.setAside, stop.reason)
        assertTrue(setAside.isFile, "set aside at $setAside")
        assertEquals(aside, setAside.parentFile)
        original?.let { assertContentEquals(it, setAside.readBytes()) }
        assertFalse(context.getDatabasePath(name).exists(), "no (empty) file at the original path")
    }

    @Test fun aCorruptFileFoundWhenTheVersionIsReadIsSetAsideAndStops() {
        val name = "opener-corrupt-version.db"
        context.deleteDatabase(name)
        context.getDatabasePath(name).apply { parentFile!!.mkdirs(); writeBytes(garbage) }
        assertSetAsideAndNothingLeft(stopped(opener(name)), name, garbage)
    }

    @Test fun aCorruptFileFoundByTodaysHelperUpgradingItIsSetAsideAndStops() {
        val name = "opener-corrupt-helper.db"
        val file = seeded(name, 9)
        val stop = stopped(opener(name) { if (it == CompatDatabaseOpener.Point.BEFORE_HELPER) file.writeBytes(garbage) })
        assertSetAsideAndNothingLeft(stop, name, garbage)
    }

    @Test fun aCorruptFileFoundWhenRoomOpensItIsSetAsideAndStops() {
        val name = "opener-corrupt-room.db"
        val file = seeded(name, 14)
        val stop = stopped(opener(name) { if (it == CompatDatabaseOpener.Point.BEFORE_ROOM) file.writeBytes(garbage) })
        assertSetAsideAndNothingLeft(stop, name, garbage)
    }

    @Test fun aCorruptionOnAnotherThreadCannotLetTodaysHelperOpenTheMissingPathAgain() {
        val name = "opener-helper-race.db"
        seeded(name, 14)
        var lockHeldWhileSettingAside: Boolean? = null
        lateinit var opener: CompatDatabaseOpener
        opener = CompatDatabaseOpener(
            context, name, null, preRoom, aside, usableSpace = { _, _ -> 0 }, nowMillis = { 1234L },
            onSetAside = { lockHeldWhileSettingAside = Thread.holdsLock(opener.setAsideLock) },
        )
        val onHelper = assertIs<CompatOpenedDatabase.OnHelper>(open(opener))
        assertSame(opener.setAsideLock, onHelper.setAsideLock)
        val file = context.getDatabasePath(name)
        val connection = onHelper.helper.writableDatabase
        val pool = Executors.newSingleThreadExecutor()
        try {
            // This thread is the corruption: it holds the lock as the error handler does while setting the file aside.
            // The other one asks for a connection meanwhile: before, it passed the check and reopened the missing path.
            val asked = synchronized(onHelper.setAsideLock) {
                val asked = pool.submit<Result<Any>> { runCatching { onHelper.writeSql() } }
                Thread.sleep(300)
                assertFalse(asked.isDone, "the check and the open wait for the set-aside")
                java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(garbage); raf.setLength(garbage.size.toLong()) }
                assertNotNull(runCatching { connection.rawQuery("SELECT * FROM compat_preference", null).use { it.moveToFirst() } }.exceptionOrNull())
                asked
            }
            assertIs<CorruptDatabaseSetAsideException>(asked.get().exceptionOrNull())
            assertEquals(true, lockHeldWhileSettingAside, "the error handler sets the file aside under the same lock")
            assertFalse(file.exists(), "no new empty database at the set-aside file's path")
        } finally {
            pool.shutdown()
        }
    }

    /**
     * A process killed in the middle of a write transaction (TRUNCATE journal) leaves a hot -journal and a torn file.
     * Made here by copying the file and its journal while a transaction that spilled pages to the file is open.
     */
    private fun withHotJournal(name: String): Pair<File, Long> {
        val source = seeded("$name-source.db", 14)
        val file = context.getDatabasePath(name)
        val rowsBefore = read(source) { it.scalar("SELECT COUNT(*) FROM compat_preference")!!.toLong() }
        SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.rawQuery("PRAGMA journal_mode=TRUNCATE", null).use { it.moveToFirst() }
            db.execSQL("PRAGMA cache_size=1")
            db.beginTransaction()
            try {
                repeat(2_000) { db.execSQL("INSERT INTO compat_preference(key, value_json) VALUES(?, ?)", arrayOf("hot.$it", "x".repeat(500))) }
                val journal = File(source.path + "-journal")
                assertTrue(journal.length() > 0, "the transaction left a journal")
                listOf("", "-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
                source.copyTo(file, overwrite = true)
                journal.copyTo(File(file.path + "-journal"), overwrite = true)
            } finally { db.endTransaction() }
        }
        context.deleteDatabase(source.name)
        return file to rowsBefore
    }

    @Test fun aHotJournalLeftByAKilledWriteIsRolledBackOnTheFirstConnection() {
        val name = "opener-hot-journal.db"
        context.deleteDatabase(name)
        val (file, rowsBefore) = withHotJournal(name)
        val result = open(opener(name, number = null))
        assertIs<CompatOpenedDatabase.OnRoom>(result)
        result.close()
        read(file) { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(rowsBefore.toString(), db.scalar("SELECT COUNT(*) FROM compat_preference"), "the killed transaction is rolled back")
            assertEquals("ok", db.scalar("PRAGMA integrity_check"))
        }
    }

    @Test fun roomsSchemaCheckFailingStops() {
        val name = "opener-schema.db"
        context.deleteDatabase(name)
        open(opener(name)).close()
        val file = context.getDatabasePath(name)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP INDEX compat_tab_canonical_url_idx")
            it.execSQL("DELETE FROM room_master_table")
        }
        val stop = stopped(opener(name))
        assertTrue(stop.reason.contains("Room could not open"), stop.reason)
        assertNull(stop.setAside)
        assertTrue(file.exists())
    }

    // The registry and the store.

    private fun registryOpener(space: Long = Long.MAX_VALUE, checkpoint: (CompatDatabaseOpener.Point) -> Unit = {}) {
        CompatDatabases.openerForTest = { ctx, name, force, onSetAside ->
            CompatDatabaseOpener(ctx, name, null, preRoom, aside, usableSpace = { _, _ -> space }, forceHelperForTest = force, onSetAside = onSetAside, checkpoint = checkpoint)
        }
    }

    @Test fun oneOpenedDatabasePerFileSharedByItsStoresAndClosedWithTheLast() = runBlocking {
        val name = "registry-shared.db"
        context.deleteDatabase(name)
        val a = CompatDatabases.acquire(context, name, forceHelper = false)
        val b = CompatDatabases.acquire(context, name, forceHelper = false)
        assertSame(a.database, b.database)
        val room = (a.database as CompatOpenedDatabase.OnRoom).database
        a.release()
        assertTrue(room.isOpen)
        b.release()
        assertFalse(room.isOpen)
        val c = CompatDatabases.acquire(context, name, forceHelper = false)
        assertTrue(c.database !== a.database, "opened again after the last release")
        assertTrue(CompatDatabases.gate(context, name).isOpen)
        c.release()
        assertIs<CompatDatabases.Status.Open>(CompatDatabases.status(context, name).value)
        Unit
    }

    @Test fun aStopIsKeptForTheFileFailsTheGateAndIsForgottenOnRetry() = runBlocking {
        val name = "registry-stop.db"
        val file = seeded(name, 14, listOf("PRAGMA user_version=19"))
        val store = AndroidCompatibilityStore(context, databaseName = name)
        val error = runCatching { store.initialize() }.exceptionOrNull()
        assertIs<CompatDatabaseStoppedException>(error)
        assertTrue(store.loadFailed.value)
        val status = assertIs<CompatDatabases.Status.Stopped>(CompatDatabases.status(context, name).value)
        assertNull(status.setAsidePath)
        val gateError = runCatching { CompatDatabases.gate(context, name).awaitOpen() }.exceptionOrNull()
        assertIs<MigrationStoppedException>(gateError)
        assertTrue(gateError.message.orEmpty().contains("version 19"))
        assertFalse(CompatDatabases.awaitOpen(context, name, timeoutMillis = 5_000))
        // Kept: a second store does not open it either.
        assertIs<CompatDatabaseStoppedException>(runCatching { AndroidCompatibilityStore(context, databaseName = name).initialize() }.exceptionOrNull())
        // The file is fixed (here by hand) and "もう一度試す" opens it.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("PRAGMA user_version=14") }
        CompatDatabases.retry(context, name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        store.closeForTest()
    }

    @Test fun aFailureThatIsNotAStopIsForgottenAndTheNextReadTriesAgain() = runBlocking {
        val name = "registry-transient.db"
        seeded(name, 14)
        var fail = true
        registryOpener { if (it == CompatDatabaseOpener.Point.BEFORE_ROOM && fail) throw android.database.sqlite.SQLiteDiskIOException("io") }
        val store = AndroidCompatibilityStore(context, databaseName = name)
        assertIs<android.database.sqlite.SQLiteDiskIOException>(runCatching { store.initialize() }.exceptionOrNull())
        assertIs<CompatDatabases.Status.Failed>(CompatDatabases.status(context, name).value)
        fail = false
        store.retryLoading()
        assertTrue(store.isLoaded.value)
        assertIs<CompatDatabases.Status.Open>(CompatDatabases.status(context, name).value)
        store.closeForTest()
    }

    @Test fun backgroundWorkWaitsForTheGateAndGivesUpQuietlyWhenItStaysClosed() = runBlocking {
        val name = "registry-background.db"
        seeded(name, 14)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        registryOpener { if (it == CompatDatabaseOpener.Point.BEFORE_ROOM) runBlocking { release.await() } }
        CompatDatabases.start(context, name)
        assertFalse(CompatDatabases.awaitOpen(context, name, timeoutMillis = 200), "still opening: this run does nothing")
        release.complete(Unit)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        CompatDatabases.status(context, name).first { it is CompatDatabases.Status.Open }
        Unit
    }

    @Test fun aStoreOnAFileThatStaysAtFourteenWorksOnTodaysHelper() = runBlocking {
        val name = "registry-legacy.db"
        val file = seeded(name, 14)
        registryOpener(space = 0)
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        assertTrue(store.boards.first().isNotEmpty())
        store.savePreference("compat.test.k", "v")
        assertEquals("v", store.loadPreference("compat.test.k"))
        val status = assertIs<CompatDatabases.Status.Open>(CompatDatabases.status(context, name).value)
        assertFalse(status.onRoom)
        assertIs<CompatLegacyReason.NoSpace>(status.legacyReason)
        store.closeForTest()
        assertEquals(14, read(file) { it.version })
    }

    @Test fun corruptionFoundLaterOnAnOpenFileTurnsTheStatusToStopped() = runBlocking {
        val name = "registry-late-corrupt.db"
        seeded(name, 14)
        registryOpener(space = 0) // today's helper: the framework error handler's own path
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val file = context.getDatabasePath(name)
        java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(garbage); raf.setLength(garbage.size.toLong()) }
        // A read: the framework hands corruption a query finds to the error handler (a BEGIN that fails does not).
        val error = runCatching { store.loadPreference("compat.test.after") }.exceptionOrNull()
        assertNotNull(error)
        val status = assertIs<CompatDatabases.Status.Stopped>(CompatDatabases.status(context, name).value)
        assertTrue(File(status.setAsidePath!!).isFile)
        assertFalse(file.exists())
        runCatching { store.closeForTest() }
        Unit
    }

    /**
     * R-3: another caller that looks at the registry after the files were renamed aside but before the stop was
     * recorded must not take the vanished file for a replaced one and open the path again (setAsidePath was lost).
     */
    @Test fun aCallerInsideTheSetAsideWindowKeepsTheStop() = runBlocking {
        val name = "registry-set-aside-window.db"
        seeded(name, 14)
        var lookedInside = false
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, usableSpace = { _, _ -> 0L }, forceHelperForTest = force, onSetAside = { file ->
                // The files are aside already; another thread's status() and start() come now.
                CompatDatabases.status(ctx, n)
                CompatDatabases.start(ctx, n)
                lookedInside = true
                onSetAside(file)
            })
        }
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val file = context.getDatabasePath(name)
        java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(garbage); raf.setLength(garbage.size.toLong()) }
        runCatching { store.loadPreference("compat.test.window") }
        assertTrue(lookedInside)
        // A second opening started inside the window runs in the background: let it finish before looking.
        CompatDatabases.awaitOpen(context, name, timeoutMillis = 3_000)
        kotlinx.coroutines.delay(500)
        val status = assertIs<CompatDatabases.Status.Stopped>(CompatDatabases.status(context, name).value)
        assertNotNull(status.setAsidePath, "the stop keeps where the file went")
        assertTrue(File(status.setAsidePath!!).isFile)
        assertFalse(file.exists(), "nothing was opened again at the path")
        runCatching { store.closeForTest() }
        Unit
    }

    @Test fun afterALateSetAsideOnTodaysHelperAWriteMakesNoNewEmptyFile() = runBlocking {
        val name = "registry-late-corrupt-write.db"
        seeded(name, 14)
        registryOpener(space = 0)
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val file = context.getDatabasePath(name)
        java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(garbage); raf.setLength(garbage.size.toLong()) }
        assertNotNull(runCatching { store.loadPreference("compat.test.after") }.exceptionOrNull())
        assertFalse(file.exists())
        // The next write must not open a new, empty version 14 at the same path and go on writing there.
        assertNotNull(runCatching { store.savePreference("compat.test.lost", "v") }.exceptionOrNull())
        assertFalse(file.exists(), "no new empty database at the set-aside file's path")
        assertIs<CompatDatabases.Status.Stopped>(CompatDatabases.status(context, name).value)
        runCatching { store.closeForTest() }
        Unit
    }

    // P12-01: the vanished file was taken for a replaced one; the stop was dropped and the path opened again.
    @Test fun aLateSetAsideStaysStoppedWithItsPathForTheNextStatusStartAndAcquire() = runBlocking {
        val name = "registry-late-corrupt-kept.db"
        seeded(name, 14)
        registryOpener(space = 0)
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val file = context.getDatabasePath(name)
        java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(garbage); raf.setLength(garbage.size.toLong()) }
        assertNotNull(runCatching { store.loadPreference("compat.test.after") }.exceptionOrNull())
        val first = assertIs<CompatDatabases.Status.Stopped>(CompatDatabases.status(context, name).value)
        val path = assertNotNull(first.setAsidePath)
        CompatDatabases.start(context, name)
        assertEquals(first, CompatDatabases.status(context, name).value, "start() keeps the stop")
        val error = runCatching { CompatDatabases.acquire(context, name, forceHelper = false) }.exceptionOrNull()
        val stop = assertIs<CompatDatabaseStoppedException>(error, "acquire() refuses the stopped file")
        assertEquals(path, stop.setAside?.path)
        assertFalse(CompatDatabases.awaitOpen(context, name, timeoutMillis = 2_000))
        assertEquals(first, CompatDatabases.status(context, name).value, "setAsidePath is kept, not a 'file missing' stop")
        assertFalse(file.exists(), "nothing opened the path again")
        runCatching { store.closeForTest() }
        Unit
    }

    @Test fun aStartedFileStaysOpenForTheProcessWhenItsStoresReleaseIt() = runBlocking {
        val name = "registry-held.db"
        seeded(name, 14)
        var openers = 0
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            openers++
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, usableSpace = { _, _ -> 0 }, forceHelperForTest = force, onSetAside = onSetAside)
        }
        CompatDatabases.start(context, name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        // At 14 the history (and the other sources' choices) take the file and give it back at once.
        val first = CompatDatabases.acquire(context, name, forceHelper = false)
        first.release()
        val second = CompatDatabases.acquire(context, name, forceHelper = false)
        assertSame(first.database, second.database, "not closed and opened again (the 14 -> 15 attempt would run twice)")
        assertEquals(1, openers)
        second.release()
        Unit
    }

    @Test fun aReplacedFileClosesTheConnectionTheRegistryHeldAndItsNewEntryIsHeld() = runBlocking {
        val name = "registry-held-replaced.db"
        seeded(name, 14)
        var openers = 0
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            openers++
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, usableSpace = { _, _ -> 0 }, forceHelperForTest = force, onSetAside = onSetAside)
        }
        CompatDatabases.start(context, name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        val first = CompatDatabases.acquire(context, name, forceHelper = false)
        val old = assertIs<CompatOpenedDatabase.OnHelper>(first.database).helper.writableDatabase
        first.release()
        assertTrue(old.isOpen, "held for the process")
        // The file goes from under the entry; the next look-up drops the entry and its held lease. A look-up that
        // checks the file (status() hands out its flow only and reads no file, so a screen asking does no disk work).
        context.deleteDatabase(name)
        CompatDatabases.status(context, name)
        assertTrue(old.isOpen, "following the status alone does not look at the file")
        CompatDatabases.gate(context, name)
        assertFalse(old.isOpen, "the old connection is closed with the dropped entry")
        // The new file's entry is held without another start(): released by its store, it stays open.
        val second = CompatDatabases.acquire(context, name, forceHelper = false)
        second.release()
        val third = CompatDatabases.acquire(context, name, forceHelper = false)
        assertSame(second.database, third.database)
        assertEquals(2, openers)
        third.release()
        Unit
    }

    @Test fun eachAttemptAtTheChangeWritesTheCopyAnewSoWritesMadeAtFourteenAreInIt() {
        val name = "opener-copy-anew.db"
        val file = seeded(name, 14)
        open(opener(name) { if (it == CompatDatabaseOpener.Point.INSIDE_SCHEMA_CHANGE) error("disk full") }).close()
        val number = creationNumber(file)
        val copy = File(preRoom, "pre-room-$number.db")
        assertTrue(copy.isFile)
        // The start that stayed at 14 writes; the next start's attempt must copy that write too.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("INSERT INTO compat_preference(key, value_json) VALUES('written.at.14', 'v')")
        }
        assertIs<CompatOpenedDatabase.OnRoom>(open(opener(name)))
        assertEquals("1", read(copy) { it.scalar("SELECT COUNT(*) FROM compat_preference WHERE key='written.at.14'") })
        assertEquals(14, read(copy) { it.version })
        assertFalse(File(preRoom, copy.name + ".partial").exists())
    }

    @Test fun nothingOpensTheUsersFileWhileItIsBeingRestored() = runBlocking {
        val name = CompatDatabases.DEFAULT_NAME
        context.deleteDatabase(name)
        val backupFile = seeded("restore-source.db", 14)
        var openers = 0
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            openers++
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, forceHelperForTest = force, onSetAside = onSetAside)
        }
        var openedDuring: Boolean? = null
        CompatDatabases.restoreCheckpointForTest = { point ->
            // Background work (awaitOpen) and the screens (start) while the file is half restored.
            if (point == com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore.Point.TEMP_WRITTEN) {
                openedDuring = runBlocking { CompatDatabases.awaitOpen(context, name, timeoutMillis = 2_000) }
            }
        }
        try {
            CompatDatabases.restore(context, com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore.Source.Backup(backupFile, null, 1L), nowMillis = 5L)
        } finally {
            CompatDatabases.restoreCheckpointForTest = {}
        }
        assertEquals(false, openedDuring)
        assertEquals(0, openers, "the opening sequence did not run on the file being restored")
        CompatDatabases.retry(context, name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000), "opened after the restore")
        assertEquals(1, openers)
        Unit
    }

    @Test fun aNewerAppsFileIsToldApartFromOtherStops() = runBlocking {
        val newer = stopped(opener("opener-newer-19.db").also { seeded("opener-newer-19.db", 14, listOf("PRAGMA user_version=19")) })
        assertTrue(newer.newerFile)
        val name = "registry-newer.db"
        seeded(name, 14, listOf("PRAGMA user_version=19"))
        CompatDatabases.start(context, name)
        assertFalse(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        assertTrue(assertIs<CompatDatabases.Status.Stopped>(CompatDatabases.status(context, name).value).newerFile)
        // Other stops still offer the backups.
        val other = "opener-number-mismatch.db"
        context.deleteDatabase(other)
        numberFile.writeText("no-such-number")
        assertFalse(stopped(opener(other)).newerFile)
        numberFile.delete()
        Unit
    }
}

