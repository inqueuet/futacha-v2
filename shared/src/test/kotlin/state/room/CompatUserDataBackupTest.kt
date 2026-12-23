package com.valoser.futacha.shared.state.room

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.room.history.HistoryMetaEntity
import com.valoser.futacha.shared.state.room.history.HistorySkippedEntity
import com.valoser.futacha.shared.state.room.history.HistoryTables
import com.valoser.futacha.shared.state.room.history.HistoryTombstoneEntity
import com.valoser.futacha.shared.state.room.history.toHistoryRow
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadFolderIdentityEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadMetaEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadSkippedEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadTables
import com.valoser.futacha.shared.state.room.savedthread.toSavedThreadRow
import com.valoser.futacha.shared.state.room.rowset.OwnPostEntity
import com.valoser.futacha.shared.state.room.rowset.RowSetMetaEntity
import com.valoser.futacha.shared.state.room.rowset.RowSetTables
import com.valoser.futacha.shared.state.room.rowset.WatchAlertLedgerEntity
import com.valoser.futacha.shared.state.room.rowset.WatchResultEntity
import kotlinx.serialization.json.Json
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatLegacyReason
import com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase
import com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S1 (design part 2, 1-5 and 1-3 step 2): the daily backup of the user's data - only the user's tables get rows,
 * the caches are empty, the migration's own tables come along, one transaction on the shared connection (Room's at
 * 15, today's helper's at 14), checked, written under a temporary name, two generations - a copy stopped at each
 * point, the store's once-a-day entry, and the backups in the space check.
 */
