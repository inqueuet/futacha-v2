package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.DiskSpace
import com.valoser.futacha.shared.util.moveStoredFileOrThrow
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.valoser.futacha.shared.state.classicstore.ClassicSql
import com.valoser.futacha.shared.state.classicstore.ClassicDatabaseHelper
import com.valoser.futacha.shared.state.classicstore.ClassicDatabaseSchema
import com.valoser.futacha.shared.state.classicstore.FrameworkCompatSql
import com.valoser.futacha.shared.state.classicstore.IncompatibleNewerCompatibilityDatabaseException
import com.valoser.futacha.shared.state.classicstore.SupportCompatSql
import com.valoser.futacha.shared.state.room.CorruptDatabaseSetAsideException
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.state.room.MigrationStoppedException
import com.valoser.futacha.shared.state.room.PreRoomCopy
import com.valoser.futacha.shared.state.room.SetAsideDatabaseErrorHandler
import com.valoser.futacha.shared.state.room.SetAsideOnCorruptionOpenHelperFactory
import com.valoser.futacha.shared.util.Logger
import java.io.File

/**
 * The compatibility database could not be opened and must not be opened in its place (design part 2, 1-4: corrupt
 * and set aside, version 18 and up, Room's schema check, the foreign-key check, the creation numbers disagree). The
 * gate stays closed and the app shows the stop screen. [setAside] is where a corrupt file went (null: untouched).
 * [newerFile]: the file is version 18 or newer - made by a newer app, which cannot be replaced by this older one, so
 * no backup is offered for it (restoring would set the newer data aside for older data).
 */
class CompatDatabaseStoppedException(val reason: String, val setAside: File?, cause: Throwable? = null, val newerFile: Boolean = false) :
    MigrationStoppedException(reason, cause)

/** Why a file stays at 14 under today's helper this start (design part 2, 1-2 step 4 and 1-3's table). */
sealed interface CompatLegacyReason {
    /** Not enough space for the migration; [requiredBytes] is shown in the settings. Checked again every start. */
    data class NoSpace(val requiredBytes: Long, val usableBytes: Long) : CompatLegacyReason
    /** The 14 -> 15 change (or the copy before it) failed on [failures] starts; from 10 on it is not tried again. */
    data class SchemaChangeFailed(val failures: Int, val tried: Boolean) : CompatLegacyReason
    /** Tests only: the statement log's (a) side runs on today's helper. */
    data object ForcedForTest : CompatLegacyReason
}

/**
 * The move to Room in progress (design part 2, 1-4): which [step] runs, and when the move started ([startedAtUptimeMillis],
 * on [clockMillis]). The screens show "準備中" only once the move has run longer than [SHOW_AFTER_MILLIS]. Later
 * batches add their sources (per-source counts) as further steps.
 */
data class CompatMigrationProgress(val step: Step, val startedAtUptimeMillis: Long) {
    enum class Step(val label: String) {
        COPY("移す前のデータの写しを作っています"),
        SCHEMA("データの形を新しくしています"),
    }

    val stepNumber: Int get() = step.ordinal + 1
    val stepCount: Int get() = Step.entries.size

    /** Shown only when the move runs longer than this (design 1-4); shorter moves show nothing. */
    fun shouldShow(nowUptimeMillis: Long): Boolean = nowUptimeMillis - startedAtUptimeMillis >= SHOW_AFTER_MILLIS

    companion object {
        const val SHOW_AFTER_MILLIS = 1_000L

        /** The clock [startedAtUptimeMillis] is on (monotonic; the screens compare with the same one). */
        fun clockMillis(): Long = System.nanoTime() / 1_000_000
    }
}

/** The compatibility database, opened: on Room (version 17) or, for this start, on today's helper (version 14). */
internal sealed class CompatOpenedDatabase {
    abstract fun readSql(): ClassicSql
    abstract fun writeSql(): ClassicSql
    abstract fun close()

    class OnRoom(val database: FutachaDatabase) : CompatOpenedDatabase() {
        override fun readSql(): ClassicSql = SupportCompatSql(database.openHelper.writableDatabase)
        override fun writeSql(): ClassicSql = SupportCompatSql(database.openHelper.writableDatabase)
        override fun close() = database.close()
    }

