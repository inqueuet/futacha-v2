package com.valoser.futacha.shared.state.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatSchema15
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import com.valoser.futacha.shared.state.room.history.HistoryTables
import com.valoser.futacha.shared.state.room.rowset.RowSetTables
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadTables
import java.io.File
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S1 (design part 2, 1-6): the schema gate. Each seeded compatibility file (src/test/resources/compat-db, versions
 * 1, 9, 10, 13 and 14: every combination of column orders) and a file the helper creates new is upgraded to 14 by
 * today's store, taken to 15 by [CompatSchema15] on a plain connection in one transaction, and then opened by
 * [FutachaDatabase] with no migrations. Room's schema check must pass, Room must not create anything but
 * room_master_table, must not call onCreate, and the rows must stay as they were. The primary key ordinals, which
 * Room does not check (12-S0 (8)), are compared with 14.sql.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDatabaseSchemaTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val seededVersions = listOf(1, 9, 10, 13, 14)

    private fun resource(path: String) = File(root, "shared/src/test/resources/compat-db/$path")
    private fun statements(file: File) = file.readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }

    private fun <T> offMain(block: () -> T): T = Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } finally { pool.shutdown() }
    }

    /** A seeded file at [version], as CompatSeededUpgradeTest builds it. */
    private fun seeded(name: String, version: Int): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            (statements(resource("schema/$version.sql")) + statements(resource("rows/$version.sql"))).forEach(db::execSQL)
        }
        return file
    }

    /**
     * Today's store: creates the file at 14 or upgrades it to 14, and runs its first-open repairs. Since 12-S1 the
     * store's own opening sequence goes on to 15 and Room; openWithHelperForTest keeps it on today's helper at 14, as
     * this test was written for (the 14 -> 15 step is checked here on its own).
     */
    private fun upgradeTo14(name: String) = runBlocking {
        val store = AndroidCompatibilityStore(context, databaseName = name, currentTimeMillis = { 1_700_000_100_000L })
            .apply { openWithHelperForTest = true }
        try { store.initialize() } finally { store.closeForTest() }
    }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun SQLiteDatabase.tables(): Set<String> =
        rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name", null)
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    /** Per table, column -> its place in the primary key (0 when not in it). */
    private fun SQLiteDatabase.primaryKeys(tables: Set<String>): Map<String, Map<String, Int>> = tables.associateWith { table ->
        rawQuery("PRAGMA table_info($table)", null).use { c ->
            val name = c.getColumnIndexOrThrow("name"); val pk = c.getColumnIndexOrThrow("pk")
            buildMap { while (c.moveToNext()) put(c.getString(name), c.getInt(pk)) }
        }
    }

    /** The primary keys of 14.sql, from a file made by that script alone. */
    private val expectedPrimaryKeys: Map<String, Map<String, Int>> by lazy {
        val name = "schema-14-reference.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            statements(File(root, "app-android/src/androidTest/assets/compatibility-schema/14.sql")).forEach(db::execSQL)
            db.primaryKeys(db.tables() - "android_metadata")
        }
    }

    private val schemaJson by lazy {
        JSONObject(File(root, "shared/schemas/${FutachaDatabase::class.java.name}/${FutachaDatabase.VERSION}.json").readText())
            .getJSONObject("database")
    }

    /**
     * The 14 -> 17 step as the opening sequence runs it: one transaction on a plain connection. [frozenAt]: 15 or 16
     * leaves the file as a build at that version left it (quality/identifiers/schema.txt).
     */
    private fun applySchema15(file: File, frozenAt: Int = FutachaDatabase.VERSION) {
        val statements = when (frozenAt) {
            15 -> CompatSchema15.migration14To15
            16 -> CompatSchema15.migration14To16
            17 -> CompatSchema15.migration14To17
            else -> CompatSchema15.migration14To18
        }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.beginTransaction()
            try {
                statements.forEach(db::execSQL)
                db.execSQL("PRAGMA user_version=$frozenAt")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private class Calls { var created = 0; var opened = 0; var destructive = 0 }

    /** Opens the file with Room (the opener's migrations, TRUNCATE as the design's helper) and forces the open. */
    private fun openWithRoom(name: String, calls: Calls): FutachaDatabase = offMain {
        Room.databaseBuilder(context, FutachaDatabase::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .addMigrations(CompatDatabaseOpener.MIGRATION_15_16, CompatDatabaseOpener.MIGRATION_16_17, CompatDatabaseOpener.MIGRATION_17_18)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) { calls.created++ }
                override fun onOpen(db: SupportSQLiteDatabase) { calls.opened++ }
                override fun onDestructiveMigration(db: SupportSQLiteDatabase) { calls.destructive++ }
            })
            .build()
            .also { db -> val _ = db.openHelper.writableDatabase }
    }

    /**
     * Takes [file] (already at 14) to 17, opens it with Room and checks everything; returns a line for the report.
     * [through]: to 15 or 16 as a build at that version did, and Room's migrations do the rest.
     */
    private fun checkRoomOpens(label: String, name: String, file: File, through: Int = FutachaDatabase.VERSION): String {
        val tablesAt14 = read(file) { it.tables() }
        val before = DatabaseFingerprint.of(file)
        read(file) { db -> assertEquals(14, db.version, "$label: not at 14") }

        applySchema15(file, frozenAt = through)
        if (through < FutachaDatabase.VERSION) read(file) { db ->
            assertEquals(through, db.version)
            val columns = db.rawQuery("PRAGMA table_info(compat_board)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
            assertEquals(through >= 16, "app_position" in columns, "$label: the board columns come with 16")
            val history = db.rawQuery("PRAGMA table_info(history_entry)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
            if (through <= 16) assertTrue(HISTORY_COMPAT_COLUMNS.none { it in history }, "$label: $through has no 12-S7 history columns")
            assertTrue("thread_url" !in tombstoneColumns(db), "$label: $through has no thread URL on the deletions")
        }
        val calls = Calls()
        val room = try {
            openWithRoom(name, calls)
        } catch (e: Exception) {
            throw AssertionError("$label: Room did not open the version-15 file", e)
        }
        val identity = try {
            offMain {
                room.openHelper.writableDatabase.query("SELECT identity_hash FROM room_master_table WHERE id=42")
                    .use { c -> assertTrue(c.moveToFirst(), "$label: no identity row"); c.getString(0) }
            }
        } finally {
            room.close()
        }

        assertEquals(0, calls.created, "$label: Room's onCreate ran")
        assertEquals(0, calls.destructive, "$label: Room destroyed the file")
        assertEquals(1, calls.opened, "$label: Room's onOpen")
        assertEquals(schemaJson.getString("identityHash"), identity, "$label: identity hash")

        read(file) { db ->
            assertEquals(FutachaDatabase.VERSION, db.version, "$label: user_version after Room")
            // 12-S3 (design part 2, 3-2): 14 -> 15 makes the history tables (empty); Room adds room_master_table only.
            // 12-S2 (4-2): and the auto-save index tables (empty). 12-S4 (5): and the row-set tables (empty).
            assertEquals(setOf("room_master_table") + ADDED_TABLES, db.tables() - tablesAt14, "$label: tables 15 and Room added")
            ADDED_TABLES.forEach { table ->
                assertEquals(0L, db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getLong(0) }, "$label: $table not empty")
            }
            assertEquals(expectedHistoryPrimaryKeys, db.primaryKeys(HISTORY_TABLES), "$label: history primary key ordinals")
            assertEquals(expectedSavedThreadPrimaryKeys, db.primaryKeys(SAVED_THREAD_TABLES), "$label: auto-save index primary key ordinals")
            assertEquals(expectedRowSetPrimaryKeys, db.primaryKeys(ROW_SET_TABLES), "$label: row-set primary key ordinals")
            assertEquals(emptySet(), tablesAt14 - db.tables(), "$label: tables that went away")
            val indexes = db.rawQuery("SELECT name FROM sqlite_master WHERE type='index' AND name LIKE '%canonical_url_idx'", null)
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
            assertEquals(setOf("compat_board_canonical_url_idx", "compat_tab_canonical_url_idx"), indexes, "$label: 14->15 indexes")
            // 12-S6: compat_board gains the AppState list's columns (none of them in the primary key).
            val withBoardColumns = expectedPrimaryKeys + ("compat_board" to expectedPrimaryKeys.getValue("compat_board") + BOARD_COLUMNS.associateWith { 0 })
            assertEquals(withBoardColumns, db.primaryKeys(expectedPrimaryKeys.keys), "$label: primary key ordinals differ from 14.sql")
            assertEquals(emptyList(), db.rawQuery("PRAGMA foreign_key_check", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }, "$label: foreign key violations")
        }

        val after = DatabaseFingerprint.of(file)
        // 12-S6: the rows keep every old column as it was; the AppState list's columns hold their defaults (each row
        // in としあき(仮)'s list, none in the AppState list until the board import).
        val afterWithoutRoom = DatabaseFingerprint((after.tables - "room_master_table" - ADDED_TABLES).mapValues { (name, table) ->
            if (name == "compat_board") table.copy(columnBytes = table.columnBytes - BOARD_COLUMNS) else table
        })
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            // 12-S7: the history columns come empty (the rows come from the import, design 5).
            val history = db.rawQuery("PRAGMA table_info(history_entry)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
            assertTrue(history.containsAll(HISTORY_COMPAT_COLUMNS), "$label: the 12-S7 history columns")
            assertTrue("thread_url" in tombstoneColumns(db), "$label: version 18's thread URL on the deletions")
        }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val notDefault = db.rawQuery(
                "SELECT COUNT(*) FROM compat_board WHERE compat_listed <> 1 OR app_position IS NOT NULL OR app_id IS NOT NULL " +
                    "OR app_name IS NOT NULL OR app_url IS NOT NULL OR app_category <> '' OR app_description <> '' OR app_pinned <> 0", null
            ).use { it.moveToFirst(); it.getLong(0) }
            assertEquals(0L, notDefault, "$label: the new board columns hold their defaults")
        }
        assertEquals(emptyList(), afterWithoutRoom.differencesFrom(before), "$label: rows changed")
        val rows = before.tables.values.sumOf { it.rows }
        return "$label tables=${tablesAt14.size} rows=$rows identity=$identity"
    }

    @Test fun everySeededVersionUpgradedTo15OpensWithRoomUnchanged() {
        val report = seededVersions.map { v ->
            val name = "room15-seed-$v.db"
            val file = seeded(name, v)
            upgradeTo14(name)
            checkRoomOpens("v$v", name, file)
        }
        println("FutachaDatabaseSchemaTest\n" + report.joinToString("\n"))
    }

    @Test fun aFileTheHelperCreatesOpensWithRoomUnchanged() {
        val name = "room15-new.db"
        context.deleteDatabase(name)
        upgradeTo14(name)
        println("FutachaDatabaseSchemaTest " + checkRoomOpens("new", name, context.getDatabasePath(name)))
    }

    /**
     * The owner's check (2026-12-07): the 12-S6 columns had gone into 14 -> 15 at the same version 15, so a device a
     * build at 15 had moved would never get them. 15 is frozen now and 16 adds them: a file a build at 15 left (its
     * rows in it) reaches the same 16 through Room's migration, every row as it was.
     */
    @Test fun aFileABuildAt15MovedReaches16WithItsRowsAsTheyWere() {
        val name = "room15-moved-by-15.db"
        val file = seeded(name, 14)
        upgradeTo14(name)
        println("FutachaDatabaseSchemaTest " + checkRoomOpens("moved-by-15", name, file, through = 15))
    }

    /** 12-S7 (design 7): a file a build at 16 left reaches 17 through Room's migration 16 -> 17, every row as it was. */
    @Test fun aFileABuildAt16MovedReaches17WithItsRowsAsTheyWere() {
        val name = "room15-moved-by-16.db"
        val file = seeded(name, 14)
        upgradeTo14(name)
        println("FutachaDatabaseSchemaTest " + checkRoomOpens("moved-by-16", name, file, through = 16))
    }

    /** A file a build at 17 left reaches 18 through Room's migration 17 -> 18, every row as it was. */
    @Test fun aFileABuildAt17MovedReaches18WithItsRowsAsTheyWere() {
        val name = "room15-moved-by-17.db"
        val file = seeded(name, 14)
        upgradeTo14(name)
        println("FutachaDatabaseSchemaTest " + checkRoomOpens("moved-by-17", name, file, through = 17))
    }

    /** A deletion kept at 17 is still there at 18, with no thread URL (none is guessed): it matches by its key alone. */
    @Test fun aDeletionKeptAt17StaysAt18WithoutAThreadUrl() {
        val name = "room17-deletion.db"
        val file = seeded(name, 14)
        upgradeTo14(name)
        applySchema15(file, frozenAt = 17)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO history_tombstone (side, identity, deleted_at, last_visited_at) VALUES ('app', 'b::123', 50, 40)")
        }
        openWithRoom(name, Calls()).let { room ->
            try { offMain { room.openHelper.writableDatabase.query("SELECT 1").use { it.moveToFirst() } } } finally { room.close() }
        }
        read(file) { db ->
            db.rawQuery("SELECT side, identity, deleted_at, last_visited_at, thread_url FROM history_tombstone", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(listOf("app", "b::123", "50", "40"), (0..3).map(c::getString))
                assertTrue(c.isNull(4), "no thread URL is guessed for a deletion kept before")
                assertTrue(!c.moveToNext())
            }
        }
    }

    private fun tombstoneColumns(db: SQLiteDatabase): Set<String> =
        db.rawQuery("PRAGMA table_info(history_tombstone)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }

    /** Version 17 as quality/identifiers/schema.txt records it (18 adds the deletions' thread URL; 17 is never changed). */
    @Test fun version17sExportedSchemaIsFrozen() {
        val json = File(root, "shared/schemas/${FutachaDatabase::class.java.name}/17.json")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(json.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("96f46bef10dd1ef2e6eba7fce797ad5609eebbfd95953a612a22c8e12f3d8618", digest)
        assertEquals(17, JSONObject(json.readText()).getJSONObject("database").getInt("version"))
        assertTrue(FutachaDatabase.VERSION > 17)
        assertEquals(CompatSchema15.migration14To17 + CompatSchema15.migration17To18, CompatSchema15.migration14To18)
        assertTrue(CompatSchema15.migration14To17.none { "`thread_url`" in it }, "14 -> 17 is as it was")
    }

    /** Version 15 as quality/identifiers/schema.txt records it; a change to 15.json is a new version, never 15 again. */
    @Test fun version15sExportedSchemaIsFrozen() {
        val json = File(root, "shared/schemas/${FutachaDatabase::class.java.name}/15.json")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(json.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("bbb671d48318ce8abddb2a9ce08681076f69a8a93cb680e4b837ab22b52d208c", digest)
        assertEquals(15, JSONObject(json.readText()).getJSONObject("database").getInt("version"))
        assertTrue(FutachaDatabase.VERSION > 15)
        assertEquals(CompatSchema15.migration14To15 + CompatSchema15.migration15To16, CompatSchema15.migration14To16)
        assertTrue(CompatSchema15.migration14To15.none { "compat_board ADD COLUMN" in it }, "14 -> 15 is as it was")
    }

    /** Version 16 as quality/identifiers/schema.txt records it (12-S7 adds 17; 16 is never changed again). */
    @Test fun version16sExportedSchemaIsFrozen() {
        val json = File(root, "shared/schemas/${FutachaDatabase::class.java.name}/16.json")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(json.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("d29d7d9c1a1111276ae9bd74db1e408e0eeabb98870cc515e8652234ee49ddb7", digest)
        assertEquals(16, JSONObject(json.readText()).getJSONObject("database").getInt("version"))
        assertTrue(FutachaDatabase.VERSION > 16)
        assertEquals(CompatSchema15.migration14To16 + CompatSchema15.migration16To17, CompatSchema15.migration14To17)
        assertTrue(CompatSchema15.migration14To16.none { "history_entry` ADD COLUMN" in it || "history_position" in it }, "14 -> 16 is as it was")
    }

    /**
     * The check above really runs on this path: a version-15 file without the 14 -> 15 indexes is refused (Room's
     * check sees the named indexes, not the column UNIQUE's own), nothing is created and room_master_table is not added.
     */
    @Test fun aFileAt15WithoutTheNewIndexesIsRefused() {
        val name = "room15-no-index.db"
        val file = seeded(name, 14)
        upgradeTo14(name)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("PRAGMA user_version=${FutachaDatabase.VERSION}") }
        val tablesBefore = read(file) { it.tables() }
        val calls = Calls()
        val error = runCatching { openWithRoom(name, calls).close() }.exceptionOrNull()
        assertTrue(
            error != null && generateSequence(error) { it.cause }.any { it.message.orEmpty().contains("invalid schema") },
            "expected a schema refusal, got $error",
        )
        assertEquals(0, calls.created)
        assertEquals(tablesBefore, read(file) { it.tables() })
    }

    /**
     * The reference itself: 21 compatibility entity tables plus compat_draft, and the composite keys in 14.sql's order.
     * 12-S3 (design part 2, 3-2): the 4 history tables are entities too; they are not in 14.sql and are checked below.
     * 12-S2 (4-2): so are the 4 auto-save index tables.
     */
    @Test fun theReferenceKeysAreThoseOf14Sql() {
        val allEntityTables = (0 until schemaJson.getJSONArray("entities").length())
            .map { schemaJson.getJSONArray("entities").getJSONObject(it).getString("tableName") }.toSet()
        assertEquals(HISTORY_TABLES, allEntityTables.filterTo(HashSet()) { it.startsWith("history_") })
        assertEquals(SAVED_THREAD_TABLES, allEntityTables.filterTo(HashSet()) { it.startsWith("saved_thread") })
        assertEquals(ROW_SET_TABLES, allEntityTables.filterTo(HashSet()) { it in ROW_SET_TABLES })
        val entityTables = allEntityTables - ADDED_TABLES
        assertEquals(21, entityTables.size)
        assertEquals(entityTables + "compat_draft", expectedPrimaryKeys.keys)
        fun keyOf(table: String) = expectedPrimaryKeys.getValue(table).filterValues { it > 0 }.entries.sortedBy { it.value }.map { it.key }
        assertEquals(listOf("tab_key", "revision", "position"), keyOf("compat_post"))
        assertEquals(listOf("board_key", "mode", "revision", "position"), keyOf("compat_catalog_item"))
        assertEquals(listOf("surface", "command_key"), keyOf("compat_toolbar"))
        // Room's own key order for each table is the same as the file's.
        (0 until schemaJson.getJSONArray("entities").length()).map { schemaJson.getJSONArray("entities").getJSONObject(it) }
            .filter { it.getString("tableName") !in ADDED_TABLES }.forEach { e ->
            val roomKey = e.getJSONObject("primaryKey").getJSONArray("columnNames").let { a -> (0 until a.length()).map(a::getString) }
            assertEquals(keyOf(e.getString("tableName")), roomKey, "${e.getString("tableName")}: Room's key order")
        }
    }

    /**
     * 12-S3 (design part 2, 3-2): the history tables the 14 -> 15 step makes are Room's own SQL - CompatSchema15's
     * statements are the exported 15.json's createSql, table and index for index - so the two cannot drift apart.
     */
    @Test fun theHistoryTablesAre15JsonsSql() {
        // 15.json itself (frozen): 12-S7's version 17 adds columns and history_position by ALTER/CREATE afterwards.
        val frozen15 = JSONObject(File(root, "shared/schemas/${FutachaDatabase::class.java.name}/15.json").readText()).getJSONObject("database")
        val entities = (0 until frozen15.getJSONArray("entities").length()).map { frozen15.getJSONArray("entities").getJSONObject(it) }
            .filter { it.getString("tableName") in HISTORY_TABLES - HistoryTables.POSITION }
        val fromJson = entities.flatMap { e ->
            val table = e.getString("tableName")
            val indices = e.optJSONArray("indices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("createSql") } }.orEmpty()
            (listOf(e.getString("createSql")) + indices).map { it.replace(TABLE_NAME_PLACEHOLDER, table) }
        }
        assertEquals(fromJson.toSet(), HistoryTables.createStatements.toSet())
        assertEquals(fromJson.size, HistoryTables.createStatements.size)
        assertTrue(CompatSchema15.migration14To15.containsAll(HistoryTables.createStatements))
    }

    /** 12-S2 (design part 2, 4-2): the auto-save index tables likewise are 15.json's SQL. */
    @Test fun theAutoSaveIndexTablesAre15JsonsSql() {
        val entities = (0 until schemaJson.getJSONArray("entities").length()).map { schemaJson.getJSONArray("entities").getJSONObject(it) }
            .filter { it.getString("tableName") in SAVED_THREAD_TABLES }
        val fromJson = entities.flatMap { e ->
            val table = e.getString("tableName")
            val indices = e.optJSONArray("indices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("createSql") } }.orEmpty()
            (listOf(e.getString("createSql")) + indices).map { it.replace(TABLE_NAME_PLACEHOLDER, table) }
        }
        assertEquals(fromJson.toSet(), SavedThreadTables.createStatements.toSet())
        assertEquals(fromJson.size, SavedThreadTables.createStatements.size)
        assertTrue(CompatSchema15.migration14To15.containsAll(SavedThreadTables.createStatements))
    }

    private val expectedHistoryPrimaryKeys: Map<String, Map<String, Int>> by lazy { primaryKeysOf(HISTORY_TABLES) }

    private val expectedSavedThreadPrimaryKeys: Map<String, Map<String, Int>> by lazy { primaryKeysOf(SAVED_THREAD_TABLES) }

    private val expectedRowSetPrimaryKeys: Map<String, Map<String, Int>> by lazy { primaryKeysOf(ROW_SET_TABLES) }

    /**
     * 12-S4 (design part 2, 5): the row-set tables are 15.json's SQL too, but for watch_result's CHECK on the slot
     * (5-2: 0..499), which the 14 -> 15 change writes and Room's SQL does not have (Room does not compare it).
     */
    @Test fun theRowSetTablesAre15JsonsSqlButForTheSlotCheck() {
        val entities = (0 until schemaJson.getJSONArray("entities").length()).map { schemaJson.getJSONArray("entities").getJSONObject(it) }
            .filter { it.getString("tableName") in ROW_SET_TABLES }
        val fromJson = entities.flatMap { e ->
            val table = e.getString("tableName")
            val indices = e.optJSONArray("indices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("createSql") } }.orEmpty()
            (listOf(e.getString("createSql")) + indices).map { it.replace(TABLE_NAME_PLACEHOLDER, table) }
        }
        val written = RowSetTables.createStatements.map { it.replace(RowSetTables.WATCH_RESULT_CHECK, "") }
        assertEquals(1, RowSetTables.createStatements.count { RowSetTables.WATCH_RESULT_CHECK in it })
        assertEquals(fromJson.toSet(), written.toSet())
        assertEquals(fromJson.size, written.size)
        assertTrue(CompatSchema15.migration14To15.containsAll(RowSetTables.createStatements))
    }

    private fun primaryKeysOf(tables: Set<String>): Map<String, Map<String, Int>> {
        val entities = (0 until schemaJson.getJSONArray("entities").length()).map { schemaJson.getJSONArray("entities").getJSONObject(it) }
            .filter { it.getString("tableName") in tables }
        return entities.associate { e ->
            val key = e.getJSONObject("primaryKey").getJSONArray("columnNames").let { a -> (0 until a.length()).map(a::getString) }
            val fields = e.getJSONArray("fields").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("columnName") } }
            e.getString("tableName") to fields.associateWith { column -> key.indexOf(column) + 1 }
        }
    }

    private companion object {
        val HISTORY_TABLES = setOf(HistoryTables.ENTRY, HistoryTables.TOMBSTONE, HistoryTables.META, HistoryTables.SKIPPED, HistoryTables.POSITION)
        /** 12-S7 (design 2-1): としあき(仮)'s columns on history_entry, version 17. */
        val HISTORY_COMPAT_COLUMNS = listOf(
            "compat_url", "compat_original_url", "compat_board_key", "compat_board_name", "compat_thread_no", "compat_title",
            "compat_thumbnail_url", "compat_reply_count", "compat_content_updated_at", "compat_last_visited_at", "compat_orphan",
        )
        val SAVED_THREAD_TABLES = setOf(SavedThreadTables.THREAD, SavedThreadTables.META, SavedThreadTables.FOLDER_IDENTITY, SavedThreadTables.SKIPPED)
        /** The tables 14 -> 15 makes besides the two indexes. */
        val ROW_SET_TABLES = setOf(RowSetTables.OWN_POST, RowSetTables.WATCH_RESULT, RowSetTables.WATCH_ALERT_LEDGER, RowSetTables.META)
        val ADDED_TABLES = HISTORY_TABLES + SAVED_THREAD_TABLES + ROW_SET_TABLES
        val BOARD_COLUMNS = listOf("compat_listed", "app_position", "app_id", "app_name", "app_url", "app_category", "app_description", "app_pinned")
        const val TABLE_NAME_PLACEHOLDER = "\${TABLE_NAME}"
    }
}
