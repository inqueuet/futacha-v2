package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.moveStoredFileOrThrow
import android.database.sqlite.SQLiteDatabase
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import com.valoser.futacha.shared.util.LocalNewFile
import com.valoser.futacha.shared.util.Logger
import java.io.File
import java.io.FileOutputStream

/**
 * 12-S1 (design part 2, 1-5): "控えから戻す" on the stop screen. Only when the person chose it after the warning.
 *
 * - The newest backup that passes `PRAGMA integrity_check` ([CompatUserDataBackup]) is written beside the database
 *   under a temporary name and renamed into place. The file that was there (and its journals) is set aside into
 *   `db-aside/` - never deleted.
 * - No backup yet (the first day): the copy made before the migration (`pre-room/pre-room-<number>.db`) is used. It is
 *   at 14, has the creation number (marked as written to the number file) and no per-source marks (it was made before
 *   any import). The sources moved to `pre-room/<number>/<source>/` go back to where they were first, the number file
 *   is KEPT (it agrees with the copy, so MigrationStamp.decide goes on to "import"; without it the opening stops,
 *   "the database says its number is in the file, but the file is missing"), and the migration runs again on the next
 *   opening.
 *
 * A source's files are kept under `pre-room/<number>/<source>/` at their path relative to the app's data directory
 * (`filesDir`'s parent); a file already at the original place is set aside, not overwritten.
 *
 * Every step leaves something the next attempt can finish: the copy is written first (the database is not touched yet),
 * then the sources go back, then the copy gets the name the next open puts in place ([TEMP_SUFFIX]), then the database is
 * set aside, then the copy is renamed. Named before the sources were back, a restore stopped in between was finished by
 * the next open without them: an empty history was imported as the whole of it, and the kept files were deleted later.
 */
object CompatDatabaseRestore {
    /**
     * The restored copy, whole and with its sources back in place, before its rename; [CompatDatabaseOpener] finishes a
     * restore stopped just before it.
     */
    internal const val TEMP_SUFFIX = ".restoring"
    /**
     * The copy while it is written (external review 2026-12-08). Only a whole, synced copy is renamed to [TEMP_SUFFIX]:
     * a copy that failed part way (the disk full, the database already gone) was adopted by the next open as it was.
     * A leftover is deleted by the next restore and by the next open.
     */
    internal const val COPYING_SUFFIX = ".restoring-copy"
    private const val TAG = "CompatDatabaseRestore"

    /** Tests: called at each point; throwing there stops the restore as a killed process would. */
    enum class Point { COPY_WRITTEN, SOURCE_FILE_BACK, SOURCES_BACK, TEMP_WRITTEN, CURRENT_SET_ASIDE, PLACED }

    sealed interface Source {
        val file: File
        val creationNumber: String?
        /**
         * A daily backup (design 1-5); [takenAtMillis] is its file's time. [unmarkedSources]: the sources it has no
         * room_import mark for (taken before their import); their files moved aside after it come back with it.
         */
        data class Backup(
            override val file: File,
            override val creationNumber: String?,
            val takenAtMillis: Long,
            val unmarkedSources: Set<String> = emptySet(),
        ) : Source
        /** The copy made before the migration; the sources moved aside for [creationNumber] come back with it. */
        data class PreRoom(override val file: File, override val creationNumber: String?) : Source
    }

    /** What the stop screen tells before the person chooses (design 1-5). */
    fun warning(source: Source): String = when (source) {
        is Source.PreRoom -> "移行の前の状態に戻ります。移行の後に書かれた物（履歴・タブ・下書きなど）は失われます。" +
            "オフラインのスレのキャッシュは消えます。"
        is Source.Backup -> "${formatTime(source.takenAtMillis)} の控えの状態に戻ります。その後に書かれた物（履歴・タブ・下書きなど）は失われます。" +
            "オフラインのスレのキャッシュは消えます。"
    }

