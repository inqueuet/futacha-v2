package com.valoser.futacha.shared.state.room

import com.valoser.futacha.shared.util.lowerHex
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest

/**
 * 12-S0 (design 8-4): what two databases are compared by: per table the row count, per column the total length of
 * its values (bytes as stored), and a hash of the rowids in rowid order. Opens the file read-only.
 */
data class DatabaseFingerprint(val tables: Map<String, Table>) {
    data class Table(val rows: Long, val columnBytes: Map<String, Long>, val rowidHash: String?)

    /** Differences, as lines; empty when equal. [withoutRows] tables are compared on their columns only. */
    fun differencesFrom(other: DatabaseFingerprint, withoutRows: Set<String> = emptySet()): List<String> = buildList {
        (tables.keys + other.tables.keys).sorted().forEach { name ->
            val a = tables[name]; val b = other.tables[name]
            when {
                a == null -> add("$name: only in the other")
                b == null -> add("$name: missing in the other")
                name in withoutRows -> if (a.columnBytes.keys != b.columnBytes.keys) add("$name: columns ${a.columnBytes.keys} vs ${b.columnBytes.keys}")
                else -> {
                    if (a.rows != b.rows) add("$name: rows ${a.rows} vs ${b.rows}")
                    if (a.columnBytes != b.columnBytes) add("$name: column bytes ${a.columnBytes} vs ${b.columnBytes}")
                    if (a.rowidHash != b.rowidHash) add("$name: rowid order differs")
                }
            }
        }
    }

    companion object {
        fun of(file: File): DatabaseFingerprint =
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use(::of)

        fun of(db: SQLiteDatabase): DatabaseFingerprint {
            val tables = db.rawQuery(
                "SELECT name, sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata' ORDER BY name", null,
            ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
            return DatabaseFingerprint(tables.associate { (name, sql) ->
                val q = "\"" + name.replace("\"", "\"\"") + "\""
                val columns = db.rawQuery("PRAGMA table_info($q)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
                val rows = db.rawQuery("SELECT COUNT(*) FROM $q", null).use { it.moveToFirst(); it.getLong(0) }
                val bytes = columns.associateWith { col ->
                    db.rawQuery("SELECT COALESCE(SUM(length(CAST(\"${col.replace("\"", "\"\"")}\" AS BLOB))),0) FROM $q", null)
                        .use { it.moveToFirst(); it.getLong(0) }
                }
                val hash = if (sql.contains("WITHOUT ROWID", ignoreCase = true)) null else {
                    val digest = MessageDigest.getInstance("SHA-256")
                    db.rawQuery("SELECT rowid FROM $q ORDER BY rowid", null).use { c ->
                        while (c.moveToNext()) digest.update((c.getLong(0).toString() + ",").encodeToByteArray())
                    }
                    digest.digest().lowerHex()
                }
                name to Table(rows, bytes, hash)
            })
        }
    }
}
