package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File

/**
 * 12-S0 (design 8-4): the migration's order, on throwaway files, so the kill tests can stop it at every step and the
 * next start can be checked. Part 2 builds the real migration on the same order; nothing here touches a user database.
 *
 * One [run] does, as far as [MigrationStamp.decide] lets it:
 * 1. the creation number, in the target database (one transaction) and then in the number file;
 * 2. the copy of the source before anything is changed ([PreRoomCopy], written under a temporary name and renamed,
 *    so a stop in the middle leaves no copy that looks complete);
 * 3. the import: the source's tables and rows (rowids kept) into the target, with the import mark, in one transaction;
 * 4. the source moved aside (the main file first, then its journals; a run that finds only some of them moves the rest).
 *
 * It needs no screen, so a separate process (the debug kill-test service) can run it.
 */
class MigrationRehearsal(
    context: Context,
    private val source: File,
    private val target: File,
    private val numberFile: MigrationNumberFile,
    private val copyDirectory: File,
    private val asideDirectory: File,
    private val importVersion: Int = 1,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    /** Where a kill test may stop the run. Each is reached after the step's work and before the next step's. */
    enum class Point { NUMBER_IN_DATABASE, NUMBER_IN_FILE, COPY_WRITTEN, COPY_RENAMED, INSIDE_IMPORT, IMPORTED, MAIN_FILE_ASIDE }

    sealed interface Outcome {
        data object Done : Outcome
        data class Stopped(val reason: String) : Outcome
    }

    /** The copy for this target's creation number (one per number; a run never copies twice). */
    fun copyFile(number: String): File = File(copyDirectory, "pre-room-$number.db")

    fun run(checkpoint: (Point) -> Unit = {}): Outcome {
        while (true) {
            val state = if (target.exists()) open(target) { MigrationStamp.read(it) } else null
            when (val decision = MigrationStamp.decide(state, numberFile.read(), importVersion)) {
                MigrationStamp.Decision.Fresh -> {
                    target.parentFile?.mkdirs()
                    open(target) { db ->
                        db.beginTransaction()
                        try {
                            MigrationStamp.writeCreationNumber(db, MigrationStamp.newCreationNumber())
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                    }
                    checkpoint(Point.NUMBER_IN_DATABASE)
                }
                is MigrationStamp.Decision.WriteFile -> {
                    numberFile.write(decision.number)
                    checkpoint(Point.NUMBER_IN_FILE)
                }
                MigrationStamp.Decision.MarkFileWritten -> open(target) { MigrationStamp.markNumberInFile(it) }
                MigrationStamp.Decision.Import -> {
                    if (!source.exists()) return Outcome.Stopped("nothing imported and no source at ${source.name}")
                    val number = checkNotNull(state).creationNumber
                    copyBeforeImport(number, checkpoint)
                    import(checkpoint)
                    checkpoint(Point.IMPORTED)
                }
                MigrationStamp.Decision.Done -> {
                    moveSourceAside(checkpoint)
                    return Outcome.Done
                }
                is MigrationStamp.Decision.Stop -> return Outcome.Stopped(decision.reason)
            }
        }
    }

    private fun copyBeforeImport(number: String, checkpoint: (Point) -> Unit) {
        val copy = copyFile(number)
        if (copy.exists()) return
        val partial = File(copyDirectory, copy.name + ".partial")
        listOf("", "-journal", "-wal", "-shm").forEach { File(partial.path + it).delete() }
        val required = PreRoomCopy.requiredBytes(source)
        copyDirectory.mkdirs()
        check(PreRoomCopy.hasSpace(context, copyDirectory, required)) { "not enough space for the copy ($required bytes)" }
        PreRoomCopy.copyKeepingRowids(source, partial)
        // On a device the default journal mode is TRUNCATE, so the closed copy keeps an empty -journal beside it (12-S0,
        // the real device; Robolectric deletes it). An empty one is dropped; a non-empty one means the copy did not close.
        listOf("-journal", "-wal", "-shm").map { File(partial.path + it) }.filter(File::exists).forEach { companion ->
            check(companion.length() == 0L) { "the copy left a non-empty ${companion.name}" }
            check(companion.delete()) { "could not delete ${companion.name}" }
        }
        checkpoint(Point.COPY_WRITTEN)
        check(partial.renameTo(copy)) { "could not rename the copy" }
        checkpoint(Point.COPY_RENAMED)
    }

    private fun import(checkpoint: (Point) -> Unit) {
        open(target) { db ->
            db.execSQL("ATTACH DATABASE ? AS src", arrayOf<Any>(source.path))
            try {
                db.beginTransaction()
                try {
                    val tables = db.query(
                        "SELECT name, sql FROM src.sqlite_master WHERE type='table' AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%' " +
                            "AND name<>'android_metadata' AND name<>'${MigrationStamp.TABLE}' ORDER BY rowid"
                    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
                    tables.forEach { (name, sql) ->
                        db.execSQL(sql)
                        val q = quote(name)
                        val columns = db.query("PRAGMA src.table_info($q)").use { c -> buildList { while (c.moveToNext()) add(quote(c.getString(1))) } }.joinToString(",")
                        if (sql.contains("WITHOUT ROWID", ignoreCase = true)) db.execSQL("INSERT INTO main.$q($columns) SELECT $columns FROM src.$q")
                        else db.execSQL("INSERT INTO main.$q(rowid,$columns) SELECT rowid,$columns FROM src.$q ORDER BY rowid")
                    }
                    MigrationStamp.markImported(db, importVersion, nowMillis())
                    checkpoint(Point.INSIDE_IMPORT)
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            } finally {
                db.execSQL("DETACH DATABASE src")
            }
        }
    }

    private fun moveSourceAside(checkpoint: (Point) -> Unit) {
        asideDirectory.mkdirs()
        listOf("", "-journal", "-wal", "-shm").forEach { suffix ->
            val file = File(source.path + suffix)
            if (!file.exists()) return@forEach
            val moved = File(asideDirectory, file.name)
            if (moved.exists()) check(moved.delete()) { "could not replace ${moved.name}" }
            check(file.renameTo(moved)) { "could not move ${file.name} aside" }
            if (suffix.isEmpty()) checkpoint(Point.MAIN_FILE_ASIDE)
        }
    }

    /** The target through the framework's helper (an absolute name is used as the path). It sets no schema itself. */
    private inline fun <T> open(file: File, block: (SupportSQLiteDatabase) -> T): T {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(file.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        return try { block(helper.writableDatabase) } finally { helper.close() }
    }

    private fun quote(identifier: String) = "\"" + identifier.replace("\"", "\"\"") + "\""
}
