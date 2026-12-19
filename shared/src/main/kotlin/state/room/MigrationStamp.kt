package com.valoser.futacha.shared.state.room

import com.valoser.futacha.shared.util.StoredRead
import com.valoser.futacha.shared.util.StoredWrite
import com.valoser.futacha.shared.util.readStoredFile
import com.valoser.futacha.shared.util.replaceStoredFile
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.util.UUID

/**
 * 12-S0 (design 8-4): the two records of a migration, and the decision they give together.
 *
 * - In the database: a creation number written when the database file is made, a flag saying the number was
 *   copied to the file, and an "imported" mark written in the same transaction as the import.
 * - In a small file (noBackupFilesDir, written whole through StoredFile): the same creation number.
 *
 * When they disagree - the database was set aside and made again, or the file was lost - the migration stops and
 * tells instead of importing again (an import into a new database would bring back history the user deleted).
 */
object MigrationStamp {
    const val TABLE = "room_migration_state"
    /**
     * schema_failures (12-S1, design part 2, 1-3 step 4): how many starts the 14 -> 15 change failed on (10 stop the
     * automatic retries). Nobody has this table yet (12-S0 wrote it only into rehearsal files), so it has the column
     * from the start.
     */
    const val CREATE_SQL =
        "CREATE TABLE IF NOT EXISTS $TABLE(id INTEGER PRIMARY KEY CHECK(id=1), creation_number TEXT NOT NULL, " +
            "number_in_file INTEGER NOT NULL DEFAULT 0, imported_version INTEGER, imported_at INTEGER, " +
            "schema_failures INTEGER NOT NULL DEFAULT 0, " +
            "sources_done_at INTEGER, starts_since_done INTEGER NOT NULL DEFAULT 0, pre_room_cleaned_at INTEGER)"

    /**
     * 12-S3 (design part 2, 1-3, "控えを消す条件"): when every source of the number was first seen done, the starts
     * counted since, and when `pre-room/` and the `*_skipped` tables were emptied ([com.valoser.futacha.shared.state.room.compat.PreRoomCleanup]).
     * In [CREATE_SQL] for files made from now on; [ensureCleanupColumns] adds them to a table made before.
     */
    private val CLEANUP_COLUMNS = listOf(
        "sources_done_at" to "INTEGER",
        "starts_since_done" to "INTEGER NOT NULL DEFAULT 0",
        "pre_room_cleaned_at" to "INTEGER",
    )

    /** Adds the cleanup's columns to a [TABLE] made before they existed (a dev build's file, a copy restored from it). */
    fun ensureCleanupColumns(db: SupportSQLiteDatabase) {
        val have = db.query("PRAGMA table_info($TABLE)").use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
        CLEANUP_COLUMNS.filter { (name, _) -> name !in have }.forEach { (name, declaration) ->
            db.execSQL("ALTER TABLE $TABLE ADD COLUMN $name $declaration")
        }
    }

    /** Design part 2, 1-3 step 1: one mark per imported source, written in the import's transaction. Not an entity. */
    const val IMPORT_TABLE = "room_import"
    const val CREATE_IMPORT_SQL =
        "CREATE TABLE IF NOT EXISTS $IMPORT_TABLE(source TEXT PRIMARY KEY, imported_at INTEGER NOT NULL, rows INTEGER NOT NULL)"

    data class DatabaseState(val creationNumber: String, val numberInFile: Boolean, val importedVersion: Int?)

    fun newCreationNumber(): String = UUID.randomUUID().toString()

    /** In the transaction that creates the database. */
    fun writeCreationNumber(db: SupportSQLiteDatabase, number: String) {
        db.execSQL(CREATE_SQL)
        db.execSQL("INSERT INTO $TABLE(id, creation_number) VALUES(1, ?)", arrayOf(number))
    }

    fun markNumberInFile(db: SupportSQLiteDatabase) = db.execSQL(MARK_NUMBER_IN_FILE)

    private const val MARK_NUMBER_IN_FILE = "UPDATE $TABLE SET number_in_file=1 WHERE id=1"

    /**
     * 12-S1: the same records on a plain framework connection (the compatibility database's opening sequence works
     * on its own connections with a non-deleting error handler, before Room opens the file). In the transaction that
     * writes the number, [IMPORT_TABLE] is created too (design part 2, 1-3 step 1).
     */
    fun writeCreationNumber(db: SQLiteDatabase, number: String) {
        db.execSQL(CREATE_SQL)
        db.execSQL(CREATE_IMPORT_SQL)
        db.execSQL("INSERT INTO $TABLE(id, creation_number) VALUES(1, ?)", arrayOf(number))
    }