    /**
     * The newest passing backup whose creation number agrees with [numberFile] (one that disagrees would stop again);
     * else the copy before the migration for that number (any number when there is no number file, the newest).
     * Null: nothing to restore from.
     *
     * 12-S3: a backup without the room_import mark of one of [sources] (taken before that source was imported) is
     * offered only when the source can be imported again after it: its files still in place, or kept under
     * `pre-room/<number>/<source>/` (they come back with it). Once [PreRoomCleanup] deleted `pre-room/`, such a backup
     * would bring back a database whose source is gone (an empty history), so it is passed over; with nothing left,
     * null (the stop screen says there is no backup). While `pre-room-<number>.db` is still there, nothing was cleaned
     * yet, so an unmarked source that is neither in place nor kept never had files and does not count as gone.
     */
    fun candidate(
        backupDirectory: File,
        preRoomDirectory: File,
        numberFile: MigrationNumberFile?,
        sources: List<PreRoomCleanup.Source> = emptyList(),
    ): Source? {
        val number = numberFile?.read()
        CompatUserDataBackup.backups(backupDirectory).forEach { file ->
            val read = runCatching { inspect(file) }.getOrNull() ?: return@forEach
            if (!read.passed) return@forEach
            if (number != null && read.creationNumber != number) return@forEach
            val unmarked = sources.filter { it.name !in read.marks }
            // P12-02: PreRoomCleanup deletes pre-room-<number>.db before anything else. While it is there nothing
            // moved aside was deleted yet, so a source neither in place nor kept never had files (a compat-only
            // user's history, an unused autosave): nothing of it is lost, and the backup is offered.
            // Gemini 12-07 H-08: a backup taken after "clear all history" erased pre-room/ lost nothing either - what it
            // lacks was erased on purpose, and a source imported after it is kept under pre-room/<number>/ as before.
            val nothingCleanedYet = read.creationNumber != null && (
                File(preRoomDirectory, "pre-room-${read.creationNumber}.db").isFile ||
                    // Gemini 12-07 r2 R2-M09: a file system that keeps whole seconds puts a backup taken in the same
                    // second as the clear before it; the clear's time is taken to its second too.
                    PreRoomCleanup.erasedAt(preRoomDirectory, read.creationNumber)?.let { file.lastModified() >= it - it % 1000 } == true
                )
            val lost = if (nothingCleanedYet) emptyList() else unmarked.filterNot { source ->
                source.inPlace() || (read.creationNumber != null && File(preRoomDirectory, "${read.creationNumber}/${source.name}").isDirectory)
            }
            if (lost.isNotEmpty()) {
                Logger.w(TAG, "Not offering ${file.name}: it was taken before ${lost.map { it.name }} moved, and their files are gone")
                return@forEach
            }
            return Source.Backup(file, read.creationNumber, file.lastModified(), unmarked.map { it.name }.toSet())
        }
        val copies = preRoomDirectory.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("pre-room-") && it.name.endsWith(".db") }
            .sortedByDescending { it.lastModified() }
        // Without a number every copy is tried, newest first: a damaged newest one hid a good older one (audit
        // 2026-12-08 G02). With a number only the copy of that name is the one.
        val tried = if (number != null) copies.filter { it.name == "pre-room-$number.db" } else copies
        return tried.firstNotNullOfOrNull { file ->
            runCatching { inspect(file) }.getOrNull()?.takeIf { it.passed }?.let { Source.PreRoom(file, it.creationNumber) }
        }
    }

    /**
     * Puts [source] in place of [database]. [asideDirectory]: where the current file goes. [dataDirectory]: the root
     * a source's files are kept relative to. The caller opens the database again afterwards (CompatDatabases.retry).
     */
    fun restore(
        source: Source,
        database: File,
        asideDirectory: File,
        preRoomDirectory: File,
        dataDirectory: File,
        numberFile: MigrationNumberFile?,
        nowMillis: Long,
        checkpoint: (Point) -> Unit = {},
    ) {
        val temp = File(database.path + TEMP_SUFFIX)
        val copying = File(database.path + COPYING_SUFFIX)
        companions(temp).forEach { it.delete() }
        companions(copying).forEach { it.delete() }
        database.parentFile?.mkdirs()
        val number = source.creationNumber
        // Kept as it is when present (design 1-5). Written only when it was lost too, from the restored file's own record,
        // so the opening finds the two numbers agreeing instead of stopping again. Before anything is made: with no database
        // and no number the next open takes the app for a new one and makes an empty file.
        if (numberFile != null && numberFile.read() == null && number != null) numberFile.write(number)
        copyFile(source.file, copying)
        checkpoint(Point.COPY_WRITTEN)

        if (source is Source.PreRoom && number != null) {
            moveSourcesBack(File(preRoomDirectory, number), dataDirectory, asideDirectory, nowMillis, checkpoint)
        }
        // 12-S3: a backup taken before a source was imported imports it again: its files moved aside since come back.
        if (source is Source.Backup && number != null && source.unmarkedSources.isNotEmpty()) {
            moveSourcesBack(File(preRoomDirectory, number), dataDirectory, asideDirectory, nowMillis, checkpoint) { it in source.unmarkedSources }
        }
        checkpoint(Point.SOURCES_BACK)
        moveStoredFileOrThrow(copying, temp) { "could not name the written copy" }
        checkpoint(Point.TEMP_WRITTEN)

        check(asideDirectory.isDirectory || asideDirectory.mkdirs()) { "could not make $asideDirectory" }
        // An earlier restore's files of the same time (a clock set back) keep their name: these take a free one.
        val asideName = LocalNewFile.freePrefix(
            asideDirectory, "${database.name}-before-restore-$nowMillis", companions(database).map { it.name.removePrefix(database.name) },
        )
        // The journals first (external review 2026-12-08): stopped after the database itself went, they stayed beside the
        // restored file the next open puts in place, and SQLite would read the old file's -wal / -journal with it.
        (companions(database).drop(1) + database).filter(File::exists).forEach { file ->
            val target = File(asideDirectory, asideName + file.name.removePrefix(database.name))
            moveStoredFileOrThrow(file, target) { "could not set ${file.name} aside" }
        }
        checkpoint(Point.CURRENT_SET_ASIDE)

        moveStoredFileOrThrow(temp, database) { "could not put the restored file in place" }
        checkpoint(Point.PLACED)
        // P12-15 / R-5: db-aside/ keeps its newest events, this one always.
        com.valoser.futacha.shared.state.room.pruneAsideGenerations(asideDirectory, keep = nowMillis)
        Logger.i(TAG, "Restored ${source.file.name} (${source.javaClass.simpleName}); the previous file is in ${asideDirectory.name}")
    }

    /**
     * Each file under `<number>/<source>/` (of the sources [which] takes) back to `dataDirectory/<relative path>`.
     * Directories left empty go.
     */
    private fun moveSourcesBack(
        numberDirectory: File,
        dataDirectory: File,
        asideDirectory: File,
        nowMillis: Long,
        checkpoint: (Point) -> Unit,
        which: (String) -> Boolean = { true },
    ) {
        if (!numberDirectory.isDirectory) return
        numberDirectory.listFiles().orEmpty().filter { it.isDirectory && which(it.name) }.forEach { sourceDirectory ->
            sourceDirectory.walkBottomUp().forEach { kept ->
                if (kept.isFile) {
                    val relative = kept.relativeTo(sourceDirectory).path
                    val target = File(dataDirectory, relative)
                    target.parentFile?.mkdirs()
                    if (target.exists()) {
                        check(asideDirectory.isDirectory || asideDirectory.mkdirs())
                        // Named by the whole relative path: two files of one name in different directories, set aside
                        // in the same millisecond, would otherwise land on one name and the second overwrite the first.
                        val asideName = LocalNewFile.freePrefix(asideDirectory, "${asideSafe(relative)}-before-restore-$nowMillis", listOf(""))
                        moveStoredFileOrThrow(target, File(asideDirectory, asideName)) { "could not set ${target.name} aside" }
                    }
                    moveStoredFileOrThrow(kept, target) { "could not move ${kept.name} back" }
                    checkpoint(Point.SOURCE_FILE_BACK)
                } else if (kept.isDirectory && kept.listFiles().isNullOrEmpty()) {
                    kept.delete()
                }
            }
        }
        if (numberDirectory.listFiles().isNullOrEmpty()) numberDirectory.delete()
    }

    /** [marks]: the sources the file's room_import has a mark for. */
    private data class Inspection(val passed: Boolean, val creationNumber: String?, val marks: Set<String> = emptySet())

    private fun inspect(file: File): Inspection =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS) {
            throw android.database.sqlite.SQLiteDatabaseCorruptException("corrupt backup ${file.name} (nothing deleted)")
        }.use { db ->
            val passed = db.rawQuery("PRAGMA integrity_check", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) } == listOf("ok")
            }
            val hasState = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='room_migration_state'", null).use { it.moveToFirst() }
            val number = if (!hasState) null else db.rawQuery("SELECT creation_number FROM room_migration_state WHERE id=1", null)
                .use { if (it.moveToFirst()) it.getString(0) else null }
            val hasMarks = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='room_import'", null).use { it.moveToFirst() }
            val marks = if (!hasMarks) emptySet() else db.rawQuery("SELECT source FROM room_import", null)
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
            Inspection(passed, number, marks)
        }

    private fun copyFile(from: File, to: File) {
        from.inputStream().use { input ->
            FileOutputStream(to).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
    }

    /** A relative path as one file name, told apart from every other path ("%" and the separators escaped). */
    internal fun asideSafe(relative: String): String =
        relative.replace("%", "%25").replace("/", "%2F").replace("\\", "%5C")

    internal fun companions(file: File) = listOf("", "-journal", "-wal", "-shm").map { File(file.path + it) }

    private fun formatTime(millis: Long): String =
        java.text.SimpleDateFormat("M月d日 H:mm", java.util.Locale.JAPAN).format(java.util.Date(millis))
}
