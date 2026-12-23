package com.valoser.futacha.shared.state.room.compat

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import com.valoser.futacha.shared.state.classicstore.ClassicSql
import com.valoser.futacha.shared.util.LocalNewFile
import com.valoser.futacha.shared.util.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 12-S1 (design part 2, 1-5): the backup of the user's data, `noBackupFilesDir/db-backup/<date-time>.db`.
 *
 * Once a day at most, after the gate opened, in the background. Only the user's tables get rows: the cache tables
 * ([CompatDatabaseOpener.CACHE_TABLES]) are made empty. `room_migration_state` and `room_import` are copied, so a
 * restored backup's creation number agrees with the number file and the opening does not stop. Two generations are kept.
 *
 * The copy runs on the connection every write goes through (Room's at 17, today's helper's at 14), inside the
 * compatibility store's Mutex ([com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore.backUpUserDataIfDue]): the
 * backup file is ATTACHed outside a transaction (ATTACH cannot run inside one), every table is copied with
 * INSERT ... SELECT in ONE transaction, committed, and DETACHed. With one connection, the store's writes and the new
 * tables' DAO writes wait meanwhile, so the backup is one consistent moment (tabs and drafts, history and its deletion
 * marks agree). A second connection that ATTACHes the user's file is never used: under TRUNCATE its read lock would
 * make the app's writes fail with SQLITE_BUSY.
 *
 * The backup is made in three steps: [copyRows] under the store's Mutex, then [checkCopy] with no lock held (the
 * indexes and the check take seconds on a large database, and every read and write of the store waited for them), then
 * [publish] on the copies' queue. A "clear all history" in between erases the folder, the copy with it: [checkCopy] and
 * [publish] then find it gone and make nothing, so no copy from before a clear lands after it.
 *
 * The tables are made on the new file by a connection of its own before the ATTACH, and the indexes after the
 * DETACH (they are derived from the rows). `PRAGMA integrity_check` runs on the copy; only a passing copy is renamed
 * from its temporary name to its final one, so a backup that exists under its final name is whole and checked.
 */
object CompatUserDataBackup {
    const val DIRECTORY = "db-backup"
    const val GENERATIONS = 2
    const val INTERVAL_MILLIS = 24L * 60 * 60 * 1000
    private const val ALIAS = "futacha_backup"
    private const val PARTIAL_SUFFIX = ".partial"
    private val NAME = Regex("""\p{Nd}{8}-\p{Nd}{6}(-\p{Nd}+)?\.db""")
    private const val TAG = "CompatUserDataBackup"

    /** Tests: called at each point; throwing there stops the copy as a killed process would (its temporary file stays). */
    enum class Point { TABLES_MADE, ATTACHED, ROWS_COMMITTED, DETACHED, CHECKED, RENAMED }

    data class Result(val file: File, val millis: Long, val rows: Long)

    /** The backups under their final names, newest first (the name starts with the time). */
    fun backups(directory: File): List<File> =
        // P12-04: compared without ".db", so a second backup in the same second ("…-1.db") sorts after its first.
        directory.listFiles().orEmpty().filter { it.isFile && NAME.matches(it.name) }.sortedByDescending { it.name.removeSuffix(".db") }

    /** False within [INTERVAL_MILLIS] of the newest backup (a clock set back makes it due again). */
    fun isDue(directory: File, nowMillis: Long): Boolean {
        val newest = backups(directory).firstOrNull() ?: return true
        val age = nowMillis - newest.lastModified()
        return age < 0 || age >= INTERVAL_MILLIS
    }

    /** The three steps in one, for a caller that holds nothing (tests). Null as [checkCopy] and [publish]. */
    internal fun copy(
        sql: ClassicSql,
        directory: File,
        nowMillis: Long,
        withoutRows: Set<String> = CompatDatabaseOpener.CACHE_TABLES,
        checkpoint: (Point) -> Unit = {},
    ): Result? {
        val rows = copyRows(sql, directory, nowMillis, withoutRows, checkpoint)
        return if (checkCopy(rows, checkpoint)) publish(rows, checkpoint) else null
    }

    /** The rows of one moment in a temporary file, not yet indexed or checked: no backup yet. */
    internal class CopiedRows(
        val partial: File,
        val final: File,
        val rows: Long,
        val nowMillis: Long,
        val startedNanos: Long,
        val afterTheRows: List<String>,
    )