    /**
     * [setAside]: the file this start's error handler set aside, if any. Once it is set the helper is not asked for a
     * connection again: the framework helper would open the missing path anew and make an empty version 14 there.
     * The check and the open run under [setAsideLock], which the error handler holds while it sets the file aside, so
     * a corruption on another thread cannot close the connection between them.
     */
    class OnHelper(
        val helper: ClassicDatabaseHelper,
        val reason: CompatLegacyReason,
        internal val setAsideLock: Any = Any(),
        private val setAside: () -> File? = { null },
    ) : CompatOpenedDatabase() {
        override fun readSql(): ClassicSql = FrameworkCompatSql(refusingAfterSetAside { helper.readableDatabase })
        override fun writeSql(): ClassicSql = FrameworkCompatSql(refusingAfterSetAside { helper.writableDatabase })
        override fun close() = helper.close()

        private inline fun refusingAfterSetAside(open: () -> SQLiteDatabase): SQLiteDatabase = synchronized(setAsideLock) {
            setAside()?.let { throw CorruptDatabaseSetAsideException(it) }
            open()
        }
    }
}

/**
 * 12-S1 (design part 2, 1-2 and 1-3 steps 1-4 and 8): opens one compatibility database file. Run once per file and
 * start, on a background thread, before any store reads it ([CompatDatabases] holds the result).
 *
 * 1. The creation number: [numberFile] (only the user's database has one, `noBackupFilesDir/room-migration.number`)
 *    and the database's own record ([MigrationStamp]). A number file without a database stops; nothing new is made.
 *    No number file and no database: today's helper makes version 14 and is closed. Room never makes the file.
 * 2. The version, read on a read-only connection with the non-deleting error handler. Below 14: today's helper
 *    takes it to 14 (with the same handler). 16 and up: stop, untouched.
 * 3. At 14: the space check ([PreRoomCopy.requiredBytes], caches excluded), the copy before Room
 *    (`pre-room/pre-room-<number>.db`), then 14 -> 15 ([CompatSchema15] and `user_version=15`) in one transaction on a
 *    connection of our own, with `PRAGMA foreign_key_check` before it and inside it before the commit (more rows, or
 *    any in a table the change made: stop, rolled back). Not enough space, or the change failing: the file stays at 14
 *    and today's helper opens it for this start (the failure is counted; 10 stop the automatic retries).
 * 4. At 15: Room opens it (TRUNCATE; foreign keys and secure_delete in onConfigure; a corrupt file set aside; onCreate
 *    refused; its schema check failing stops).
 *
 * Every error is either a [CompatDatabaseStoppedException] (stop and tell; the caller keeps it) or anything else
 * (the caller may try again later, as the store did before when an upgrade statement failed).
 */