@RunWith(RobolectricTestRunner::class)
class CompatUserDataBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val preRoom = File(context.noBackupFilesDir, "pre-room")
    private val aside = File(context.noBackupFilesDir, "db-aside")
    private val backups = File(context.noBackupFilesDir, "backup-test")
    private val opened = mutableListOf<CompatOpenedDatabase>()
    private val cache = CompatDatabaseOpener.CACHE_TABLES
    private val day = CompatUserDataBackup.INTERVAL_MILLIS

    @BeforeTest fun clean() { backups.deleteRecursively() }

    @AfterTest fun closeEverything() {
        opened.forEach { runCatching { it.close() } }
        CompatDatabases.openerForTest = null
        backups.deleteRecursively()
    }

    private fun resource(path: String) = File(root, "shared/src/test/resources/compat-db/$path")
    private fun statements(file: File) = file.readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }

    private fun <T> offMain(block: () -> T): T = Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause!! } finally { pool.shutdown() }
    }

    private fun seeded(name: String, version: Int = 14): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            (statements(resource("schema/$version.sql")) + statements(resource("rows/$version.sql"))).forEach(db::execSQL)
        }
        return file
    }

    private fun opener(name: String, space: Long = Long.MAX_VALUE, backupDirectory: File? = null) = CompatDatabaseOpener(
        context, name, null, preRoom, aside, usableSpace = { _, _ -> space }, nowMillis = { 1234L }, backupDirectory = backupDirectory,
    )

    private fun open(opener: CompatDatabaseOpener): CompatOpenedDatabase = offMain { opener.open() }.also { opened += it }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun SQLiteDatabase.scalar(sql: String): String? = rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun SQLiteDatabase.names(type: String): Set<String> =
        rawQuery("SELECT name FROM sqlite_master WHERE type=? AND name NOT LIKE 'sqlite_%'", arrayOf(type))
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun count(file: File, table: String) = read(file) { it.scalar("SELECT COUNT(*) FROM \"$table\"")!!.toLong() }

    private fun attached(database: CompatOpenedDatabase): List<String> =
        database.writeSql().rawQuery("PRAGMA database_list", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }

    private fun copy(database: CompatOpenedDatabase, now: Long, checkpoint: (CompatUserDataBackup.Point) -> Unit = {}) =
        offMain { CompatUserDataBackup.copy(database.writeSql(), backups, now, checkpoint = checkpoint) }

    private val savedThread = SavedThread("7", "b", "虹裏", "題", "b__7", null, 9L, 1, 0, 0, 10L, SaveStatus.COMPLETED)

    @Test fun theBackupHasTheUsersRowsTheMigrationsTablesAndEmptyCaches() {
        val name = "backup-room.db"
        val file = seeded(name)
        val database = open(opener(name))
        assertIs<CompatOpenedDatabase.OnRoom>(database)
        // 12-S3 (design part 2, 1-5): the history tables are the user's data too.
        val historyRow = ThreadHistoryEntry("7", "b", "題", "", "may", "https://may.2chan.net/b/res/7.htm", lastVisitedEpochMillis = 9L, replyCount = 1)
            .toHistoryRow("b::7", 0L, Json)
        offMain {
            database.database.runInTransaction {
                val dao = database.database.historyDao()
                dao.insertEntries(listOf(historyRow))
                dao.insertTombstones(listOf(HistoryTombstoneEntity(HistoryTables.SIDE_APP, "b::8", 5L, 4L, null)))
                dao.setMeta(HistoryMetaEntity(HistoryTables.META_CLEARED_AT, "3"))
                dao.insertSkipped(listOf(HistorySkippedEntity(HistoryTables.SOURCE, "k", "undecodable", byteArrayOf(1, 2, 3))))
                // 12-S2 (design part 2, 1-5): and the auto-save index tables.
                val saved = database.database.savedThreadDao()
                saved.insertRows(listOf(savedThread.toSavedThreadRow("b__7", 0L)))
                saved.setMeta(SavedThreadMetaEntity(SavedThreadTables.META_TOTAL_SIZE, "10"))
                saved.putFolderIdentities(listOf(SavedThreadFolderIdentityEntity("b__8", "b::8", 12L)))
                saved.insertSkipped(listOf(SavedThreadSkippedEntity(SavedThreadTables.SOURCE, "index.json#3", "invalid", byteArrayOf(4))))
                // 12-S4 (design part 2, 1-5): and the row-set tables.
                val rows = database.database.rowSetDao()
                rows.insertOwnPosts(listOf(OwnPostEntity("b::7", "8", 1L)))
                rows.insertWatchResults(listOf(WatchResultEntity(3, "{}")))
                rows.insertLedger(listOf(WatchAlertLedgerEntity("k", 2L)))
                rows.setImportFailures(RowSetMetaEntity(RowSetTables.SOURCE_OWN_POST, 1))
            }
        }
        val result = assertNotNull(copy(database, 1_000_000L))
        val backup = result.file
        assertTrue(CompatUserDataBackup.backups(backups).single() == backup)
        assertTrue(backups.listFiles().orEmpty().none { it.name.contains(".partial") || it.name.endsWith("-journal") })
        assertEquals(listOf("ok"), read(backup) { db -> db.rawQuery("PRAGMA integrity_check", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } } })
        assertEquals(FutachaDatabase.VERSION, read(backup) { it.version })
        // Every table and index of the user's file is there; only the caches are empty.
        assertEquals(read(file) { it.names("table") } - "android_metadata", read(backup) { it.names("table") } - "android_metadata")
        assertEquals(read(file) { it.names("index") }, read(backup) { it.names("index") })
        assertTrue("room_migration_state" in read(backup) { it.names("table") } && "room_import" in read(backup) { it.names("table") })
        assertEquals(read(file) { it.scalar("SELECT creation_number FROM room_migration_state") }, read(backup) { it.scalar("SELECT creation_number FROM room_migration_state") })
        cache.forEach { table ->
            assertEquals(0, count(backup, table), table)
        }
        assertTrue(cache.any { count(file, it) > 0 }, "the fixture has cache rows to leave out")
        listOf(HistoryTables.ENTRY, HistoryTables.TOMBSTONE, HistoryTables.META, HistoryTables.SKIPPED).forEach { table ->
            assertEquals(1, count(backup, table), table)
        }
        listOf(SavedThreadTables.THREAD, SavedThreadTables.META, SavedThreadTables.FOLDER_IDENTITY, SavedThreadTables.SKIPPED).forEach { table ->
            assertEquals(1, count(backup, table), table)
        }
        listOf(RowSetTables.OWN_POST, RowSetTables.WATCH_RESULT, RowSetTables.WATCH_ALERT_LEDGER, RowSetTables.META).forEach { table ->
            assertEquals(1, count(backup, table), table)
        }
        val differences = DatabaseFingerprint.of(file).differencesFrom(DatabaseFingerprint.of(backup), withoutRows = cache + "android_metadata")
        assertEquals(emptyList(), differences)
        assertEquals(listOf("main"), attached(database) - "temp", "detached again")
        assertTrue(result.rows > 0)
    }

    @Test fun onAFileThatStaysAtFourteenTheHelpersConnectionIsUsed() {
        val name = "backup-helper.db"
        val file = seeded(name)
        val database = open(opener(name, space = 0))
        assertIs<CompatLegacyReason.NoSpace>(assertIs<CompatOpenedDatabase.OnHelper>(database).reason)
        val backup = assertNotNull(copy(database, 1_000_000L)).file
        assertEquals(14, read(backup) { it.version })
        assertEquals(emptyList(), DatabaseFingerprint.of(file).differencesFrom(DatabaseFingerprint.of(backup), withoutRows = cache + "android_metadata"))
        cache.forEach { assertEquals(0, count(backup, it), it) }
        assertEquals(listOf("main"), attached(database) - "temp")
    }

    @Test fun twoGenerationsAreKeptAndADayMustPass() {
        val name = "backup-generations.db"
        seeded(name)
        val database = open(opener(name))
        val first = assertNotNull(copy(database, 1_000_000L)).file
        val second = assertNotNull(copy(database, 1_000_000L + day)).file
        val third = assertNotNull(copy(database, 1_000_000L + 2 * day)).file
        assertEquals(listOf(third, second), CompatUserDataBackup.backups(backups))
        assertFalse(first.exists())
        third.setLastModified(5_000_000L)
        assertFalse(CompatUserDataBackup.isDue(backups, 5_000_000L + day - 1))
        assertTrue(CompatUserDataBackup.isDue(backups, 5_000_000L + day))
        assertTrue(CompatUserDataBackup.isDue(backups, 4_000_000L), "a clock set back makes it due again")
        assertTrue(CompatUserDataBackup.isDue(File(backups, "none"), 0L))
    }

    /**
     * P12-04: two backups made while the clock ran a year ahead, then the clock is right again. The new backup is kept
     * (it was deleted at once, and every start copied again), the ones from the clock ahead go, and the next start is
     * not due.
     */
    @Test fun aBackupMadeAfterTheClockWasSetBackIsKept() {
        val name = "backup-clock-back.db"
        seeded(name)
        val database = open(opener(name))
        val year = 365 * day
        val now = 1_800_000_000_000L
        assertNotNull(copy(database, now + year))
        assertNotNull(copy(database, now + year + day))
        val made = assertNotNull(copy(database, now)).file
        assertTrue(made.exists(), "the backup just made is kept")
        assertEquals(listOf(made), CompatUserDataBackup.backups(backups))
        assertFalse(CompatUserDataBackup.isDue(backups, now + 1_000L))
    }

    @Test fun aSecondBackupInTheSameSecondSortsAfterItsFirst() {
        backups.mkdirs()
        val first = File(backups, "20261206-120000.db").apply { writeText("a") }
        val second = File(backups, "20261206-120000-1.db").apply { writeText("b") }
        assertEquals(listOf(second, first), CompatUserDataBackup.backups(backups))
    }

    @Test fun aCopyStoppedAtAnyPointLeavesNoBackupThatIsNotWholeAndTheNextOneWorks() {
        val name = "backup-kill.db"
        val file = seeded(name)
        val database = open(opener(name))
        val before = DatabaseFingerprint.of(file)
        CompatUserDataBackup.Point.entries.forEachIndexed { index, point ->
            backups.deleteRecursively()
            val error = runCatching { copy(database, 1_000_000L + index) { if (it == point) throw IllegalStateException("killed at $point") } }.exceptionOrNull()
            assertEquals("killed at $point", error?.message)
            // Only a renamed file counts as a backup, and it was checked before its rename.
            val kept = CompatUserDataBackup.backups(backups)
            if (point == CompatUserDataBackup.Point.RENAMED) assertEquals(1, kept.size, "$point") else assertTrue(kept.isEmpty(), "$point: $kept")
            kept.forEach { b -> assertEquals("ok", read(b) { it.scalar("PRAGMA integrity_check") }) }
            assertEquals(listOf("main"), attached(database) - "temp", "$point: detached again")
            assertEquals(emptyList(), before.differencesFrom(DatabaseFingerprint.of(file)), "$point: the user's file is unchanged")
            // The next copy clears the leftover and works.
            val next = assertNotNull(copy(database, 1_000_000L + 100 + index)).file
            assertTrue(backups.listFiles().orEmpty().none { it.name.contains(".partial") }, "$point")
            assertEquals(emptyList(), DatabaseFingerprint.of(file).differencesFrom(DatabaseFingerprint.of(next), withoutRows = cache + "android_metadata"))
        }
    }

    @Test fun aCopyThatFailsItsCheckIsNotKept() {
        val name = "backup-corrupt-copy.db"
        seeded(name)
        val database = open(opener(name))
        val result = runCatching {
            copy(database, 1_000_000L) { point ->
                if (point == CompatUserDataBackup.Point.DETACHED) {
                    val partial = backups.listFiles()!!.single { it.name.endsWith(".partial") }
                    // Every page after the first: a b-tree page with nonsense in it.
                    java.io.RandomAccessFile(partial, "rw").use { raf ->
                        val pageSize = 4096L
                        var at = pageSize
                        while (at < raf.length()) { raf.seek(at + 8); raf.write(ByteArray(64) { 0x5a }); at += pageSize }
                    }
                }
            }
        }
        assertTrue(result.isFailure || result.getOrNull() == null, "a failing copy returns nothing")
        assertTrue(CompatUserDataBackup.backups(backups).isEmpty())
    }

    @Test fun theStoreBacksUpOnceADayUnderItsLockAndKeepsWorking() = runBlocking {
        val name = "backup-store.db"
        seeded(name)
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, forceHelperForTest = force, onSetAside = onSetAside)
        }
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val first = assertNotNull(store.backUpUserDataIfDue(backups, nowMillis = System.currentTimeMillis()))
        assertNull(store.backUpUserDataIfDue(backups, nowMillis = System.currentTimeMillis()), "not twice a day")
        store.savePreference("compat.test.after-backup", "v")
        assertEquals("v", store.loadPreference("compat.test.after-backup"))
        assertNull(read(first.file) { it.scalar("SELECT value_json FROM compat_preference WHERE key='compat.test.after-backup'") })
        store.closeForTest()
    }

    /** The indexes and the check take seconds on a large database: the store reads and writes meanwhile. */
    @Test fun theStoreIsFreeWhileTheCopyIsChecked() = runBlocking {
        val name = "backup-free.db"
        seeded(name)
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, forceHelperForTest = force, onSetAside = onSetAside)
        }
        val store = AndroidCompatibilityStore(context, databaseName = name)
        store.initialize()
        val wrote = mutableListOf<CompatUserDataBackup.Point>()
        CompatDatabases.backupCheckpointForTest = { point ->
            if (point == CompatUserDataBackup.Point.CHECKED) runBlocking {
                kotlinx.coroutines.withTimeout(5_000) { store.savePreference("compat.test.meanwhile", "v") }
                wrote += point
            }
        }
        try {
            assertNotNull(store.backUpUserDataIfDue(backups, nowMillis = System.currentTimeMillis()))
        } finally {
            CompatDatabases.backupCheckpointForTest = {}
            store.closeForTest()
        }
        assertEquals(listOf(CompatUserDataBackup.Point.CHECKED), wrote)
    }

    /** The history cleared between the steps erases the copies: the one being made does not land after it. */
    @Test fun aCopyErasedBetweenItsStepsIsNeverABackup() {
        val name = "backup-erased.db"
        seeded(name)
        val database = open(opener(name))
        for (point in listOf(CompatUserDataBackup.Point.DETACHED, CompatUserDataBackup.Point.CHECKED)) {
            backups.deleteRecursively()
            assertNull(copy(database, 1_000_000L) { if (it == point) assertTrue(backups.deleteRecursively()) }, "$point")
            assertTrue(CompatUserDataBackup.backups(backups).isEmpty(), "$point")
        }
        assertNotNull(copy(database, 2_000_000L))
    }

    @Test fun theUsersDatabaseCountsTwoBackupsInTheSpaceItNeeds() {
        val name = "backup-space.db"
        val file = seeded(name)
        val database = open(opener(name, space = 1024, backupDirectory = backups))
        val reason = assertIs<CompatLegacyReason.NoSpace>(assertIs<CompatOpenedDatabase.OnHelper>(database).reason)
        val contents = read(file) { db -> PreRoomCopy.requiredBytes(db, cache, marginBytes = 0) }
        // The copy before Room and two backups, each the contents x1.2, plus 50 MiB.
        assertEquals(3 * contents + 50L * 1024 * 1024, reason.requiredBytes)
    }

    @Test fun oldRowsWithoutAParentAreCopiedAndTheBackupIsStillMade() {
        val name = "backup-orphans.db"
        val file = seeded(name)
        // An old version left a child without its parent; the opening sequence keeps such rows (only growth stops).
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("PRAGMA foreign_keys=OFF")
            db.execSQL("INSERT INTO compat_tab_view(tab_key, profile, ordinal, added_at) SELECT 'orphan-tab', 'futacha', 0, 1 WHERE NOT EXISTS (SELECT 1 FROM compat_tab WHERE tab_key='orphan-tab')")
        }
        val database = open(opener(name))
        assertIs<CompatOpenedDatabase.OnRoom>(database)
        val backup = assertNotNull(copy(database, 1_000_000L), "a backup is made").file
        assertEquals(count(file, "compat_tab_view"), count(backup, "compat_tab_view"))
        assertEquals(listOf("main"), attached(database) - "temp", "detached again")
        assertEquals("1", database.writeSql().rawQuery("PRAGMA foreign_keys", null).use { it.moveToFirst(); it.getString(0) }, "foreign keys back on")
    }

    /** Each foreign key (child table -> parent table) of which either side is written outside the store's Mutex. */
    private fun foreignKeysOutsideTheMutex(sql: com.valoser.futacha.shared.state.classicstore.ClassicSql): List<String> {
        val tables = sql.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        return tables.flatMap { table ->
            sql.rawQuery("PRAGMA foreign_key_list(\"${table.replace("\"", "\"\"")}\")", null).use { c ->
                val parent = c.getColumnIndexOrThrow("table")
                buildList { while (c.moveToNext()) add(table to c.getString(parent)) }
            }
        }.filter { (child, parent) ->
            !CompatUserDataBackup.writtenOnlyUnderTheStoresMutex(child) || !CompatUserDataBackup.writtenOnlyUnderTheStoresMutex(parent)
        }.map { (child, parent) -> "$child -> $parent" }.distinct()
    }

    @Test fun noForeignKeyJoinsATableWrittenOutsideTheStoresMutex() {
        // The backup turns foreign keys off outside its transaction; the history, auto-save index and row-set DAOs do
        // not take the store's Mutex and can write meanwhile. A foreign key on their tables would lose its CASCADE there.
        val name = "backup-foreign-keys.db"
        seeded(name)
        val database = open(opener(name))
        assertIs<CompatOpenedDatabase.OnRoom>(database)
        val sql = database.writeSql()
        val all = sql.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        assertTrue(listOf("history_entry", "saved_thread", "own_post", "compat_tab_view").all { it in all }, "the check sees the tables: $all")
        assertEquals(emptyList(), foreignKeysOutsideTheMutex(sql))
        // The check itself finds one (the DDL runs inside a transaction that is rolled back).
        offMain {
            sql.beginTransaction()
            try {
                sql.execSQL("CREATE TABLE probe_child(id INTEGER PRIMARY KEY, thread_key TEXT REFERENCES own_post(thread_key) ON DELETE CASCADE)")
                sql.execSQL("CREATE TABLE compat_probe(id INTEGER PRIMARY KEY, thread_key TEXT REFERENCES history_entry(thread_key))")
                assertEquals(listOf("compat_probe -> history_entry", "probe_child -> own_post"), foreignKeysOutsideTheMutex(sql).sorted())
            } finally {
                sql.endTransaction()
            }
        }
        assertEquals(emptyList(), foreignKeysOutsideTheMutex(sql))
    }
}

