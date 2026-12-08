package com.valoser.futacha

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Bundle
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 12-S0 (design 8-2, 13 and 14, and the measurement under the table): the connection settings the compatibility
 * database has today, and what Room gives with each journal mode, on this device. Robolectric does not report the
 * device's values. Each case is reported as a "futacha-pragma" status line; the result table is in the results doc.
 * Scratch files only (pragma-*.db); the app's own databases are not opened.
 */
@RunWith(AndroidJUnit4::class)
class RoomPragmaInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val names = listOf("pragma-helper.db", "pragma-room-truncate.db", "pragma-room-auto.db", "pragma-store-room.db", "pragma-store-helper.db")

    @After fun cleanUp() = names.forEach { context.deleteDatabase(it) }

    private fun report(case: String, values: Map<String, String>) {
        val line = "$case|" + values.entries.joinToString("|") { "${it.key}=${it.value}" }
        android.util.Log.i("Phase12Room", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("futacha-pragma", line) })
    }

    private fun SQLiteDatabase.text(sql: String) = rawQuery(sql, null).use { it.moveToFirst(); it.getString(0) }
    private fun SupportSQLiteDatabase.text(sql: String) = query(sql).use { it.moveToFirst(); it.getString(0) }
    private val pragmas = listOf("journal_mode", "synchronous", "secure_delete", "foreign_keys", "recursive_triggers")

    /** The same settings as CompatibilityDatabaseHelper.onConfigure (foreign keys, secure_delete; no WAL call). */
    @Test fun theCompatibilityHelpersSettingsToday() {
        val helper = object : SQLiteOpenHelper(context, "pragma-helper.db", null, 14) {
            override fun onConfigure(db: SQLiteDatabase) {
                super.onConfigure(db)
                db.setForeignKeyConstraintsEnabled(true)
                db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
            }
            override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE t(k TEXT PRIMARY KEY NOT NULL)")
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        try {
            val db = helper.writableDatabase
            report("helper", pragmas.associateWith { db.text("PRAGMA $it") })
        } finally {
            helper.close()
        }
    }

    // 12-S1: on FutachaDatabase (RoomProbeDatabase was removed). Room creates these scratch files itself, which the app
    // never lets it do for the compatibility database.
    private fun room(name: String, mode: RoomDatabase.JournalMode): FutachaDatabase =
        Room.databaseBuilder(context, FutachaDatabase::class.java, name)
            .setJournalMode(mode)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) = db.query("PRAGMA secure_delete=ON").use { it.moveToFirst(); Unit }
            })
            .build()

    private fun measureRoom(case: String, name: String, mode: RoomDatabase.JournalMode) {
        val db = room(name, mode)
        try {
            db.invalidationTracker.addObserver(object : InvalidationTracker.Observer("compat_metadata") {
                override fun onInvalidated(tables: Set<String>) = Unit
            })
            db.runInTransaction {
                db.openHelper.writableDatabase.execSQL("INSERT INTO compat_metadata(key, value) VALUES('pragma', '0')")
            }
            val helper = db.openHelper.writableDatabase
            val values = pragmas.associateWith { helper.text("PRAGMA $it") }.toMutableMap()
            values["temp_triggers"] = helper.text("SELECT COUNT(*) FROM sqlite_temp_master WHERE type='trigger'")
            values["file_triggers"] = helper.text("SELECT COUNT(*) FROM sqlite_master WHERE type='trigger'")
            values["file_tables"] = helper.query("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }.joinToString(",")
            }
            report(case, values)
            assertEquals("Room must leave no trigger in the user's file", "0", values["file_triggers"])
        } finally {
            db.close()
        }
    }

    @Test fun roomWithTruncate() = measureRoom("room-truncate", "pragma-room-truncate.db", RoomDatabase.JournalMode.TRUNCATE)

    @Test fun roomWithItsDefault() = measureRoom("room-automatic", "pragma-room-auto.db", RoomDatabase.JournalMode.AUTOMATIC)

    /**
     * 12-S1 (design part 2, 1-7): the production FutachaDatabase (built by the compatibility opener, as the stores get
     * it) has the same connection settings as today's helper: journal truncate, synchronous 2 (FULL), secure_delete 1,
     * foreign_keys 1. Both files go through CompatDatabases: one is made by the helper and taken to 15 on Room, the
     * other stays on the helper.
     */
    @Test fun productionFutachaDatabaseMatchesTheHelper() = kotlinx.coroutines.runBlocking {
        val checked = listOf("journal_mode", "synchronous", "secure_delete", "foreign_keys")
        val onRoom = CompatDatabases.connectionPragmasForTest(context, "pragma-store-room.db", checked)
        val onHelper = CompatDatabases.connectionPragmasForTest(context, "pragma-store-helper.db", checked, forceHelper = true)
        report("store-room", onRoom)
        report("store-helper", onHelper)
        assertEquals(mapOf("journal_mode" to "truncate", "synchronous" to "2", "secure_delete" to "1", "foreign_keys" to "1"), onHelper)
        assertEquals(onHelper, onRoom)
        assertEquals(
            FutachaDatabase.VERSION,
            SQLiteDatabase.openDatabase(context.getDatabasePath("pragma-store-room.db").path, null, SQLiteDatabase.OPEN_READONLY)
                .use { it.version },
        )
    }
}
