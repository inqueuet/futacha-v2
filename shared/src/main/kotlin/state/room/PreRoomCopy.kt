package com.valoser.futacha.shared.state.room

import android.content.Context
import com.valoser.futacha.shared.util.DiskSpace
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import java.io.File

/**
 * 12-S0 (design 8-4): the copy made before Room first opens a database, and its housekeeping. The copy keeps every
 * table's rows with their rowids (ATTACH and INSERT ... SELECT rowid, ...), the indexes and user_version; tables in
 * `withoutRows` (thread and catalog caches) are created empty. Works on API 26 and up.
 */
object PreRoomCopy {
    /** What the copy needs: the database and its journals, plus a margin (the larger of [minMarginBytes] and 10 %). */
    fun requiredBytes(database: File, minMarginBytes: Long = 50L * 1024 * 1024): Long {
        val size = listOf("", "-journal", "-wal", "-shm").sumOf { File(database.path + it).takeIf(File::exists)?.length() ?: 0L }
        return size + maxOf(minMarginBytes, size / 10)
    }

    /**
     * 12-S1 (design part 2, 1-3 step 2): what a migration needs. The contents of [db] without the cache tables
     * ([withoutTables]: thread and catalog caches can be hundreds of MB, and the copy leaves them empty), counted as
     * [DatabaseFingerprint] counts them (the stored bytes of every column) and taken x1.2, plus the sources to import
     * ([importBytes]), plus [backupBytes], plus [backupCopies] backups of design 1-5 (each counted as the contents
     * x1.2: a backup holds the same rows, caches empty), plus [marginBytes]. [requiredBytes] (File) counted the whole
     * file, caches included.
     */
    fun requiredBytes(
        db: SQLiteDatabase,
        withoutTables: Set<String>,
        importBytes: Long = 0,
        backupBytes: Long = 0,
        marginBytes: Long = 50L * 1024 * 1024,
        backupCopies: Int = 0,
    ): Long {
        val tables = db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata' ORDER BY name", null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }.filter { it !in withoutTables }
        val contents = tables.sumOf { table ->
            val q = quote(table)
            val columns = db.rawQuery("PRAGMA table_info($q)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
            if (columns.isEmpty()) 0L else db.rawQuery(
                "SELECT " + columns.joinToString("+") { "COALESCE(SUM(length(CAST(${quote(it)} AS BLOB))),0)" } + " FROM $q", null,
            ).use { it.moveToFirst(); it.getLong(0) }
        }
        val copy = contents + contents / 5
        return copy + importBytes + backupBytes + backupCopies * copy + marginBytes
    }

    /** No copy, no migration when this is false (design part 1, 3-20); the system may clear its cache to make room. */
    fun hasSpace(context: Context, directory: File, required: Long): Boolean = DiskSpace.freeFor(context, directory, required) >= required

    /**
     * Copies [source] to [destination] (which must not exist). The destination is the main connection: an attached
     * file opens with the main connection's flags, so the source is attached read-write and only read.
     */
    fun copyKeepingRowids(source: File, destination: File, withoutRows: Set<String> = emptySet()) {
        require(source.isFile) { "no source $source" }
        require(!destination.exists()) { "destination exists: $destination" }
        destination.parentFile?.mkdirs()
        SQLiteDatabase.openDatabase(
            destination.path, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            RefuseOnCorruption,
        ).use { db ->
            // NEW-01: the platform's default journal mode is TRUNCATE on most devices, but PERSIST on others (older
            // releases, some makers), and PERSIST keeps a non-empty -journal after closing, which the caller refuses.
            // DELETE leaves none. Only this new file (main) is set; the attached source keeps its own.
            db.rawQuery("PRAGMA main.journal_mode=DELETE", null).use { it.moveToFirst() }
            db.execSQL("ATTACH DATABASE ? AS src", arrayOf(source.path))
            try {
                db.beginTransaction()
                try {
                    val schema = db.rawQuery(
                        "SELECT type, name, sql FROM src.sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' " +
                            "AND name<>'android_metadata' ORDER BY CASE type WHEN 'table' THEN 0 ELSE 1 END, rowid", null,
                    ).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1), c.getString(2))) } }
                    schema.filter { it.first == "table" }.forEach { (_, name, sql) ->
                        db.execSQL(sql)
                        if (name in withoutRows) return@forEach
                        val columns = db.rawQuery("PRAGMA src.table_info(${quote(name)})", null)
                            .use { c -> buildList { while (c.moveToNext()) add(quote(c.getString(1))) } }.joinToString(",")
                        val withoutRowid = sql.contains("WITHOUT ROWID", ignoreCase = true)
                        if (withoutRowid) {
                            db.execSQL("INSERT INTO main.${quote(name)}($columns) SELECT $columns FROM src.${quote(name)}")
                        } else {
                            db.execSQL("INSERT INTO main.${quote(name)}(rowid,$columns) SELECT rowid,$columns FROM src.${quote(name)} ORDER BY rowid")
                        }
                    }
                    // AUTOINCREMENT counters, then indexes and triggers after the rows.
                    val hasSequence = db.rawQuery("SELECT 1 FROM src.sqlite_master WHERE name='sqlite_sequence'", null).use { it.moveToFirst() }
                    if (hasSequence) {
                        db.execSQL("DELETE FROM main.sqlite_sequence")
                        db.execSQL("INSERT INTO main.sqlite_sequence(name, seq) SELECT name, seq FROM src.sqlite_sequence")
                    }
                    schema.filter { it.first != "table" }.forEach { (_, _, sql) -> db.execSQL(sql) }
                    val version = db.rawQuery("PRAGMA src.user_version", null).use { it.moveToFirst(); it.getInt(0) }
                    db.execSQL("PRAGMA main.user_version=$version")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            } finally {
                db.execSQL("DETACH DATABASE src")
            }
        }
    }

    /**
     * Keeps at most [keep] copies and [maxBytes] in [directory], deleting the oldest first (by name, which starts with
     * the time). The limits are part 2's to decide; a copy still holds history the user deleted later.
     */
    fun prune(directory: File, keep: Int, maxBytes: Long): List<File> {
        val copies = directory.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.name }
        var total = 0L
        val removed = mutableListOf<File>()
        copies.forEachIndexed { index, file ->
            total += file.length()
            if (index >= keep || total > maxBytes) { if (file.delete()) removed += file }
        }
        return removed
    }

    private fun quote(identifier: String) = "\"" + identifier.replace("\"", "\"\"") + "\""

    /**
     * 12-S1: the copy's connection has the source attached, and the framework's default error handler deletes every
     * attached file on corruption - the user's database among them. This one deletes nothing and fails the copy.
     */
    private object RefuseOnCorruption : DatabaseErrorHandler {
        override fun onCorruption(dbObj: SQLiteDatabase) {
            val _ = runCatching { if (dbObj.isOpen) dbObj.close() }
            throw SQLiteDatabaseCorruptException("corruption found while copying (nothing deleted): ${dbObj.path}")
        }
    }
}
