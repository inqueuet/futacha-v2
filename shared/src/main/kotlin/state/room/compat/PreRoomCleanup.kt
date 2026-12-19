package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.replaceStoredFileOrThrow
import com.valoser.futacha.shared.util.readTextWithin
import androidx.sqlite.db.SupportSQLiteDatabase
import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.util.Logger
import java.io.File

/**
 * 12-S3 (design part 2, 1-3 "控えを消す条件" and 3-3): the copy before the migration and the moved-aside sources
 * (`noBackupFilesDir/pre-room/`) are deleted, and the tables of what the imports skipped (`*_skipped`) emptied, once
 * every source of the creation number has been done (imported, and its files moved aside) for [RETENTION_MILLIS] AND
 * for [RETENTION_STARTS] starts after the one that first saw it done.
 *
 * Run once per start on the user's database, at 15 on Room's connection, after the gate opened (and after the daily
 * backup of that start). The day and the starts are columns of `room_migration_state` (design 1-3): `sources_done_at`,
 * `starts_since_done`, `pre_room_cleaned_at`.
 *
 * A source not done (any more: a restore brought an older state back) clears the count, so it starts again once
 * everything is done. The deletion goes copy first: once the copy is gone, "控えから戻す" no longer offers it (it then
 * falls back to the daily backups), so a deletion cut short never leaves a copy whose moved-aside sources are half
 * gone. Then the rest of the directory, then the `*_skipped` tables and `pre_room_cleaned_at` in one transaction. Each
 * step can be repeated: a start killed in between finishes on the next one.
 */
