package com.valoser.futacha.shared.state.room

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.valoser.futacha.shared.util.Logger
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** A corrupt database was moved to [asideFile] and nothing was opened in its place. */
class CorruptDatabaseSetAsideException(val asideFile: File) : IllegalStateException("corrupt database set aside as ${asideFile.name}")

/**
 * Moves the database at [path] and its journals into [asideDirectory] under names prefixed with [prefix]. The main
 * file goes first, so a reader that finds it aside finds its bytes there. Returns the main file's new place (or the
 * place it would have had when only journals were left).
 */
internal fun setDatabaseFilesAside(path: String, asideDirectory: File, prefix: String): File {
    asideDirectory.mkdirs()
    var main: File? = null
    val files = listOf("", "-journal", "-wal", "-shm").map { File(path + it) }.filter(File::exists)
    // Never over an earlier set-aside of the same time (a clock set back): renameTo replaced it, and with it the copy
    // the person could still take back.
    val free = com.valoser.futacha.shared.util.LocalNewFile.freePrefix(asideDirectory, prefix, files.map { it.name })
    fun moved(file: File, target: File): Boolean = try {
        com.valoser.futacha.shared.util.LocalNewFile.moveIfAbsent(file, target).also { check(it) { "${target.name} is taken" } }
    } catch (_: java.nio.file.NoSuchFileException) {
        false // the folder was deleted meanwhile: made again below
    }
    files.forEach { file ->
        val target = File(asideDirectory, free + file.name)
        // Gemini 12-07 M-05: "clear all history" may delete db-aside/ meanwhile. Not under its lock: this runs on a
        // thread holding the database's connection, and the clear takes the lock before that connection.
        // r2 R2-H6: mkdirs() is false when another thread made the directory again first; that is not a failure.
        check(moved(file, target) || ((asideDirectory.mkdirs() || asideDirectory.isDirectory) && moved(file, target))) {
            "could not set ${file.name} aside"
        }
        if (main == null) main = target
    }
    pruneAsideGenerations(asideDirectory, keep = asideGenerationOf(free))
    return main ?: File(asideDirectory, free + File(path).name)
}

/** P12-15 / R-5 (owner, 2026-12-06): how many set-aside events `db-aside/` keeps (each a database and its journals). */
internal const val ASIDE_GENERATIONS = 3

private val beforeRestoreStamp = Regex("-before-restore-(\\p{Nd}+)")
private val leadingStamp = Regex("^(\\p{Nd}+)-")

/** The event a `db-aside/` name belongs to: its millisecond stamp; null for a name this app did not make. */
internal fun asideGenerationOf(name: String): Long? =
    (beforeRestoreStamp.find(name) ?: leadingStamp.find(name))?.groupValues?.get(1)?.toLongOrNull()

/**
 * Keeps the newest [generations] events of [directory] and [keep] (the one just set aside, whatever a clock set back
 * makes it sort as); the files of older events go. A name without a stamp is never deleted.
 */
internal fun pruneAsideGenerations(directory: File, keep: Long?, generations: Int = ASIDE_GENERATIONS) {
    val byEvent = directory.listFiles().orEmpty().filter(File::isFile)
        .mapNotNull { file -> asideGenerationOf(file.name)?.let { it to file } }
        .groupBy({ it.first }, { it.second })
    val kept = byEvent.keys.sortedDescending().take(generations).toSet() + listOfNotNull(keep)
    byEvent.filterKeys { it !in kept }.values.flatten().forEach { file ->
        if (!file.delete() && file.exists()) Logger.w("SetAside", "Could not delete ${file.name}")
    }
}

/**
 * Deletes [file] (and its journals) only when it is a database without a table of its own (the framework's
 * android_metadata does not count): the empty file a framework retry makes after the real one was set aside.
 */
internal fun removeEmptyRecreation(file: File) {
    if (!file.exists()) return
    val empty = file.length() == 0L || runCatching {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE name<>'android_metadata'", null).use { it.moveToFirst(); it.getLong(0) == 0L }
        }
    }.getOrDefault(false)
    if (empty) listOf("", "-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
}

/**
 * 12-S1 (design part 2, 1-2): the framework's error handler without its deletion, for the connections that are not
 * Room's (the version read, today's helper creating or upgrading a file, the 14 -> 15 change, the helper at 14).
 *
 * The default handler deletes a corrupt file, and SQLiteDatabase.open() then opens it again, which with
 * CREATE_IF_NECESSARY makes a new empty database. Here the file and its journals are moved aside and the handler
 * throws [CorruptDatabaseSetAsideException], so open() stops instead of opening again: nothing is left at the
 * original path. The same happens for corruption found later on an open connection.
 */
/**
 * R-3: the database paths whose files are being moved aside right now. Marked before the rename and cleared after the
 * owner was told ([SetAsideDatabaseErrorHandler]'s and the helper's onSetAside), so a registry that looks at the file
 * in between does not take the vanished file for a replaced one and open the path again.
 */
