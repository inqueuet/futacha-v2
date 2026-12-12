package com.valoser.futacha.shared.classic

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseStoppedException
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S0 (design 8-3): a file at each compatibility version 1..14 with rows in every table
 * (src/test/resources/compat-db, made by tools/dev/compat-seed.py), upgraded by today's store. Reports, per version,
 * which rows each table kept, and the column order of the four tables whose shape depends on the first version.
 */
@RunWith(RobolectricTestRunner::class)
class CompatSeededUpgradeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val versions = 1..14
    private val shapeTables = listOf("compat_reply_draft", "compat_build_draft", "compat_history", "compat_catalog_preference")

    private fun resource(path: String) = File(root, "shared/src/test/resources/compat-db/$path")
    private fun statements(file: File) = file.readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }

    private fun build(name: String, version: Int, extra: List<String> = emptyList()): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            (statements(resource("schema/$version.sql")) + statements(resource("rows/$version.sql")) + extra).forEach(db::execSQL)
        }
        return file
    }

    private fun <T> read(file: File, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)

    private fun SQLiteDatabase.tables(): List<String> =
        rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata' ORDER BY name", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private fun SQLiteDatabase.columns(table: String): List<String> =
        rawQuery("PRAGMA table_info($table)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }

    /** Every row of [table], each as column -> SQL literal (quote()), so rows compare on any set of columns. */
    private fun SQLiteDatabase.rows(table: String): List<Map<String, String>> {
        val columns = columns(table)
        return rawQuery("SELECT ${columns.joinToString(",") { "quote($it)" }} FROM $table", null).use { c ->
            buildList { while (c.moveToNext()) add(columns.indices.associate { columns[it] to (c.getString(it) ?: "NULL") }) }
        }
    }

    private fun upgrade(name: String) = runBlocking {
        val store = AndroidCompatibilityStore(context, databaseName = name, currentTimeMillis = { 1_700_000_100_000L })
        try { store.initialize() } finally { store.closeForTest() }
    }

    data class TableChange(val table: String, val before: Int, val kept: Int, val after: Int)

    private fun upgradeAndCompare(version: Int): Pair<List<TableChange>, Map<String, List<String>>> {
        val name = "seed-$version.db"
        val file = build(name, version)
        val before = read(file) { db -> db.tables().associateWith { db.rows(it) } }
        upgrade(name)
        return read(file) { db ->
            // 12-S1: the store's opening sequence takes the file on to Room's version (design part 2, 1-2).
            assertEquals(FutachaDatabase.VERSION, db.version, "version $version did not reach ${FutachaDatabase.VERSION}")
            val tablesNow = db.tables()
            val changes = before.map { (table, rows) ->
                if (table !in tablesNow) return@map TableChange(table, rows.size, 0, 0)
                val now = db.rows(table)
                // Compare on the columns both sides have (an upgrade adds columns with defaults).
                val shared = (rows.firstOrNull()?.keys ?: emptySet()).intersect(db.columns(table).toSet())
                val nowKeys = now.map { row -> shared.associateWith { row.getValue(it) } }.toSet()
                TableChange(table, rows.size, rows.count { row -> shared.associateWith { row.getValue(it) } in nowKeys }, now.size)
            }
            changes to shapeTables.filter { it in db.tables() }.associateWith { db.columns(it) }
        }
    }

    @Test fun theSchemaCopiesEqualTheInstrumentedAssets() {
        versions.forEach { v ->
            assertEquals(
                File(root, "app-android/src/androidTest/assets/compatibility-schema/$v.sql").readText(),
                resource("schema/$v.sql").readText(),
                "schema/$v.sql differs from the asset; run tools/dev/compat-seed.py",
            )
        }
    }

    /**
     * Every row of every table is kept from every version. The four tables have two shapes after the upgrade (the
     * column added by ALTER goes last), decided by the first version: starting from 1, 9, 10, 13 and 14 meets every
     * combination (2026-12-04, design 8-3's table).
     */
    @Test fun everyVersionUpgradesTo14KeepingEveryRowAndTheShapesSplitByTheFirstVersion() {
        val fresh14 = build("fresh-14.db", 14).let { f -> read(f) { db -> shapeTables.associateWith { db.columns(it) } } }
        val lost = StringBuilder()
        val freshFrom = mutableMapOf<String, MutableList<Int>>()
        versions.forEach { v ->
            val (changes, shape) = upgradeAndCompare(v)
            changes.filter { it.kept != it.before || it.after != it.before }.forEach {
                lost.appendLine("v$v ${it.table}: before=${it.before} kept=${it.kept} after=${it.after}")
            }
            shape.forEach { (table, cols) ->
                if (cols == fresh14[table]) freshFrom.getOrPut(table) { mutableListOf() } += v
                else assertEquals(fresh14.getValue(table).toSet(), cols.toSet(), "v$v $table has other columns")
            }
        }
        assertEquals("", lost.toString(), "rows an upgrade did not keep")
        assertEquals(
            mapOf(
                "compat_reply_draft" to (13..14).toList(),
                "compat_build_draft" to (13..14).toList(),
                "compat_history" to (10..14).toList(),
                "compat_catalog_preference" to (9..14).toList(),
            ),
            freshFrom,
            "the first version from which each table has the fresh version-14 column order",
        )
    }

    /** 1,000 posts in one thread and 3,000 catalog items in one catalog, upgraded from 13. */
    @Test fun aLargeVersion13FileKeepsItsCachesThroughTheUpgrade() {
        val name = "seed-large-13.db"
        val file = build(
            name, 13,
            listOf(
                "WITH RECURSIVE n(i) AS (SELECT 4 UNION ALL SELECT i+1 FROM n WHERE i<1003) " +
                    "INSERT INTO compat_post(tab_key, revision, position, post_json) " +
                    "SELECT 'compat_tab.tab_key.0', 1, i, '{\"no\":' || i || ',\"text\":\"本文' || i || '😀\"}' FROM n",
                "WITH RECURSIVE n(i) AS (SELECT 4 UNION ALL SELECT i+1 FROM n WHERE i<3003) " +
                    "INSERT INTO compat_catalog_item(board_key, mode, revision, position, item_json) " +
                    "SELECT board_key, mode, revision, i, '{\"no\":' || i || '}' FROM compat_catalog_snapshot, n WHERE compat_catalog_snapshot.rowid=1",
            ),
        )
        val before = read(file) { db -> listOf("compat_post", "compat_catalog_item").associateWith { t -> db.rows(t).size } }
        assertEquals(mapOf("compat_post" to 1003, "compat_catalog_item" to 3003), before)
        upgrade(name)
        read(file) { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(before, listOf("compat_post", "compat_catalog_item").associateWith { t -> db.rows(t).size })
        }
    }

    /**
     * A file a newer build (15) left with an extra column and table. Until 12-S1 today's store accepted it as a
     * downgrade to 14 and kept both. Design part 2, 2-4 (the owner's decision, chapter 3 item 18 A): version 15 is
     * Room's now, so the store stops instead (the stop screen) and leaves the file exactly as it was. The downgrade
     * function itself (acceptCompatibilityDatabaseDowngrade) keeps its own unit test, CompatibilityDatabaseDowngradeTest;
     * CompatibilityDatabaseOpenSourceTest checks the product never calls it.
     */
    @Test fun aFileANewerBuildLeftStopsTheOpenAndIsLeftAsItWas() {
        val name = "seed-newer.db"
        val file = build(
            name, 14,
            listOf(
                "ALTER TABLE compat_history ADD COLUMN newer_column TEXT",
                "CREATE TABLE newer_table(k TEXT PRIMARY KEY NOT NULL)",
                "PRAGMA user_version=15",
            ),
        )
        val bytes = file.readBytes()
        val error = runCatching { upgrade(name) }.exceptionOrNull()
        assertTrue(error is CompatDatabaseStoppedException, "got $error")
        assertEquals(null, error.setAside)
        assertTrue(CompatDatabases.status(context, name).value is CompatDatabases.Status.Stopped)
        assertContentEquals(bytes, file.readBytes(), "the file is left as it was")
        read(file) { db ->
            assertEquals(15, db.version)
            assertEquals("newer_column", db.columns("compat_history").last())
            assertEquals(true, "newer_table" in db.tables())
            assertEquals(3, db.rows("compat_history").size)
        }
    }

}