class PreRoomCleanup(
    private val preRoomDirectory: File,
    private val sources: List<Source>,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Tests: called at each [Point]; throwing there stops the run as a killed process would. */
    private val checkpoint: (Point) -> Unit = {},
) {
    /**
     * A source of the creation number: [name] is its room_import mark (and its folder under `pre-room/<number>/`);
     * [inPlace] is true while any of its files are still where it was read from (not moved aside yet).
     */
    class Source(val name: String, val inPlace: () -> Boolean)

    enum class Point { COUNTED, COPIES_DELETED, DIRECTORY_DELETED, CLEANED }

    sealed interface Outcome {
        /** No creation number, or a source not imported or not moved aside yet. */
        data object NotDone : Outcome
        /** Every source done; kept until both limits are passed. */
        data class Waiting(val doneAtMillis: Long, val starts: Int) : Outcome
        data class Cleaned(val skippedRows: Int) : Outcome
        data object AlreadyCleaned : Outcome
    }

    fun runAtStart(db: SupportSQLiteDatabase): Outcome {
        val hasState = db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='${MigrationStamp.TABLE}'").use { it.moveToFirst() }
        if (!hasState) return Outcome.NotDone
        MigrationStamp.ensureCleanupColumns(db)
        val state = db.query("SELECT sources_done_at, starts_since_done, pre_room_cleaned_at FROM ${MigrationStamp.TABLE} WHERE id=1").use { c ->
            if (!c.moveToFirst()) null else State(if (c.isNull(0)) null else c.getLong(0), c.getInt(1), if (c.isNull(2)) null else c.getLong(2))
        } ?: return Outcome.NotDone
        if (state.cleanedAt != null) return Outcome.AlreadyCleaned
        val done = sources.all { source -> hasMark(db, source.name) && !source.inPlace() }
        if (!done) {
            if (state.doneAt != null || state.starts != 0) {
                db.execSQL("UPDATE ${MigrationStamp.TABLE} SET sources_done_at=NULL, starts_since_done=0 WHERE id=1")
            }
            return Outcome.NotDone
        }
        val now = nowMillis()
        if (state.doneAt == null) {
            db.execSQL("UPDATE ${MigrationStamp.TABLE} SET sources_done_at=?, starts_since_done=0 WHERE id=1", arrayOf<Any>(now))
            checkpoint(Point.COUNTED)
            return Outcome.Waiting(now, 0)
        }
        val starts = state.starts + 1
        db.execSQL("UPDATE ${MigrationStamp.TABLE} SET starts_since_done=? WHERE id=1", arrayOf<Any>(starts))
        checkpoint(Point.COUNTED)
        val elapsed = now - state.doneAt
        if (elapsed < RETENTION_MILLIS || starts < RETENTION_STARTS) return Outcome.Waiting(state.doneAt, starts)

        preRoomDirectory.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("pre-room-") }.forEach { copy ->
            check(copy.delete() || !copy.exists()) { "could not delete ${copy.name}" }
        }
        checkpoint(Point.COPIES_DELETED)
        check(preRoomDirectory.deleteRecursively() || !preRoomDirectory.exists()) { "could not delete ${preRoomDirectory.name}" }
        checkpoint(Point.DIRECTORY_DELETED)
        var skippedRows = 0
        db.beginTransaction()
        try {
            skippedTables(db).forEach { table -> skippedRows += db.delete(table, null, null) }
            db.execSQL("UPDATE ${MigrationStamp.TABLE} SET pre_room_cleaned_at=? WHERE id=1", arrayOf<Any>(now))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        checkpoint(Point.CLEANED)
        Logger.i(TAG, "Deleted ${preRoomDirectory.name}/ and $skippedRows skipped rows, ${elapsed / DAY_MILLIS} days and $starts starts after every source was done")
        return Outcome.Cleaned(skippedRows)
    }

    /**
     * P12-15 / R-5 / S-3 (owner, 2026-12-06): clearing all history deletes `pre-room/` and empties the `*_skipped`
     * tables now, without waiting for the retention: both can hold history from before the move. Sources still in
     * place are untouched (their imports read them there); `pre_room_cleaned_at` is set only once every source is done,
     * so a source moved aside later is still cleaned the usual way. Copies first, as in [runAtStart].
     *
     * Gemini 12-07 H-08: when not every source is done, the time of the erase is written to `erased-<number>`, so a
     * daily backup taken after it is still offered by [CompatDatabaseRestore.candidate] (deleting `pre-room-<number>.db`
     * took away its sign that nothing was cleaned yet, and every later backup missing a mark was refused).
     */
    fun eraseNow(db: SupportSQLiteDatabase) {
        preRoomDirectory.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("pre-room-") }.forEach { copy ->
            check(copy.delete() || !copy.exists()) { "could not delete ${copy.name}" }
        }
        check(preRoomDirectory.deleteRecursively() || !preRoomDirectory.exists()) { "could not delete ${preRoomDirectory.name}" }
        val hasState = db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='${MigrationStamp.TABLE}'").use { it.moveToFirst() }
        val done = hasState && sources.all { source -> hasMark(db, source.name) && !source.inPlace() }
        db.beginTransaction()
        try {
            skippedTables(db).forEach { table -> db.delete(table, null, null) }
            if (done) {
                MigrationStamp.ensureCleanupColumns(db)
                db.execSQL(
                    "UPDATE ${MigrationStamp.TABLE} SET pre_room_cleaned_at=? WHERE id=1 AND pre_room_cleaned_at IS NULL",
                    arrayOf<Any>(nowMillis()),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        val number = if (hasState) MigrationStamp.read(db)?.creationNumber else null
        if (!done && number != null) {
            check(preRoomDirectory.isDirectory || preRoomDirectory.mkdirs()) { "could not make ${preRoomDirectory.name}" }
            replaceStoredFileOrThrow(File(preRoomDirectory, "$ERASED_PREFIX$number"), nowMillis().toString().encodeToByteArray()) { "could not mark pre-room erased" }
        }
    }

    private data class State(val doneAt: Long?, val starts: Int, val cleanedAt: Long?)

    private fun hasMark(db: SupportSQLiteDatabase, source: String): Boolean {
        val hasTable = db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='${MigrationStamp.IMPORT_TABLE}'").use { it.moveToFirst() }
        return hasTable && db.query("SELECT 1 FROM ${MigrationStamp.IMPORT_TABLE} WHERE source=?", arrayOf<Any?>(source)).use { it.moveToFirst() }
    }

    /** Every table of what an import skipped (`history_skipped`, and the later batches' own). */
    private fun skippedTables(db: SupportSQLiteDatabase): List<String> =
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name LIKE '%\\_skipped' ESCAPE '\\'").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    companion object {
        private const val TAG = "PreRoomCleanup"
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000
        const val RETENTION_MILLIS = 30 * DAY_MILLIS
        const val RETENTION_STARTS = 10
        private const val ERASED_PREFIX = "erased-"

        /** When [eraseNow] last ran for [number] while a source was not done, or null. Goes with `pre-room/`. */
        fun erasedAt(preRoomDirectory: File, number: String): Long? =
            runCatching { File(preRoomDirectory, "$ERASED_PREFIX$number").readTextWithin(com.valoser.futacha.shared.util.SMALL_STATE_FILE_MAX_BYTES).trim().toLong() }.getOrNull()
    }
}
