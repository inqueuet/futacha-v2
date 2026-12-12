package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.rowset.RowSetTables
import com.valoser.futacha.shared.util.Logger

/**
 * 12-S4 (design part 2, 5-2): the patrol results `compat.watcher.result.<0..499>` kept in `watch_result` instead of
 * preference rows, once imported.
 *
 * The compatibility store still shows them in its preferences, as before: every reader (the watcher repository, the
 * futaber/ftutter lists that read the preferences directly, the settings backup) gets the same map. Only the place
 * changes:
 *
 * - [merge]: the settings part of the store's preference read (key order, the row limit) takes the table's rows as if
 *   they were preference rows - so the backup's free room for the temporary rows is counted as today (5-2), and a
 *   slot whose payload is longer than a preference value is left out as its row was;
 * - [read], [put], [delete]: a write or read of one slot's key goes to its row.
 *
 * Run on the store's raw connection (not the statement log's recorder): the log compares the store's own statements
 * on today's helper and on Room, and these are the statements that differ by design (quality/compat-sql-log/
 * room-moved.tsv lists the logs that touch them).
 *
 * The import ([importIfDue], design 1-3 steps 5-7): in ONE transaction the rows move (inserted into watch_result,
 * deleted from compat_preference - the copy before the migration and the daily backups keep them) and room_import's
 * mark is written; still inside it, the preferences the store reads (both limits: the screens' and the backup's) are
 * read again and compared with what it read before, key for key and in order; a difference rolls everything back. A
 * failure is counted in row_set_meta; [MAX_FAILURES] stop the automatic tries.
 */
internal object ClassicWatchResultRows {
    const val PREFIX = "compat.watcher.result."
    const val MAX_FAILURES = 10

    enum class Point { INSIDE_IMPORT, IMPORTED }

    /** The slot of a result key: only the keys the repository writes (`compat.watcher.result.<0..499>`). */
    fun slotOf(key: String): Int? {
        if (!key.startsWith(PREFIX)) return null
        val number = key.substring(PREFIX.length)
        val slot = number.toIntOrNull() ?: return null
        return slot.takeIf { it in 0 until RowSetTables.WATCH_RESULT_SLOTS && number == it.toString() }
    }

    fun keyOf(slot: Int): String = PREFIX + slot

    fun read(sql: ClassicSql, slot: Int, maxValueChars: Int? = null): String? =
        sql.rawQuery(
            "SELECT payload FROM ${RowSetTables.WATCH_RESULT} WHERE slot=?" + if (maxValueChars != null) " AND length(payload)<=?" else "",
            listOfNotNull(slot.toString(), maxValueChars?.toString()).toTypedArray(),
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun put(sql: ClassicSql, slot: Int, payload: String) {
        sql.execSQL("INSERT OR REPLACE INTO ${RowSetTables.WATCH_RESULT}(slot, payload) VALUES(?, ?)", arrayOf<Any?>(slot, payload))
    }

    fun delete(sql: ClassicSql, slot: Int) {
        sql.execSQL("DELETE FROM ${RowSetTables.WATCH_RESULT} WHERE slot=?", arrayOf<Any?>(slot))
    }

    /**
     * [settings] (preference rows in key order, at most [limit]) with the table's rows taken in as rows `compat.watcher.
     * result.<slot>` would be: in SQLite's key order (the bytes of UTF-8), the first [limit] kept.
     */
    fun merge(sql: ClassicSql, settings: Map<String, String>, limit: Int, maxValueChars: Int): Map<String, String> {
        val rows = sql.rawQuery(
            "SELECT slot, payload FROM ${RowSetTables.WATCH_RESULT} WHERE length(payload)<=?",
            arrayOf(maxValueChars.toString()),
        ).use { c -> buildMap { while (c.moveToNext()) put(keyOf(c.getInt(0)), c.getString(1)) } }
        if (rows.isEmpty()) return settings
        val all = settings.entries.filter { it.key !in rows }.map { it.key to it.value } + rows.map { it.key to it.value }
        val sorted = all.sortedWith { a, b -> compareUtf8(a.first, b.first) }
        return LinkedHashMap<String, String>().apply { sorted.take(limit).forEach { (key, value) -> put(key, value) } }
    }

    private fun compareUtf8(a: String, b: String): Int {
        val x = a.encodeToByteArray()
        val y = b.encodeToByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    /**
     * Imports the rows unless room_import has the mark. True when the results are on the table afterwards. [readPreferences]:
     * the store's reader with the results on the table or not, for a total limit.
     */
    fun importIfDue(
        sql: ClassicSql,
        readPreferences: (onTable: Boolean, totalLimit: Int?) -> Map<String, String>,
        backupLimit: Int,
        nowMillis: Long,
        checkpoint: (Point, ClassicSql) -> Unit,
    ): Boolean {
        if (hasMark(sql)) {
            RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_RESULT, 0, gaveUp = false)
            return true
        }
        val failures = failures(sql)
        if (failures >= MAX_FAILURES) {
            RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_RESULT, failures, gaveUp = true)
            return false
        }
        try {
            sql.beginTransaction()
            try {
                if (!hasMark(sql)) importInTransaction(sql, readPreferences, backupLimit, nowMillis, checkpoint)
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
        } catch (stop: CheckpointStop) {
            throw stop
        } catch (failure: Exception) {
            Logger.e(TAG, "The patrol results were not moved this time; they stay preference rows", failure)
            val counted = failures + 1
            runCatching {
                sql.execSQL(
                    "INSERT OR REPLACE INTO ${RowSetTables.META}(source, import_failures) VALUES(?, ?)",
                    arrayOf<Any?>(RowSetTables.SOURCE_WATCH_RESULT, counted),
                )
            }.onFailure { Logger.w(TAG, "Counting the failure failed: ${it.message}") }
            RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_RESULT, counted, gaveUp = counted >= MAX_FAILURES)
            return false
        }
        checkpoint(Point.IMPORTED, sql)
        RowSetImportStatus.report(RowSetTables.SOURCE_WATCH_RESULT, 0, gaveUp = false)
        return true
    }