    fun markNumberInFile(db: SQLiteDatabase) = db.execSQL(MARK_NUMBER_IN_FILE)

    fun read(db: SQLiteDatabase): DatabaseState? {
        val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='$TABLE'", null).use { it.moveToFirst() }
        if (!exists) return null
        return db.rawQuery("SELECT creation_number, number_in_file, imported_version FROM $TABLE WHERE id=1", null).use { c ->
            if (!c.moveToFirst()) null
            else DatabaseState(c.getString(0), c.getInt(1) == 1, if (c.isNull(2)) null else c.getInt(2))
        }
    }

    fun schemaFailures(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT schema_failures FROM $TABLE WHERE id=1", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun countSchemaFailure(db: SQLiteDatabase) = db.execSQL("UPDATE $TABLE SET schema_failures=schema_failures+1 WHERE id=1")

    fun resetSchemaFailures(db: SQLiteDatabase) = db.execSQL("UPDATE $TABLE SET schema_failures=0 WHERE id=1")

    /** In the same transaction as the import, so the mark and the rows commit or vanish together. */
    fun markImported(db: SupportSQLiteDatabase, version: Int, nowMillis: Long) =
        db.execSQL("UPDATE $TABLE SET imported_version=?, imported_at=? WHERE id=1", arrayOf<Any>(version, nowMillis))

    fun read(db: SupportSQLiteDatabase): DatabaseState? {
        val exists = db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='$TABLE'").use { it.moveToFirst() }
        if (!exists) return null
        return db.query("SELECT creation_number, number_in_file, imported_version FROM $TABLE WHERE id=1").use { c ->
            if (!c.moveToFirst()) null
            else DatabaseState(c.getString(0), c.getInt(1) == 1, if (c.isNull(2)) null else c.getInt(2))
        }
    }

    sealed interface Decision {
        /** No database record and no file: a first start. Create the number (database, then file). */
        data object Fresh : Decision
        /** The database has the number but the file was not written yet (stopped in between): write it now. */
        data class WriteFile(val number: String) : Decision
        /** The file was written but the database flag was not: set the flag. */
        data object MarkFileWritten : Decision
        /** Records agree and nothing is imported yet. */
        data object Import : Decision
        /** Records agree and the import is done. */
        data object Done : Decision
        data class Stop(val reason: String) : Decision
    }

    fun decide(database: DatabaseState?, fileNumber: String?, importVersion: Int): Decision = when {
        database == null && fileNumber == null -> Decision.Fresh
        database == null -> Decision.Stop("the database has no creation number but the file has $fileNumber (database made again?)")
        fileNumber == null && !database.numberInFile -> Decision.WriteFile(database.creationNumber)
        fileNumber == null -> Decision.Stop("the database says its number is in the file, but the file is missing")
        fileNumber != database.creationNumber -> Decision.Stop("creation numbers differ: database ${database.creationNumber}, file $fileNumber")
        !database.numberInFile -> Decision.MarkFileWritten
        database.importedVersion == null -> Decision.Import
        database.importedVersion > importVersion -> Decision.Stop("imported by a newer migration (${database.importedVersion} > $importVersion)")
        else -> Decision.Done
    }
}

/** The creation number's copy outside the database (noBackupFilesDir: never backed up, cleared with the app data). */
class MigrationNumberFile(private val file: File) {
    /**
     * The number; null only when the file is known not to be there (or holds nothing). A file that cannot be read throws:
     * taken for "no number", a restore wrote another number over it and the opening decided on a guess.
     */
    fun read(): String? = when (val stored = readStoredFile(file, com.valoser.futacha.shared.util.SMALL_STATE_FILE_MAX_BYTES)) {
        StoredRead.Missing -> null
        StoredRead.TooLarge -> throw java.io.IOException("the migration number file is larger than it can be")
        is StoredRead.Unreadable -> throw java.io.IOException("the migration number file cannot be read", stored.cause)
        is StoredRead.Content -> stored.bytes.decodeToString().trim().takeIf { it.isNotEmpty() }
    }

    fun write(number: String) {
        val written = replaceStoredFile(file, number.encodeToByteArray())
        if (written is StoredWrite.Failed) throw java.io.IOException("the migration number was not written (${written.stage})", written.cause)
    }
}
