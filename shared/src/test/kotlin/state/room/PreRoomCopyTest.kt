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
import org.robolectric.shadows.ShadowSystemProperties

/** 12-S0 (design 8-4): the copy before Room, compared by fingerprint, on the seeded version-14 file of 8-3. */
@RunWith(RobolectricTestRunner::class)
class PreRoomCopyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val caches = setOf("compat_post", "compat_catalog_item", "compat_thread_snapshot", "compat_catalog_snapshot")

    private fun seeded14(name: String, extra: List<String> = emptyList()): File {
        fun lines(path: String) = File(root, "shared/src/test/resources/compat-db/$path").readLines()
            .map(String::trim).filter { it.isNotEmpty() && !it.startsWith("--") }.map { it.removeSuffix(";") }
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db -> (lines("schema/14.sql") + lines("rows/14.sql") + extra).forEach(db::execSQL) }
        return file
    }

    @Test fun theCopyHasTheSameFingerprintAndVersion() {
        // Holes in the rowids (deleted rows) must come back as they were.
        val source = seeded14("copy-src.db", listOf("DELETE FROM compat_ng_rule WHERE rowid=2", "INSERT INTO compat_ng_rule SELECT rule_id || '-late', kind, scope_key, normalized_value, payload_json, created_at FROM compat_ng_rule WHERE rowid=1"))
        val copy = File(context.noBackupFilesDir, "pre-room/1-copy.db")
        PreRoomCopy.copyKeepingRowids(source, copy)
        val a = DatabaseFingerprint.of(source); val b = DatabaseFingerprint.of(copy)
        assertEquals(emptyList(), a.differencesFrom(b))
        assertEquals(14, SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version })
        val indexes = { f: File -> SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT name, sql FROM sqlite_master WHERE type='index' AND sql IS NOT NULL ORDER BY name", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) + ":" + c.getString(1)) } }
        } }
        assertEquals(indexes(source), indexes(copy))
    }

    /**
     * NEW-01: the copy is written in DELETE journal mode whatever the platform's default, so no -journal is left
     * beside it. A PERSIST default (older releases, some makers) left a non-empty one, which the opener refuses on
     * every start. The source's own mode stays as it was.
     */
    @Test fun theCopyLeavesNoJournalWhateverTheDefaultMode() {
        // The platform reads its default journal mode from this property first (SQLiteGlobal.getDefaultJournalMode).
        ShadowSystemProperties.override("debug.sqlite.journalmode", "PERSIST")
        try {
            val source = seeded14("copy-journal-src.db")
            val mode = { f: File -> SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA journal_mode", null).use { it.moveToFirst(); it.getString(0) } } }
            assertEquals("persist", mode(source), "the test's platform default is PERSIST")
            val copy = File(context.noBackupFilesDir, "pre-room/journal-copy.db")
            listOf("", "-journal", "-wal", "-shm").forEach { File(copy.path + it).delete() }
            PreRoomCopy.copyKeepingRowids(source, copy)
            assertFalse(File(copy.path + "-journal").exists(), "no -journal beside the copy")
            assertFalse(File(copy.path + "-wal").exists())
            assertEquals("persist", mode(source), "the source keeps its own mode")
        } finally {
            ShadowSystemProperties.reset()
        }
    }

    @Test fun cacheTablesAreCopiedEmpty() {
        val source = seeded14("copy-cache-src.db")
        val copy = File(context.noBackupFilesDir, "pre-room/2-copy.db")
        PreRoomCopy.copyKeepingRowids(source, copy, withoutRows = caches)
        val a = DatabaseFingerprint.of(source); val b = DatabaseFingerprint.of(copy)
        assertEquals(emptyList(), a.differencesFrom(b, withoutRows = caches))
        caches.forEach { assertEquals(0L, b.tables.getValue(it).rows, it) }
        assertTrue(a.differencesFrom(b).isNotEmpty(), "the fingerprint must notice the emptied caches when not told")
    }

    @Test fun theFingerprintNoticesAChangedValueAndAnotherRowidOrder() {
        val source = seeded14("fp-src.db")
        val changed = seeded14("fp-changed.db", listOf("UPDATE compat_history SET title=title || 'x' WHERE rowid=1"))
        assertTrue(DatabaseFingerprint.of(source).differencesFrom(DatabaseFingerprint.of(changed)).any { it.startsWith("compat_history: column bytes") })
        val reordered = seeded14("fp-reordered.db", listOf("UPDATE compat_board SET rowid=rowid+100 WHERE rowid=1"))
        assertTrue(DatabaseFingerprint.of(source).differencesFrom(DatabaseFingerprint.of(reordered)).contains("compat_board: rowid order differs"))
    }

    @Test fun spaceIsCheckedBeforeCopying() {
        val source = seeded14("space-src.db")
        val required = PreRoomCopy.requiredBytes(source, minMarginBytes = 1024)
        assertTrue(required > source.length())
        assertTrue(PreRoomCopy.hasSpace(context, context.noBackupFilesDir, required))
        assertFalse(PreRoomCopy.hasSpace(context, context.noBackupFilesDir, Long.MAX_VALUE))
    }

    @Test fun pruneKeepsTheNewestWithinTheLimits() {
        val dir = File(context.noBackupFilesDir, "pre-room-prune").apply { mkdirs() }
        listOf("1000-a.db", "2000-b.db", "3000-c.db", "4000-d.db").forEach { File(dir, it).writeBytes(ByteArray(100)) }
        assertEquals(listOf("2000-b.db", "1000-a.db"), PreRoomCopy.prune(dir, keep = 2, maxBytes = 1_000).map { it.name })
        assertEquals(listOf("3000-c.db"), PreRoomCopy.prune(dir, keep = 5, maxBytes = 150).map { it.name })
        assertEquals(listOf("4000-d.db"), dir.list()!!.toList())
    }
}