    private fun importInTransaction(
        sql: ClassicSql,
        readPreferences: (onTable: Boolean, totalLimit: Int?) -> Map<String, String>,
        backupLimit: Int,
        nowMillis: Long,
        checkpoint: (Point, ClassicSql) -> Unit,
    ) {
        val startedNanos = System.nanoTime()
        val before = readPreferences(false, null)
        val beforeBackup = readPreferences(false, backupLimit)
        val moved = sql.rawQuery("SELECT key, value_json FROM compat_preference WHERE key GLOB ?", arrayOf("$PREFIX*")).use { c ->
            buildMap { while (c.moveToNext()) { val slot = slotOf(c.getString(0)); if (slot != null) put(slot, c.getString(1)) } }
        }
        moved.forEach { (slot, payload) ->
            sql.execSQL("INSERT INTO ${RowSetTables.WATCH_RESULT}(slot, payload) VALUES(?, ?)", arrayOf<Any?>(slot, payload))
            sql.delete("compat_preference", "key=?", arrayOf(keyOf(slot)))
        }
        sql.execSQL(
            "INSERT INTO ${MigrationStamp.IMPORT_TABLE}(source, imported_at, rows) VALUES(?, ?, ?)",
            arrayOf<Any?>(RowSetTables.SOURCE_WATCH_RESULT, nowMillis, moved.size),
        )
        checkpoint(Point.INSIDE_IMPORT, sql)
        val table = sql.rawQuery("SELECT slot, payload FROM ${RowSetTables.WATCH_RESULT}", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getInt(0), c.getString(1)) }
        }
        if (table != moved) throw IllegalStateException("watch_result read back differs from the moved rows (${table.size}/${moved.size})")
        compare("the store's preferences", before, readPreferences(true, null))
        compare("the backup's preferences", beforeBackup, readPreferences(true, backupLimit))
        sql.execSQL("DELETE FROM ${RowSetTables.META} WHERE source=?", arrayOf<Any?>(RowSetTables.SOURCE_WATCH_RESULT))
        Logger.i(TAG, "Moved ${moved.size} patrol results to ${RowSetTables.WATCH_RESULT} in ${(System.nanoTime() - startedNanos) / 1_000_000} ms")
    }

    private fun compare(what: String, expected: Map<String, String>, actual: Map<String, String>) {
        if (expected.entries.toList() == actual.entries.toList()) return
        val at = expected.keys.toList().indices.firstOrNull { it >= actual.size || expected.entries.elementAt(it) != actual.entries.elementAt(it) }
        throw IllegalStateException("$what differ after the move (at ${at ?: expected.size}: ${expected.size} before, ${actual.size} after)")
    }

    private fun hasMark(sql: ClassicSql): Boolean =
        sql.rawQuery("SELECT 1 FROM ${MigrationStamp.IMPORT_TABLE} WHERE source=?", arrayOf(RowSetTables.SOURCE_WATCH_RESULT)).use { it.moveToFirst() }

    private fun failures(sql: ClassicSql): Int =
        sql.rawQuery("SELECT import_failures FROM ${RowSetTables.META} WHERE source=?", arrayOf(RowSetTables.SOURCE_WATCH_RESULT))
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** The settings' "もう一度試す": the count back to 0. */
    fun resetFailures(sql: ClassicSql) {
        sql.execSQL("DELETE FROM ${RowSetTables.META} WHERE source=?", arrayOf<Any?>(RowSetTables.SOURCE_WATCH_RESULT))
    }

    private const val TAG = "CompatWatchResultRows"
}
