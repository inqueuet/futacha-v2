package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S0 (design 8-4): a corrupt database is moved aside, never deleted, and nothing opens in its place. Since 12-S1 on
 * FutachaDatabase (RoomProbeDatabase was removed); Room creates these scratch files itself, which the app never lets it
 * do for the compatibility database.
 */
@RunWith(RobolectricTestRunner::class)
class SetAsideOnCorruptionOpenHelperFactoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val aside = File(context.noBackupFilesDir, "aside")
    private val garbage = ByteArray(8192) { (it * 31 + 7).toByte() }

    private fun <T> offMain(block: () -> T): T = java.util.concurrent.Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } finally { pool.shutdown() }
    }

    private fun probe(name: String) = Room.databaseBuilder(context, FutachaDatabase::class.java, name)
        .openHelperFactory(SetAsideOnCorruptionOpenHelperFactory(aside, nowMillis = { 1234L }))
        // As part 2 will (the device measurement): with WAL, reads under an open connection come from the WAL.
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
        .build()

    private fun Throwable.chain() = generateSequence(this) { it.cause }

    /** One row, written in a Room transaction as the probe's DAO insert was (Room refreshes its tracker after it). */
    private fun FutachaDatabase.insert(key: String) = runInTransaction {
        openHelper.writableDatabase.execSQL("INSERT INTO compat_metadata(key, value) VALUES(?, ?)", arrayOf<Any?>(key, "v-$key"))
    }

    private fun FutachaDatabase.value(key: String): String? =
        openHelper.writableDatabase.query("SELECT value FROM compat_metadata WHERE key=?", arrayOf<Any?>(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    @Test fun aHealthyDatabaseOpensAsUsual() {
        val db = probe("healthy.db")
        offMain { db.insert("a") }
        assertEquals("v-a", offMain { db.value("a") })
        db.close()
        assertTrue(aside.list().isNullOrEmpty())
    }

    @Test fun aCorruptFileFoundOnOpenIsSetAsideAndTheOpenStops() {
        val file = context.getDatabasePath("corrupt.db").also { it.parentFile!!.mkdirs(); it.writeBytes(garbage) }
        val db = probe("corrupt.db")
        val error = runCatching { offMain { db.openHelper.writableDatabase } }.exceptionOrNull()
        val setAside = error?.chain()?.filterIsInstance<CorruptDatabaseSetAsideException>()?.firstOrNull()
        assertTrue(setAside != null, "got $error")
        assertEquals("1234-corrupt.db", setAside.asideFile.name)
        assertContentEquals(garbage, File(aside, "1234-corrupt.db").readBytes())
        // Opening again keeps refusing instead of building on an empty file.
        assertTrue(runCatching { offMain { db.openHelper.writableDatabase } }.exceptionOrNull()?.chain()?.any { it is CorruptDatabaseSetAsideException } == true)
        db.close()
        println("after the refusal, at the old path: exists=${file.exists()} length=${if (file.exists()) file.length() else 0}")
        // 12-S1: the framework's retry made an empty database there (12288 bytes); the factory removes it.
        assertTrue(!file.exists(), "no empty database at the old path")
    }

    @Test fun corruptionFoundWhileTheConnectionIsOpenIsSetAsideToo() {
        val db = probe("open-corrupt.db")
        offMain { db.insert("a") }
        val file = context.getDatabasePath("open-corrupt.db")
        // The file is damaged under an open connection. Overwritten in place, never truncated first: writeBytes
        // truncates to 0 bytes before writing, and Room's tracker refresh on its own thread, reading in that moment,
        // saw a valid empty database; the query then failed with "no such table" and nothing was set aside (the
        // 1-in-17 failure, "got []"). A garbage header is corruption from the first byte written.
        java.io.RandomAccessFile(file, "rw").use { raf -> raf.seek(0); raf.write(garbage); raf.setLength(garbage.size.toLong()) }
        val error = runCatching { offMain { db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM compat_metadata").use { it.moveToFirst(); it.getInt(0) } } }
        val asideFiles = aside.list()?.toList().orEmpty()
        println("open corruption: result=${error.getOrNull()} error=${error.exceptionOrNull()?.javaClass?.simpleName} aside=$asideFiles")
        // The read goes to the disk (no WAL, and SQLite looks at the file's header at each read): it fails every time.
        assertTrue(error.isFailure, "the damaged file was read: ${error.getOrNull()}")
        assertTrue("1234-open-corrupt.db" in asideFiles, "a corruption error must leave the bytes aside, got $asideFiles")
        assertContentEquals(garbage, File(aside, "1234-open-corrupt.db").readBytes())
        runCatching { db.close() }
    }
}