    /**
     * Copies the rows of the database [sql] is connected to into a temporary file in [directory]. The caller holds the
     * compatibility store's Mutex and no transaction is open on [sql].
     */
    internal fun copyRows(
        sql: ClassicSql,
        directory: File,
        nowMillis: Long,
        withoutRows: Set<String> = CompatDatabaseOpener.CACHE_TABLES,
        checkpoint: (Point) -> Unit = {},
    ): CopiedRows {
        val started = System.nanoTime()
        check(directory.isDirectory || directory.mkdirs()) { "could not make $directory" }
        removePartials(directory)
        val final = uniqueName(directory, nowMillis)
        val partial = File(directory, final.name + PARTIAL_SUFFIX)

        val schema = sql.rawQuery(
            "SELECT type, name, tbl_name, sql FROM main.sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' " +
                "AND name<>'android_metadata' ORDER BY CASE type WHEN 'table' THEN 0 ELSE 1 END, rowid", null,
        ).use { c -> buildList { while (c.moveToNext()) add(SchemaItem(c.getString(0), c.getString(1), c.getString(2), c.getString(3))) } }
        val tables = schema.filter { it.type == "table" }
        val version = sql.rawQuery("PRAGMA main.user_version", null).use { it.moveToFirst(); it.getInt(0) }
        val columns = tables.associate { table ->
            table.name to sql.rawQuery("PRAGMA main.table_info(${quote(table.name)})", null)
                .use { c -> buildList { while (c.moveToNext()) add(quote(c.getString(1))) } }
        }

        // The tables (and user_version) on the new file, by its own connection.
        separateConnection(partial, create = true).use { db ->
            db.beginTransaction()
            try {
                tables.forEach { db.execSQL(it.sql) }
                db.version = version
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        dropEmptyCompanions(partial)
        checkpoint(Point.TABLES_MADE)

        // The rows, on the shared connection: ATTACH outside a transaction, everything in one, DETACH.
        // Foreign keys off for the copy (outside the transaction, where the pragma takes effect) and back as they were
        // after it: the opening sequence keeps an old version's rows without a parent, and with the keys on the COMMIT
        // failed on them every day - no backup ever, and the open transaction then made DETACH fail too.
        // Between OFF and ON, outside the transaction, the history, auto-save index and row-set DAOs can still write on
        // this connection: they do not take the store's Mutex. That is safe only while no foreign key joins a table
        // they write - see [writtenOnlyUnderTheStoresMutex].
        var rows = 0L
        val attachedBefore = sql.rawQuery("PRAGMA database_list", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
        if (ALIAS in attachedBefore) sql.execSQL("DETACH DATABASE $ALIAS") // left by a copy that could not detach
        val foreignKeys = sql.longForQuery("PRAGMA foreign_keys", null) == 1L
        if (foreignKeys) sql.execSQL("PRAGMA foreign_keys=OFF")
        try {
            sql.execSQL("ATTACH DATABASE ? AS $ALIAS", arrayOf(partial.path))
            try {
                checkpoint(Point.ATTACHED)
                sql.beginTransaction()
                try {
                    tables.filter { it.name !in withoutRows }.forEach { table ->
                        val list = columns.getValue(table.name).joinToString(",")
                        if (list.isEmpty()) return@forEach
                        val q = quote(table.name)
                        if (table.sql.contains("WITHOUT ROWID", ignoreCase = true)) {
                            sql.execSQL("INSERT INTO $ALIAS.$q($list) SELECT $list FROM main.$q")
                        } else {
                            sql.execSQL("INSERT INTO $ALIAS.$q(rowid,$list) SELECT rowid,$list FROM main.$q ORDER BY rowid")
                        }
                        rows += sql.longForQuery("SELECT COUNT(*) FROM $ALIAS.$q", null)
                    }
                    val sequence = "SELECT 1 FROM %s.sqlite_master WHERE name='sqlite_sequence'"
                    if (sql.exists(sequence.format("main")) && sql.exists(sequence.format(ALIAS))) {
                        sql.execSQL("DELETE FROM $ALIAS.sqlite_sequence")
                        sql.execSQL("INSERT INTO $ALIAS.sqlite_sequence(name, seq) SELECT name, seq FROM main.sqlite_sequence")
                    }
                    sql.setTransactionSuccessful()
                } finally {
                    sql.endTransaction()
                }
                checkpoint(Point.ROWS_COMMITTED)
            } finally {
                sql.execSQL("DETACH DATABASE $ALIAS")
            }
        } finally {
            if (foreignKeys) sql.execSQL("PRAGMA foreign_keys=ON")
        }
        checkpoint(Point.DETACHED)
        return CopiedRows(partial, final, rows, nowMillis, started, schema.filter { it.type != "table" }.map { it.sql })
    }

    /**
     * Indexes and triggers after the rows, then the check, on the new file's own connection; no lock is held. False when
     * the copy failed its check (it is removed), or was erased meanwhile.
     */
    internal fun checkCopy(copied: CopiedRows, checkpoint: (Point) -> Unit = {}): Boolean {
        val partial = copied.partial
        val passed = try {
            indexAndCheck(copied)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // thrown on unless the copy itself was erased
            if (partial.exists()) throw failure
            Logger.i(TAG, "The copy was erased before it was checked")
            return false
        }
        dropEmptyCompanions(partial)
        if (!passed) deleteWithCompanions(partial) else checkpoint(Point.CHECKED)
        return passed
    }

    private fun indexAndCheck(copied: CopiedRows): Boolean = separateConnection(copied.partial, create = false).use { db ->
            copied.afterTheRows.forEach { db.execSQL(it) }
            db.rawQuery("PRAGMA integrity_check", null).use { c ->
                val lines = buildList { while (c.moveToNext()) add(c.getString(0)) }
                (lines == listOf("ok")).also { ok -> if (!ok) Logger.e(TAG, "The backup failed its integrity check: ${lines.take(5)}") }
            }
        }

    /**
     * Gives a checked copy its final name and drops the older ones; on the copies' queue, so it is wholly before or after
     * a clear. Null when the copy was erased meanwhile.
     */
    internal fun publish(copied: CopiedRows, checkpoint: (Point) -> Unit = {}): Result? {
        val partial = copied.partial
        val final = copied.final
        val nowMillis = copied.nowMillis
        if (!partial.exists()) {
            Logger.i(TAG, "The copy was erased before it was named")
            return null
        }
        check(LocalNewFile.moveIfAbsent(partial, final)) { "could not rename the backup" }
        checkpoint(Point.RENAMED)
        // P12-04: stamped with the same clock as its name and the due check.
        final.setLastModified(nowMillis)
        prune(checkNotNull(final.parentFile), keep = final, nowMillis = nowMillis)
        val millis = (System.nanoTime() - copied.startedNanos) / 1_000_000
        Logger.i(TAG, "Backed up ${copied.rows} rows (${final.length()} bytes) in $millis ms")
        return Result(final, millis, copied.rows)
    }

    /**
     * The tables only the compatibility store writes, inside its Mutex: the only ones a foreign key may join. While
     * [copy] runs with `foreign_keys=OFF` outside its transaction, a DAO write that does not take that Mutex (history,
     * auto-save index, row sets) can land on the shared connection; with a foreign key on its table a CASCADE would
     * silently not run. Making those writes wait for the Mutex instead would reach into every store and put the
     * store's lock under their index lock -> purge Mutex -> transaction order. CompatUserDataBackupTest fails when a
     * foreign key joins any other table.
     */
    internal fun writtenOnlyUnderTheStoresMutex(table: String): Boolean =
        table.startsWith("compat_") || table == "archive_report_outbox" || table == "watch_result"

    /** Keeps the [GENERATIONS] newest backups (only this class's files: final names, then temporary leftovers). */
    fun prune(directory: File, keep: File? = null, nowMillis: Long? = null) {
        val all = backups(directory)
        if (keep == null || nowMillis == null) {
            all.drop(GENERATIONS).forEach { deleteWithCompanions(it) }
            return
        }
        // P12-04: backups made while the clock ran ahead (named and stamped in the future) sorted before the one just
        // made, which was then deleted at once - every start copied again and kept nothing new. The one just made is
        // always kept, and those from a clock ahead of it go.
        val ahead = all.filter { it != keep && it.lastModified() > nowMillis + CLOCK_AHEAD_SLACK_MILLIS }
        ahead.forEach { deleteWithCompanions(it) }
        all.filter { it != keep && it !in ahead }.drop(GENERATIONS - 1).forEach { deleteWithCompanions(it) }
    }

    /** A backup stamped further ahead of the clock than this was made while the clock was wrong. */
    private const val CLOCK_AHEAD_SLACK_MILLIS = 60 * 60 * 1000L

    /** A temporary file left by a copy that did not finish (the process was killed): never a backup. */
    private fun removePartials(directory: File) {
        directory.listFiles().orEmpty().filter { it.name.contains(PARTIAL_SUFFIX) }.forEach { it.delete() }
    }

    private fun uniqueName(directory: File, nowMillis: Long): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMillis))
        return generateSequence(0) { it + 1 }.map { n -> File(directory, if (n == 0) "$stamp.db" else "$stamp-$n.db") }
            .first { !it.exists() }
    }

