package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.room.Room

/**
 * 12-S1 (replaces 12-S0's room_probe.db): shows that FutachaDatabase's generated implementation survives R8 in a
 * strict build. An in-memory FutachaDatabase is built (Room creates its tables in memory: no file, the user's
 * database is never opened), one row is written and read back, and a one-line report is returned
 * ("room-probe ok impl=... version=... tables=...") or an exception thrown. Used by the benchmark fixture receiver
 * (disabled in shipping) and the tests.
 */
fun runFutachaDatabaseProbe(context: Context): String {
    val db = Room.inMemoryDatabaseBuilder(context.applicationContext, FutachaDatabase::class.java).build()
    try {
        val sql = db.openHelper.writableDatabase
        val value = "probe-${System.nanoTime()}"
        sql.execSQL("INSERT INTO compat_metadata(key, value) VALUES('room-probe', ?)", arrayOf<Any?>(value))
        val back = sql.query("SELECT value FROM compat_metadata WHERE key='room-probe'").use { if (it.moveToFirst()) it.getString(0) else null }
        check(back == value) { "row read back as $back" }
        val tables = sql.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND (name LIKE 'compat%' OR name='archive_report_outbox')"
        ).use { it.moveToFirst(); it.getInt(0) }
        return "room-probe ok impl=${db.javaClass.simpleName} version=${sql.version} tables=$tables"
    } finally {
        db.close()
    }
}