object SetAsideInProgress {
    // Gemini 12-07 Low: counted, so the first of two set-asides of one file to finish does not clear the other's mark.
    private val paths = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun contains(file: File): Boolean = paths.containsKey(file.absolutePath)
    internal fun <T> during(path: String, block: () -> T): T {
        val key = File(path).absolutePath
        paths.merge(key, 1, Int::plus)
        try { return block() } finally { paths.computeIfPresent(key) { _, n -> if (n > 1) n - 1 else null } }
    }
}

class SetAsideDatabaseErrorHandler(
    private val asideDirectory: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val onSetAside: (File) -> Unit = {},
) : DatabaseErrorHandler {
    private val lock = Any()
    @Volatile var setAsideFile: File? = null
        private set

    override fun onCorruption(dbObj: SQLiteDatabase) {
        val path = dbObj.path
        if (path == null || path == ":memory:") throw IllegalStateException("corruption in an in-memory database")
        val aside = SetAsideInProgress.during(path) {
            val aside = synchronized(lock) {
                setAsideFile ?: setDatabaseFilesAside(path, asideDirectory, "${nowMillis()}-").also { setAsideFile = it }
            }
            val _ = runCatching { if (dbObj.isOpen) dbObj.close() }
            onSetAside(aside)
            aside
        }
        throw CorruptDatabaseSetAsideException(aside)
    }
}

/**
 * 12-S0 (design 8-4), used for the compatibility database since 12-S1: Room's helper without its two ways of
 * deleting a database.
 *
 * - On corruption the framework's default deletes the file. Here the file and its journals are moved to
 *   [asideDirectory] (names prefixed with the time) instead, before the connection is closed (closing first let
 *   another thread see the closed connection fail while the bytes were still at the old path).
 * - The framework helper then waits 0.5 s and opens again, which with the file gone makes a new empty database
 *   (8-2 #12). So the helper itself refuses: after a set-aside, opening throws [CorruptDatabaseSetAsideException].
 * - allowDataLossOnRecovery is always false (that path deletes and retries).
 * - [configure] runs after the inner onConfigure (the compatibility database's foreign keys and secure_delete).
 * - With [allowCreate] false, an onCreate (the file was missing or empty) throws before the inner one runs.
 */
class SetAsideOnCorruptionOpenHelperFactory(
    private val asideDirectory: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
    private val configure: (SupportSQLiteDatabase) -> Unit = {},
    private val allowCreate: Boolean = true,
    private val onSetAside: (File) -> Unit = {},
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val setAside = AtomicReference<File?>(null)
        val lock = Any()
        val inner = configuration.callback
        val callback = object : SupportSQLiteOpenHelper.Callback(inner.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                inner.onConfigure(db)
                configure(db)
            }
            override fun onCreate(db: SupportSQLiteDatabase) {
                setAside.get()?.let { throw CorruptDatabaseSetAsideException(it) } // never build on the empty retry
                check(allowCreate) { "this database is never created here: ${configuration.name}" }
                inner.onCreate(db)
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onUpgrade(db, oldVersion, newVersion)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onDowngrade(db, oldVersion, newVersion)
            override fun onOpen(db: SupportSQLiteDatabase) = inner.onOpen(db)
            override fun onCorruption(db: SupportSQLiteDatabase) {
                val path = db.path ?: return // an in-memory database has nothing to keep
                // One set-aside per helper, finished before the connection is closed: a caller whose statement fails
                // because of the close (or of the corruption, on another thread) finds the bytes aside already.
                SetAsideInProgress.during(path) {
                    val aside = synchronized(lock) {
                        setAside.get() ?: setDatabaseFilesAside(path, asideDirectory, "${nowMillis()}-").also { setAside.set(it) }
                    }
                    val _ = runCatching { db.close() }
                    onSetAside(aside)
                }
            }
        }
        val helper = delegate.create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(callback)
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .build()
        )
        return object : SupportSQLiteOpenHelper by helper {
            override val writableDatabase: SupportSQLiteDatabase get() = checked { helper.writableDatabase }
            override val readableDatabase: SupportSQLiteDatabase get() = checked { helper.readableDatabase }
            private inline fun checked(open: () -> SupportSQLiteDatabase): SupportSQLiteDatabase {
                setAside.get()?.let { throw refused(it, null) }
                val db = try { open() } catch (error: Throwable) {
                    setAside.get()?.let { throw refused(it, error) }
                    throw error
                }
                setAside.get()?.let { throw refused(it, null) }
                return db
            }

            /**
             * The framework opens again after a corruption (SQLiteDatabase.open, then the helper's own retry), and
             * with the file moved aside that makes a new empty one at the old path. It holds nothing (its onCreate
             * was refused above), so it goes: no empty database stays where the user's was.
             */
            private fun refused(aside: File, error: Throwable?): CorruptDatabaseSetAsideException {
                val _ = runCatching { helper.close() }
                configuration.name?.let { name -> removeEmptyRecreation(configuration.context.getDatabasePath(name)) }
                return CorruptDatabaseSetAsideException(aside).apply { error?.let(::addSuppressed) }
            }
        }
    }
}