    private data class SchemaItem(val type: String, val name: String, val table: String, val sql: String)

    private fun ClassicSql.exists(query: String): Boolean = rawQuery(query, null).use { it.moveToFirst() }

    private fun separateConnection(file: File, create: Boolean): SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, null,
        SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS or (if (create) SQLiteDatabase.CREATE_IF_NECESSARY else 0),
        RefuseOnCorruption,
    ).also { db ->
        // NEW-01: a device whose default is PERSIST would leave a non-empty -journal beside each backup. Gemini 12-07
        // Low: a failure here closes the connection it opened.
        try {
            db.rawQuery("PRAGMA main.journal_mode=DELETE", null).use { it.moveToFirst() }
        } catch (failure: Throwable) {
            val _ = runCatching { db.close() }
            throw failure
        }
    }

    /** The default journal mode leaves an empty -journal beside a closed file (12-S0). */
    private fun dropEmptyCompanions(file: File) {
        listOf("-journal", "-wal", "-shm").map { File(file.path + it) }.filter { it.exists() && it.length() == 0L }.forEach { it.delete() }
    }

    private fun deleteWithCompanions(file: File) {
        listOf("", "-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
    }

    private fun quote(identifier: String) = "\"" + identifier.replace("\"", "\"\"") + "\""

    /** The backup's own connections delete nothing on corruption (the framework's default handler would). */
    private object RefuseOnCorruption : DatabaseErrorHandler {
        override fun onCorruption(dbObj: SQLiteDatabase) {
            val _ = runCatching { if (dbObj.isOpen) dbObj.close() }
            throw SQLiteDatabaseCorruptException("corruption found in the backup (nothing deleted): ${dbObj.path}")
        }
    }
}
