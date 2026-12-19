package com.valoser.futacha.shared.state.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatLegacyReason
import com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress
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
 * 12-S1 (design part 2, 1-3's table): after 10 failed changes to 15 the automatic retries stop; the settings'
 * "もう一度試す" resets the count on the open file so the next start tries again.
 */
@RunWith(RobolectricTestRunner::class)
class CompatSchemaFailureResetTest {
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
        CompatDatabases.resetSchemaFailuresCheckpointForTest = {}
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

    @Test fun tenFailedChangesStopTheRetriesUntilTheSettingsResetTheCount() = runBlocking {
        val name = "backup-reset.db"
        val file = seeded(name)
        open(opener(name, space = 0)).close(); opened.clear()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("UPDATE room_migration_state SET schema_failures=10") }
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, forceHelperForTest = force, onSetAside = onSetAside)
        }
        CompatDatabases.start(context, name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        val status = assertIs<CompatDatabases.Status.Open>(CompatDatabases.status(context, name).value)
        assertEquals(CompatLegacyReason.SchemaChangeFailed(10, tried = false), status.legacyReason)
        // R-2: the settings call it from the main thread; the write runs on another thread.
        val caller = Thread.currentThread()
        var writer: Thread? = null
        CompatDatabases.resetSchemaFailuresCheckpointForTest = { writer = Thread.currentThread() }
        assertTrue(CompatDatabases.resetSchemaFailures(context, name))
        assertNotNull(writer)
        assertTrue(writer !== caller, "the reset wrote on the calling (main) thread")
        assertEquals("0", read(file) { it.scalar("SELECT schema_failures FROM room_migration_state") })
        assertEquals(
            CompatLegacyReason.SchemaChangeFailed(0, tried = false),
            assertIs<CompatDatabases.Status.Open>(CompatDatabases.status(context, name).value).legacyReason,
        )
        assertFalse(CompatDatabases.resetSchemaFailures(context, "backup-not-open.db"))
    }
}
