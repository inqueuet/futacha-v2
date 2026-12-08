package com.valoser.futacha.shared.state.roomexp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S0 (design 8-2): the 16 expectations about Room, one test (or a few) each, on Robolectric's SQLite. Each opens a
 * file written by hand in SQL, as the compatibility database writes its own, with a small Room database over it.
 * The result table is in docs/v2-phase12-result.md (12-S0); part 2 of the design builds on it.
 */
@RunWith(RobolectricTestRunner::class)
class RoomExpectationsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<RoomDatabase>()

    @AfterTest fun closeAll() = opened.forEach { it.close() }

    private fun <T> offMain(block: () -> T): T = java.util.concurrent.Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } finally { pool.shutdown() }
    }

    /** A file written by the framework only, as the compatibility helper does. */
    private fun raw(name: String, version: Int, vararg sql: String): File {
        val file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        context.deleteDatabase(name)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db -> sql.forEach(db::execSQL); db.version = version }
        return file
    }

    private fun <T> rawRead(name: String, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun SQLiteDatabase.longOf(sql: String): Long = rawQuery(sql, null).use { it.moveToFirst(); it.getLong(0) }
    private fun SQLiteDatabase.names(type: String, master: String = "sqlite_master"): List<String> =
        rawQuery("SELECT name FROM $master WHERE type='$type' ORDER BY name", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    private fun SupportSQLiteDatabase.textOf(sql: String): String = query(sql).use { it.moveToFirst(); it.getString(0) }

    /** Opens [cls] over the file [name] and forces the open (and so the schema check) off the main thread. */
    private fun <T : RoomDatabase> open(cls: Class<T>, name: String, configure: RoomDatabase.Builder<T>.() -> Unit = {}): Result<T> =
        offMain {
            runCatching {
                Room.databaseBuilder(context, cls, name).apply(configure).build().also { db ->
                    opened += db
                    db.openHelper.writableDatabase
                }
            }
        }

    private fun Result<*>.assertInvalidSchema() {
        val error = exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message.orEmpty().contains("invalid schema"), "expected a schema refusal, got $error")
    }

    // 1
    @Test fun e01_columnOrderDoesNotMatter() {
        raw("e1.db", 1, "CREATE TABLE e1(a TEXT PRIMARY KEY NOT NULL, b INTEGER NOT NULL, c TEXT)")
        open(E1Db::class.java, "e1.db").getOrThrow()
    }

    // 2
    @Test fun e02_aUniqueConstraintsIndexIsNotChecked() {
        raw("e2.db", 1, "CREATE TABLE e2(board_key TEXT PRIMARY KEY NOT NULL, canonical_url TEXT UNIQUE NOT NULL)")
        open(E2Db::class.java, "e2.db").getOrThrow()
    }

    @Test fun e02_aDeclaredUniqueIndexIsNotTheConstraintsIndex() {
        raw("e2i.db", 1, "CREATE TABLE e2(board_key TEXT PRIMARY KEY NOT NULL, canonical_url TEXT UNIQUE NOT NULL)")
        open(E2IndexedDb::class.java, "e2i.db").assertInvalidSchema()
    }

    // 3
    private val e3Table = "CREATE TABLE e3(k TEXT PRIMARY KEY NOT NULL, n INTEGER NOT NULL DEFAULT 0)"
    @Test fun e03_aDefaultOnlyInTheDatabaseIsNotCompared() {
        raw("e3.db", 1, e3Table); open(E3Db::class.java, "e3.db").getOrThrow()
    }
    @Test fun e03_theSameDefaultPasses() {
        raw("e3s.db", 1, e3Table); open(E3SameDefaultDb::class.java, "e3s.db").getOrThrow()
    }
    @Test fun e03_anotherDefaultFails() {
        raw("e3o.db", 1, e3Table); open(E3OtherDefaultDb::class.java, "e3o.db").assertInvalidSchema()
    }

    // 4 and 6
    @Test fun e04_e06_aNullableIntegerKeyWithACheckIsDeclaredAsItIs() {
        raw(
            "e4.db", 1,
            "CREATE TABLE e4(singleton_id INTEGER PRIMARY KEY CHECK(singleton_id=1), selector_presentation TEXT NOT NULL)",
            "INSERT INTO e4(singleton_id, selector_presentation) VALUES(1, 'ABOVE')",
        )
        open(E4Db::class.java, "e4.db").getOrThrow()
    }

    // 5
    @Test fun e05_tablesWithNoEntityAreIgnored() {
        raw(
            "e5.db", 1,
            "CREATE TABLE e1(a TEXT PRIMARY KEY NOT NULL, b INTEGER NOT NULL, c TEXT)",
            "CREATE TABLE compat_draft(draft_key TEXT PRIMARY KEY NOT NULL, comment TEXT NOT NULL)",
        )
        assertTrue("android_metadata" in rawRead("e5.db") { it.names("table") })
        open(E1Db::class.java, "e5.db").getOrThrow()
    }

    // 7
    private val e7Sql = arrayOf("CREATE TABLE e7(k TEXT PRIMARY KEY NOT NULL, t INTEGER NOT NULL)", "CREATE INDEX e7_t_idx ON e7(t DESC)")
    @Test fun e07_theSameIndexPasses() { raw("e7.db", 1, *e7Sql); open(E7Db::class.java, "e7.db").getOrThrow() }
    @Test fun e07_anIndexOnlyInTheDatabaseFails() { raw("e7n.db", 1, *e7Sql); open(E7NoIndexDb::class.java, "e7n.db").assertInvalidSchema() }
    @Test fun e07_anotherOrderFails() { raw("e7a.db", 1, *e7Sql); open(E7AscDb::class.java, "e7a.db").assertInvalidSchema() }

    // 8
    private val e8Table = "CREATE TABLE e8(tab_key TEXT NOT NULL, revision INTEGER NOT NULL, position INTEGER NOT NULL, post_json TEXT NOT NULL, PRIMARY KEY(tab_key, revision, position))"
    @Test fun e08_aCompositeKeyInTheSameOrderPasses() { raw("e8.db", 1, e8Table); open(E8Db::class.java, "e8.db").getOrThrow() }
    /**
     * Not as expected: Room 2.8.5 does not check the order of a composite key (the column's place in the key is not
     * compared). An entity with another order opens the file, but Room would create the key in its own order on a new
     * install, so part 2 must keep the order itself (compare Room's CREATE with the file's).
     */
    @Test fun e08_aCompositeKeyInAnotherOrderIsNotNoticed() {
        raw("e8o.db", 1, e8Table)
        open(E8OtherOrderDb::class.java, "e8o.db").getOrThrow()
    }

    // 9
    private val e9Sql = arrayOf(
        "CREATE TABLE e9_board(board_key TEXT PRIMARY KEY NOT NULL)",
        "CREATE TABLE e9_tab(tab_key TEXT PRIMARY KEY NOT NULL, board_key TEXT NOT NULL, FOREIGN KEY(board_key) REFERENCES e9_board(board_key) ON DELETE CASCADE)",
    )
    @Test fun e09_theSameForeignKeyPasses() { raw("e9.db", 1, *e9Sql); open(E9Db::class.java, "e9.db").getOrThrow() }
    @Test fun e09_anotherOnDeleteFails() { raw("e9n.db", 1, *e9Sql); open(E9NoActionDb::class.java, "e9n.db").assertInvalidSchema() }

    @Test fun e09_foreignKeysAreOffDuringAMigrationAndOnAfterTheOpen() {
        raw("e9m.db", 1, *e9Sql, "INSERT INTO e9_board VALUES('b')", "INSERT INTO e9_tab VALUES('t', 'b')")
        var duringMigration = -1L
        val db = open(E9V2Db::class.java, "e9m.db") {
            addMigrations(object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    duringMigration = db.query("PRAGMA foreign_keys").use { it.moveToFirst(); it.getLong(0) }
                }
            })
        }.getOrThrow()
        assertEquals(0L, duringMigration)
        assertEquals("1", db.openHelper.writableDatabase.textOf("PRAGMA foreign_keys"))
    }

    /**
     * Not as expected: Room does not check foreign keys after a migration. An orphan a migration leaves is kept and
     * the file opens at the new version; PRAGMA foreign_key_check finds it. Part 2 runs foreign_key_check itself at
     * the end of each migration (and fails it there, inside the transaction).
     */
    @Test fun e09_anOrphanLeftByAMigrationIsNotNoticed() {
        raw("e9o.db", 1, *e9Sql)
        val db = open(E9V2Db::class.java, "e9o.db") {
            addMigrations(object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("INSERT INTO e9_tab VALUES('t', 'missing')")
            })
        }.getOrThrow()
        val orphans = db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { it.count }
        db.close()
        assertEquals(1, orphans)
        assertEquals(2L, rawRead("e9o.db") { it.longOf("PRAGMA user_version") })
        assertEquals(1L, rawRead("e9o.db") { it.longOf("SELECT COUNT(*) FROM e9_tab") })
    }

    @Test fun e09_aMigrationCanRefuseItsOwnOrphansAndLeaveTheOldVersion() {
        raw("e9r.db", 1, *e9Sql)
        val error = open(E9V2Db::class.java, "e9r.db") {
            addMigrations(object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("INSERT INTO e9_tab VALUES('t', 'missing')")
                    db.query("PRAGMA foreign_key_check").use { check(it.count == 0) { "foreign key violation after migration" } }
                }
            })
        }.exceptionOrNull()
        assertTrue(error != null && generateSequence(error) { it.cause }.any { it.message.orEmpty().contains("foreign key violation") }, "got $error")
        assertEquals(1L, rawRead("e9r.db") { it.longOf("PRAGMA user_version") })
        assertEquals(0L, rawRead("e9r.db") { it.longOf("SELECT COUNT(*) FROM e9_tab") })
    }

    // 10
    private val e10Sql = arrayOf("CREATE TABLE e10(k TEXT PRIMARY KEY NOT NULL, v TEXT NOT NULL)", "INSERT INTO e10 VALUES('keep', 'me')")
    @Test fun e10_anOlderFileWithNoMigrationIsNotOpenedAndNotDeleted() {
        val file = raw("e10.db", 1, *e10Sql)
        val error = open(E10Db::class.java, "e10.db").exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message.orEmpty().contains("migration from 1 to 2"), "got $error")
        assertTrue(file.isFile)
        assertEquals(1L, rawRead("e10.db") { it.longOf("SELECT COUNT(*) FROM e10 WHERE k='keep'") })
        assertEquals(1L, rawRead("e10.db") { it.longOf("PRAGMA user_version") })
    }

    // 11
    @Test fun e11_aNewerFileIsNotOpenedAndNotDeleted() {
        val file = raw("e11.db", 3, *e10Sql)
        val error = open(E10Db::class.java, "e11.db").exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message.orEmpty().contains("migration from 3 to 2"), "got $error")
        assertTrue(file.isFile)
        assertEquals(1L, rawRead("e11.db") { it.longOf("SELECT COUNT(*) FROM e10 WHERE k='keep'") })
        assertEquals(3L, rawRead("e11.db") { it.longOf("PRAGMA user_version") })
    }

    // 12
    private val garbage = ByteArray(8192) { (it * 31 + 7).toByte() }
    private fun garbageFile(name: String): File {
        context.deleteDatabase(name)
        return context.getDatabasePath(name).also { it.parentFile!!.mkdirs(); it.writeBytes(garbage) }
    }

    @Test fun e12_roomsDefaultDeletesACorruptFile() {
        val file = garbageFile("e12d.db")
        open(E10Db::class.java, "e12d.db").getOrThrow()
        assertFalse(file.readBytes().contentEquals(garbage), "the corrupt bytes were kept")
        assertEquals("SQLite format 3", String(file.readBytes().copyOf(15)))
    }

    /** Wraps the framework helper: on corruption, moves the file and its journals aside instead of deleting them. */
    private class SetAsideFactory(private val asideDir: File) : SupportSQLiteOpenHelper.Factory {
        var allowDataLossOnRecovery: Boolean? = null
        var corruptionCalls = 0
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
            allowDataLossOnRecovery = configuration.allowDataLossOnRecovery
            val inner = configuration.callback
            val callback = object : SupportSQLiteOpenHelper.Callback(inner.version) {
                override fun onConfigure(db: SupportSQLiteDatabase) = inner.onConfigure(db)
                override fun onCreate(db: SupportSQLiteDatabase) = inner.onCreate(db)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onUpgrade(db, oldVersion, newVersion)
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onDowngrade(db, oldVersion, newVersion)
                override fun onOpen(db: SupportSQLiteDatabase) = inner.onOpen(db)
                override fun onCorruption(db: SupportSQLiteDatabase) {
                    corruptionCalls++
                    val path = db.path ?: return
                    runCatching { db.close() }
                    asideDir.mkdirs()
                    listOf("", "-journal", "-wal", "-shm").map { File(path + it) }.filter { it.exists() }
                        .forEach { check(it.renameTo(File(asideDir, it.name))) { "could not set ${it.name} aside" } }
                    throw IllegalStateException("corrupt database set aside: $path")
                }
            }
            return FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                    .name(configuration.name).callback(callback)
                    .noBackupDirectory(configuration.useNoBackupDirectory)
                    .allowDataLossOnRecovery(false)
                    .build()
            )
        }
    }

    /**
     * The callback sets the corrupt bytes aside, but throwing there does not stop the open: the framework helper
     * catches the failure, waits 0.5 s and opens again, and with the file gone it makes a new empty database (the
     * other path the design expected; with allowDataLossOnRecovery it would delete the file instead).
     */
    @Test fun e12_aWrappedCallbackSetsTheCorruptFileAsideButTheHelperRetriesIntoAnEmptyFile() {
        garbageFile("e12w.db")
        val aside = File(context.filesDir, "aside-e12w")
        val factory = SetAsideFactory(aside)
        val db = open(E10Db::class.java, "e12w.db") { openHelperFactory(factory) }.getOrThrow()
        assertEquals(1, factory.corruptionCalls)
        assertContentEquals(garbage, File(aside, "e12w.db").readBytes())
        assertEquals(false, factory.allowDataLossOnRecovery, "Room asked the helper to delete and retry")
        assertEquals(0L, offMain { db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM e10").use { it.moveToFirst(); it.getLong(0) } })
    }

    /** Stopping is the helper's job: after a corruption was set aside, the open fails instead of using the new file. */
    private class StoppingHelper(private val inner: SupportSQLiteOpenHelper, private val factory: SetAsideFactory) : SupportSQLiteOpenHelper by inner {
        override val writableDatabase: SupportSQLiteDatabase get() = checked(inner.writableDatabase)
        override val readableDatabase: SupportSQLiteDatabase get() = checked(inner.readableDatabase)
        private fun checked(db: SupportSQLiteDatabase): SupportSQLiteDatabase {
            if (factory.corruptionCalls > 0) { inner.close(); throw IllegalStateException("database was corrupt and set aside") }
            return db
        }
    }

    @Test fun e12_aWrappedHelperSetsTheCorruptFileAsideAndStops() {
        garbageFile("e12s.db")
        val aside = File(context.filesDir, "aside-e12s")
        val setAside = SetAsideFactory(aside)
        val stopping = SupportSQLiteOpenHelper.Factory { configuration -> StoppingHelper(setAside.create(configuration), setAside) }
        val error = open(E10Db::class.java, "e12s.db") { openHelperFactory(stopping) }.exceptionOrNull()
        assertTrue(error != null && generateSequence(error) { it.cause }.any { it.message == "database was corrupt and set aside" }, "got $error")
        assertContentEquals(garbage, File(aside, "e12s.db").readBytes())
    }

    // 13
    @Test fun e13_truncateMeansThePlatformDefaultAndSecureDeleteCanBeSetOnOpen() {
        raw("e13.db", 2, *e10Sql)
        // A read-write framework connection, as the compatibility helper's (a read-only one reports another mode).
        val platform = SQLiteDatabase.openDatabase(context.getDatabasePath("e13.db").path, null, SQLiteDatabase.OPEN_READWRITE)
            .use { db -> db.rawQuery("PRAGMA journal_mode", null).use { it.moveToFirst(); it.getString(0) } }
        val db = open(E10Db::class.java, "e13.db") {
            setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) = db.query("PRAGMA secure_delete=1").use { it.moveToFirst(); Unit }
            })
        }.getOrThrow()
        val helper = db.openHelper.writableDatabase
        assertEquals(platform, helper.textOf("PRAGMA journal_mode"), "Room's TRUNCATE is not the platform's mode")
        assertEquals("1", helper.textOf("PRAGMA secure_delete"))
        println("e13 journal_mode=$platform synchronous=${helper.textOf("PRAGMA synchronous")}")
    }

    // 14
    @Test fun e14_roomAddsItsMasterTableAndOnlyTemporaryTriggers() {
        raw("e14.db", 2, *e10Sql)
        val before = rawRead("e14.db") { it.names("table") }
        val db = open(E10Db::class.java, "e14.db").getOrThrow()
        offMain {
            db.invalidationTracker.addObserver(object : InvalidationTracker.Observer("e10") {
                override fun onInvalidated(tables: Set<String>) = Unit
            })
            db.openHelper.writableDatabase.execSQL("INSERT INTO e10 VALUES('new', 'row')")
        }
        val helper = db.openHelper.writableDatabase
        val tempTriggers = helper.query("SELECT COUNT(*) FROM sqlite_temp_master WHERE type='trigger'").use { it.moveToFirst(); it.getLong(0) }
        val recursive = helper.textOf("PRAGMA recursive_triggers")
        db.close()
        val after = rawRead("e14.db") { it.names("table") }
        assertEquals((before + "room_master_table").sorted(), after.sorted(), "tables Room added to the file")
        assertEquals(emptyList(), rawRead("e14.db") { it.names("trigger") }, "Room left triggers in the file")
        println("e14 tables_added=${after - before.toSet()} temp_triggers=$tempTriggers recursive_triggers=$recursive")
    }

    // 15
    @Test fun e15_aFailedMigrationLeavesTheOldVersion() {
        raw("e15.db", 1, *e10Sql)
        val error = open(E10Db::class.java, "e15.db") {
            addMigrations(object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE extra(x TEXT)")
                    db.execSQL("UPDATE e10 SET v='changed'")
                    throw IllegalStateException("stop half way")
                }
            })
        }.exceptionOrNull()
        assertTrue(error != null && generateSequence(error) { it.cause }.any { it.message == "stop half way" }, "got $error")
        assertEquals(1L, rawRead("e15.db") { it.longOf("PRAGMA user_version") })
        assertFalse("extra" in rawRead("e15.db") { it.names("table") })
        assertEquals(1L, rawRead("e15.db") { it.longOf("SELECT COUNT(*) FROM e10 WHERE v='me'") })
    }

    // 16
    @Test fun e16_anAttachedCopyKeepsTheRowids() {
        val ddl = "CREATE TABLE e16(k TEXT PRIMARY KEY NOT NULL, v TEXT NOT NULL)"
        raw("e16.db", 14, ddl, *Array(10) { "INSERT INTO e16 VALUES('k$it', 'v$it')" }, "DELETE FROM e16 WHERE k IN ('k2','k6')", "INSERT INTO e16 VALUES('a-late', 'x')")
        val copy = context.getDatabasePath("e16-copy.db").also { it.delete() }
        // An attached file opens with the main connection's flags: without CREATE_IF_NECESSARY it cannot be created.
        SQLiteDatabase.openDatabase(context.getDatabasePath("e16.db").path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("ATTACH DATABASE ? AS copy", arrayOf(copy.path))
            db.execSQL(ddl.replace("TABLE e16", "TABLE copy.e16"))
            db.execSQL("INSERT INTO copy.e16(rowid, k, v) SELECT rowid, k, v FROM main.e16 ORDER BY rowid")
            db.execSQL("DETACH DATABASE copy")
        }
        fun rows(name: String) = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT rowid, k, v FROM e16", null).use { c -> buildList { while (c.moveToNext()) add("${c.getLong(0)}:${c.getString(1)}:${c.getString(2)}") } }
        }
        assertEquals(rows("e16.db"), rows("e16-copy.db"))
        assertTrue(rows("e16-copy.db").first().startsWith("1:"))
        assertTrue(rows("e16-copy.db").last().startsWith("11:a-late"))
    }
}