internal class CompatDatabaseOpener(
    context: Context,
    private val databaseName: String,
    private val numberFile: MigrationNumberFile?,
    private val preRoomDirectory: File,
    private val asideDirectory: File,
    /** The free bytes for a write of the given size on the folder's volume (DiskSpace; tests give their own). */
    private val usableSpace: (File, Long) -> Long = { folder, required -> DiskSpace.freeFor(context, folder, required) },
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val forceHelperForTest: Boolean = false,
    private val onSetAside: (File) -> Unit = {},
    /** Tests: called at each [Point]; throwing there makes that step fail. */
    private val checkpoint: (Point) -> Unit = {},
    /**
     * Where the user's database's daily backups go (design 1-5); null for other files, which get none. Two
     * generations of them are part of the space a migration needs (1-3 step 2).
     */
    private val backupDirectory: File? = null,
    private val uptimeMillis: () -> Long = { CompatMigrationProgress.clockMillis() },
) {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    enum class Point { BEFORE_HELPER, NUMBER_IN_DATABASE, NUMBER_IN_FILE, COPY_WRITTEN, INSIDE_SCHEMA_CHANGE, SCHEMA_CHANGED, BEFORE_ROOM }

    val file: File = context.getDatabasePath(databaseName)

    /**
     * The move's progress (design 1-4, "準備中"): set when the copy before Room starts and at each later step, null
     * once it is over (moved, or left at 14). [CompatDatabases] passes it on to the screens.
     */
    @Volatile internal var onProgress: (CompatMigrationProgress?) -> Unit = {}

    /** Tests: runs inside the 14 -> 15 transaction on its connection, before the foreign-key check after it. */
    internal var insideSchemaChangeForTest: (SQLiteDatabase) -> Unit = {}

    private val setAsideHandler = SetAsideDatabaseErrorHandler(asideDirectory, nowMillis, onSetAside)

    /**
     * Held while a corruption sets the file aside, and by [CompatOpenedDatabase.OnHelper] across its set-aside check
     * and the helper's open: a corruption on another thread cannot close the connection between the two, which made
     * the framework helper open the missing path anew (an empty version 14 where the user's file was).
     */
    internal val setAsideLock = Any()

    private val errorHandler = android.database.DatabaseErrorHandler { db ->
        synchronized(setAsideLock) { setAsideHandler.onCorruption(db) }
    }

    fun open(): CompatOpenedDatabase = stoppingOnSetAside {
        finishInterruptedRestore()
        val fileNumber = numberFile?.read()
        if (!file.exists()) {
            if (fileNumber != null) stop("the number file has $fileNumber but there is no database (set aside or deleted?)")
            withHelper()
        }
        var version = readVersion()
        if (version >= FUTURE_VERSION) stop("version $version is newer than this build reads (${FutachaDatabase.VERSION})", newerFile = true)
        if (version < ClassicDatabaseSchema.version) {
            withHelper()
            version = readVersion()
            check(version == ClassicDatabaseSchema.version) { "today's helper left version $version" }
        }
        if (forceHelperForTest) return@stoppingOnSetAside openHelper(CompatLegacyReason.ForcedForTest)
        val number = stamp(version, fileNumber)
        if (version == ClassicDatabaseSchema.version) {
            migrate(number)?.let { reason -> return@stoppingOnSetAside openHelper(reason) }
        }
        openRoom()
    }

    /**
     * A restore stopped between setting the database aside and renaming its copy into place (audit 2026-12-08 G01) left
     * no database but a whole, synced `.restoring` copy. Without a number file the next open made a new empty file in
     * its place, so the whole history looked gone. The copy is put in place as the restore would have, and the number
     * file, when lost too, gets the copy's own number (as [CompatDatabaseRestore.restore] does).
     */
    private fun finishInterruptedRestore() {
        // External review 2026-12-08: a copy a restore was still writing is never adopted; it is deleted here.
        CompatDatabaseRestore.companions(File(file.path + CompatDatabaseRestore.COPYING_SUFFIX)).forEach { it.delete() }
        val restoring = File(file.path + CompatDatabaseRestore.TEMP_SUFFIX)
        if (file.exists()) {
            // The restore stopped before the database was set aside, and the person tries that one again. The copy goes (what
            // it was made from is still there): left here, a database lost months later was silently replaced by it.
            CompatDatabaseRestore.companions(restoring).forEach { it.delete() }
            return
        }
        if (!restoring.isFile) return
        // A restore stopped after the database itself was set aside left its -journal / -wal / -shm here (they went
        // after it before the fix); the restored file must not be opened with them. Set aside as the restore names them.
        val leftovers = CompatDatabaseRestore.companions(file).drop(1).filter(File::exists)
        if (leftovers.isNotEmpty()) {
            check(asideDirectory.isDirectory || asideDirectory.mkdirs()) { "could not make $asideDirectory" }
            // Never over an earlier set of the same time (a clock set back): the move renames over a file that is there.
            val asideName = com.valoser.futacha.shared.util.LocalNewFile.freePrefix(
                asideDirectory, "${file.name}-before-restore-${nowMillis()}", leftovers.map { it.name.removePrefix(file.name) },
            )
            leftovers.forEach { leftover ->
                moveStoredFileOrThrow(leftover, File(asideDirectory, asideName + leftover.name.removePrefix(file.name))) {
                    "could not set ${leftover.name} aside"
                }
            }
        }
        moveStoredFileOrThrow(restoring, file) { "could not put the restored file in place" }
        if (numberFile != null && numberFile.read() == null) {
            connection(readOnly = true).use(MigrationStamp::read)?.creationNumber?.let(numberFile::write)
        }
        Logger.i(TAG, "Finished a restore stopped before its copy was put in place")
    }

    private fun stop(reason: String, setAside: File? = null, cause: Throwable? = null, newerFile: Boolean = false): Nothing =
        throw CompatDatabaseStoppedException(reason, setAside, cause, newerFile)

    private inline fun <T> stoppingOnSetAside(block: () -> T): T = try {
        block()
    } catch (stopped: CompatDatabaseStoppedException) {
        throw stopped
    } catch (error: Throwable) {
        val aside = generateSequence(error) { it.cause }.filterIsInstance<CorruptDatabaseSetAsideException>().firstOrNull()?.asideFile
            ?: setAsideHandler.setAsideFile
        if (aside != null) stop("the database was corrupt and was set aside as ${aside.name}", aside, error)
        throw error
    }

    /** Today's helper creates the file at 14, or upgrades it to 14, and is closed again. */
    private fun withHelper() {
        checkpoint(Point.BEFORE_HELPER)
        val helper = ClassicDatabaseHelper(context, databaseName, errorHandler)
        try { helper.writableDatabase } finally { helper.close() }
    }

    private fun connection(readOnly: Boolean): SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, null,
        (if (readOnly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE) or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        errorHandler,
    )

    /**
     * The first connection of the sequence is read-write (never creating; the non-deleting handler): a process killed
     * in the middle of a write leaves a hot journal, which only a read-write connection rolls back. A read-only one
     * fails with SQLITE_READONLY_ROLLBACK on every start and the gate never opens. Later reads are read-only.
     */
    private fun readVersion(): Int = connection(readOnly = false).use { it.version }

    /**
     * The creation number in the database and (for the user's database) in the number file, as MigrationStamp
     * decides. Returns the number. A version 15 or 16 file without one was not made by this migration: stop, untouched.
     */
    private fun stamp(version: Int, fileNumberAtStart: String?): String {
        var fileNumber = fileNumberAtStart
        while (true) {
            val state = connection(readOnly = true).use(MigrationStamp::read)
            if (state == null && version != ClassicDatabaseSchema.version) {
                stop("version $version without a creation number (not made by this build's migration)")
            }
            if (numberFile == null) {
                if (state != null) return state.creationNumber
                writeNumberInDatabase()
                continue
            }
            when (val decision = MigrationStamp.decide(state, fileNumber, importVersion = 1)) {
                MigrationStamp.Decision.Fresh -> writeNumberInDatabase()
                is MigrationStamp.Decision.WriteFile -> {
                    numberFile.write(decision.number)
                    fileNumber = decision.number
                    checkpoint(Point.NUMBER_IN_FILE)
                }
                MigrationStamp.Decision.MarkFileWritten -> connection(readOnly = false).use(MigrationStamp::markNumberInFile)
                // 12-S1 imports nothing: both mean the two numbers agree.
                MigrationStamp.Decision.Import, MigrationStamp.Decision.Done -> return checkNotNull(state).creationNumber
                is MigrationStamp.Decision.Stop -> stop(decision.reason)
            }
        }
    }

    private fun writeNumberInDatabase() {
        connection(readOnly = false).use { db ->
            db.beginTransaction()
            try {
                MigrationStamp.writeCreationNumber(db, MigrationStamp.newCreationNumber())
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        checkpoint(Point.NUMBER_IN_DATABASE)
    }

    /** Design 1-3 steps 2-4. Null when the file is at 15 now; otherwise why it stays at 14 this start. */
    private fun migrate(number: String): CompatLegacyReason? {
        val failures = connection(readOnly = true).use(MigrationStamp::schemaFailures)
        if (failures >= MAX_SCHEMA_FAILURES) return CompatLegacyReason.SchemaChangeFailed(failures, tried = false)
        // The clock of "準備中" starts with the space check: counting the contents reads every row, which on a large
        // file takes seconds of its own (on the emulator, 18 million drafts took longer than the copy).
        val started = uptimeMillis()
        onProgress(CompatMigrationProgress(CompatMigrationProgress.Step.COPY, started))
        val required = try {
            connection(readOnly = true).use {
                PreRoomCopy.requiredBytes(it, CACHE_TABLES, backupCopies = if (backupDirectory != null) CompatUserDataBackup.GENERATIONS else 0)
            }
        } catch (failure: Throwable) {
            onProgress(null)
            throw failure
        }
        val usable = usableSpace(generateSequence(preRoomDirectory) { it.parentFile }.first(File::exists), required)
        if (usable < required) {
            onProgress(null)
            Logger.i(TAG, "Not enough space for the move: $required bytes needed, $usable usable; the file stays at 14")
            return CompatLegacyReason.NoSpace(required, usable)
        }
        return try {
            val counted = uptimeMillis()
            copyBeforeRoom(number)
            val copied = uptimeMillis()
            onProgress(CompatMigrationProgress(CompatMigrationProgress.Step.SCHEMA, started))
            changeSchema()
            val changed = uptimeMillis()
            Logger.i(
                TAG,
                "Moved to ${FutachaDatabase.VERSION} in ${changed - started} ms (space check ${counted - started} ms, copy " +
                    "${copied - counted} ms, change ${changed - copied} ms); $required bytes needed, $usable usable",
            )
            null
        } catch (stopped: CompatDatabaseStoppedException) {
            throw stopped
        } catch (corrupt: CorruptDatabaseSetAsideException) {
            throw corrupt
        } catch (failure: Exception) {
            if (setAsideHandler.setAsideFile != null) throw failure
            Logger.e(TAG, "The 14 -> 15 change failed; the file stays at 14 for this start", failure)
            val _ = runCatching { connection(readOnly = false).use(MigrationStamp::countSchemaFailure) }
            CompatLegacyReason.SchemaChangeFailed(failures + 1, tried = true)
        } finally {
            onProgress(null)
        }
    }

    /**
     * Design 1-3 step 3: one copy per creation number, written under a temporary name and renamed over the last one.
     * Written anew on every attempt at the change (the file is still at 14 then): a start that stayed at 14 (no space,
     * the change failed) wrote to the file after the earlier copy, and restoring that copy would lose those writes.
     */
    private fun copyBeforeRoom(number: String) {
        val copy = File(preRoomDirectory, "pre-room-$number.db")
        val partial = File(preRoomDirectory, copy.name + ".partial")
        listOf("", "-journal", "-wal", "-shm").forEach { File(partial.path + it).delete() }
        PreRoomCopy.copyKeepingRowids(file, partial, CACHE_TABLES)
        // The default journal mode on a device is TRUNCATE: the closed copy keeps an empty -journal (12-S0, d1055a4).
        listOf("-journal", "-wal", "-shm").map { File(partial.path + it) }.filter(File::exists).forEach { companion ->
            check(companion.length() == 0L) { "the copy left a non-empty ${companion.name}" }
            check(companion.delete()) { "could not delete ${companion.name}" }
        }
        checkpoint(Point.COPY_WRITTEN)
        moveStoredFileOrThrow(partial, copy) { "could not rename the copy" }
    }

    /** Design 1-3 step 4 and 1-2 step 5, in one transaction on our own connection. */
    private fun changeSchema() {
        var foreignKeyStop: String? = null
        connection(readOnly = false).use { db ->
            val tablesBefore = tables(db)
            val before = foreignKeyViolations(db)
            db.beginTransaction()
            try {
                CompatSchema15.migration14To18.forEach(db::execSQL)
                db.version = FutachaDatabase.VERSION
                checkpoint(Point.INSIDE_SCHEMA_CHANGE)
                insideSchemaChangeForTest(db)
                val after = foreignKeyViolations(db)
                val newTables = tables(db) - tablesBefore
                val grown = after.filter { (table, rows) -> rows > (before[table] ?: 0) || table in newTables }
                if (grown.isEmpty()) db.setTransactionSuccessful()
                else foreignKeyStop = "the change to ${FutachaDatabase.VERSION} left rows without a parent: $grown (before: $before)"
            } finally { db.endTransaction() }
        }
        foreignKeyStop?.let { stop(it) }
        checkpoint(Point.SCHEMA_CHANGED)
        val _ = runCatching { connection(readOnly = false).use(MigrationStamp::resetSchemaFailures) }
    }

    private fun tables(db: SQLiteDatabase): Set<String> =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    /** Rows `PRAGMA foreign_key_check` reports, per table. Old rows without a parent stay: only growth stops. */
    private fun foreignKeyViolations(db: SQLiteDatabase): Map<String, Int> =
        db.rawQuery("PRAGMA foreign_key_check", null).use { c ->
            buildMap { while (c.moveToNext()) merge(c.getString(0), 1, Int::plus) }
        }

    private fun openHelper(reason: CompatLegacyReason): CompatOpenedDatabase.OnHelper {
        val helper = ClassicDatabaseHelper(context, databaseName, errorHandler)
        try {
            helper.writableDatabase
        } catch (newer: IncompatibleNewerCompatibilityDatabaseException) {
            helper.close()
            stop("version ${newer.databaseVersion} is newer than today's helper reads", cause = newer, newerFile = newer.databaseVersion >= FUTURE_VERSION)
        } catch (error: Throwable) {
            helper.close()
            throw error
        }
        return CompatOpenedDatabase.OnHelper(helper, reason, setAsideLock) { setAsideHandler.setAsideFile }
    }

    private fun openRoom(): CompatOpenedDatabase.OnRoom {
        checkpoint(Point.BEFORE_ROOM)
        val database = build(context, databaseName, asideDirectory, nowMillis, onSetAside)
        try {
            database.openHelper.writableDatabase
        } catch (error: Throwable) {
            val _ = runCatching { database.close() }
            val aside = generateSequence(error) { it.cause }.filterIsInstance<CorruptDatabaseSetAsideException>().firstOrNull()
            when {
                aside != null -> stop("the database was corrupt and was set aside as ${aside.asideFile.name}", aside.asideFile, error)
                error is SQLiteException -> throw error
                else -> stop("Room could not open version ${FutachaDatabase.VERSION}: ${error.message}", cause = error)
            }
        }
        return CompatOpenedDatabase.OnRoom(database)
    }

    companion object {
        private const val TAG = "CompatDatabaseOpener"
        const val FUTURE_VERSION = 19
        const val MAX_SCHEMA_FAILURES = 10

        /** Emptied in the copies (design 1-3 step 3 and 1-5) and not counted in the space check. */
        val CACHE_TABLES = setOf("compat_thread_snapshot", "compat_post", "compat_catalog_snapshot", "compat_catalog_item", "compat_closed_batch")

        /**
         * FutachaDatabase over [databaseName] as the app opens it: TRUNCATE, foreign keys and secure_delete as
         * today's helper (onConfigure), a corrupt file set aside (never deleted, nothing opened in its place), and
         * no onCreate: Room never makes this file (design 1-2), its tables come from today's helper and the change
         * to 17. Two migrations, 15 -> 16 ([MIGRATION_15_16]) and 16 -> 17 ([MIGRATION_16_17]), which Room runs in turn: a
         * file a build at 15 or 16 moved stays there until this build opens it; a file at 14 is at 17 before Room sees it.
         */
        fun build(context: Context, databaseName: String, asideDirectory: File, nowMillis: () -> Long, onSetAside: (File) -> Unit): FutachaDatabase =
            Room.databaseBuilder(context.applicationContext, FutachaDatabase::class.java, databaseName)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .openHelperFactory(
                    SetAsideOnCorruptionOpenHelperFactory(
                        asideDirectory = asideDirectory,
                        nowMillis = nowMillis,
                        configure = ::configure,
                        allowCreate = false,
                        onSetAside = onSetAside,
                    )
                )
                .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        throw IllegalStateException("Room must not create $databaseName (design part 2, 1-2)")
                    }
                })
                .build()

        /**
         * 12-S6: the board columns on a file at 15 (frozen, quality/identifiers/schema.txt). Additive, in Room's
         * transaction; Room checks the result against schemas/16.json before anything reads it.
         */
        val MIGRATION_15_16: Migration = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                CompatSchema15.migration15To16.forEach(db::execSQL)
            }
        }

        /**
         * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 7): としあき(仮)'s history columns and history_position on a file at 16
         * (frozen, quality/identifiers/schema.txt). Additive, in Room's transaction; Room checks the result against
         * schemas/17.json.
         */
        val MIGRATION_16_17: Migration = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                CompatSchema15.migration16To17.forEach(db::execSQL)
            }
        }

        /**
         * The deletions' thread URL column on a file at 17 (frozen, quality/identifiers/schema.txt). Additive, in Room's
         * transaction; Room checks the result against schemas/18.json.
         */
        val MIGRATION_17_18: Migration = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                CompatSchema15.migration17To18.forEach(db::execSQL)
            }
        }

        /** ClassicDatabaseHelper.onConfigure's settings. */
        private fun configure(db: SupportSQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
            db.query("PRAGMA secure_delete=ON").use { it.moveToFirst() }
        }
    }
}
