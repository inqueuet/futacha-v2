package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import android.content.Context
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import com.valoser.futacha.shared.state.room.StoreOpenGate
import com.valoser.futacha.shared.util.Logger
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 12-S1 (design part 2, 1-2 and 1-7): the compatibility databases of this process, one per absolute file path. Each is
 * opened once by [CompatDatabaseOpener] on a background thread, and every store on that file shares the result: one
 * FutachaDatabase per file (two Room instances on one file meet SQLITE_BUSY under TRUNCATE).
 *
 * The app starts the user's database ([DEFAULT_NAME]) in Application.onCreate ([start]), before any store reads it; a
 * store's first read or write waits for it ([acquire]). [status] and [gate] tell the screens and the background
 * work whether it opened, is still opening, or stopped. A stop is kept (the same file is not opened again in this
 * process) until [retry]; any other failure is forgotten, so the next read tries again, as the store's own first
 * open did before 12-S1.
 *
 * Tests give each store root its own file name, so they never share an entry. When a file was deleted or replaced
 * under an open entry (an instrumented test's teardown, for instance), the next store gets a new entry; stores
 * holding the old one keep it, as each store kept its own helper before.
 */
object CompatDatabases {
    const val DEFAULT_NAME = "classic_tabs_compat.db"
    /** The user's database's creation number outside it (design 1-2 step 1). Test databases have none. */
    const val NUMBER_FILE_NAME = "room-migration.number"
    const val PRE_ROOM_DIRECTORY = "pre-room"
    const val ASIDE_DIRECTORY = "db-aside"
    /** How long background work waits for the database before leaving the run to the next one (design 1-4). */
    const val BACKGROUND_WAIT_MILLIS = 60_000L

    sealed interface Status {
        data object Opening : Status
        /** Open on Room (version 17), or on today's helper at 14 for this start with [legacyReason]. */
        data class Open(val onRoom: Boolean, val legacyReason: CompatLegacyReason?) : Status
        /**
         * Stop and tell (design 1-4). [setAsidePath]: where a corrupt file went; null when it was not touched.
         * [newerFile]: version 18 or newer (a newer app's data): nothing is offered to restore.
         */
        data class Stopped(val reason: String, val setAsidePath: String?, val newerFile: Boolean = false) : Status
        /** Failed this time (an upgrade statement, an I/O error); the next read tries again. */
        data class Failed(val message: String) : Status
    }

    internal class Entry(val key: String, val file: File, val status: MutableStateFlow<Status>) {
        val gate = StoreOpenGate()
        var attempt: Deferred<CompatOpenedDatabase>? = null
        var opened: CompatOpenedDatabase? = null
        var identity: FileIdentity? = null
        var leases = 0
        var detached = false
        /**
         * Started by [start] (the app, the background work): the registry itself holds one lease once it opened, for
         * the process. Otherwise, at 14, the sources' choices give the file back at once, the count reaches 0, the
         * file closes, and the next store runs the whole sequence again (the 14 -> 15 attempt and its failure count
         * twice, a second SavedThreadRepository deciding its place anew).
         */
        var held = false
    }

    internal data class FileIdentity(val exists: Boolean, val inode: Long?)

    /**
     * Guards [entries] and the entries' fields. Held only for those: never across a disk read (a file's identity) or
     * the closing of a connection, which run before or after it ([identity] and [close] fail when called holding it).
     * The screens' calls ([status], [migrationProgress]) take no lock at all: a background start holding it on slow
     * storage used to keep the main thread waiting (CompatDatabaseLockTest).
     */
    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    /** Per file, across its entries (a retry or a replaced file makes a new entry; the screens keep one flow). */
    private val statuses = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<Status>>()
    /** Per file: the move's progress while it runs (design 1-4, "準備中"), null otherwise. */
    private val progresses = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<CompatMigrationProgress?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Files [restore] is putting back: nothing opens them meanwhile (start does nothing, a store's first read stops). */
    private val restoring = HashSet<String>()

    /** Tests: replaces the opener (space, checkpoints). Called with the context, the file name and the forced-helper flag. */
    @Volatile internal var openerForTest: ((Context, String, Boolean, (File) -> Unit) -> CompatDatabaseOpener)? = null

    /**
     * Starts opening [databaseName] in the background unless it is open, opening or stopped already. Called from
     * Application.onCreate on the main thread: everything, the look at the file included (an entry made earlier by a
     * store is checked for a replaced file), runs on [scope]. A store does not wait for this: its first read starts
     * the opening itself ([acquire]).
     */
    fun start(context: Context, databaseName: String = DEFAULT_NAME) {
        val app = context.applicationContext
        scope.launch { startNow(app, databaseName) }
    }

    private fun startNow(context: Context, databaseName: String) {
        val app = context.applicationContext
        val now = identityOfRecorded(app, databaseName, forceHelper = false)
        val toClose = ArrayList<CompatOpenedDatabase>()
        synchronized(lock) {
            if (key(app, databaseName, forceHelper = false) in restoring) return
            val entry = entryLocked(app, databaseName, forceHelper = false, now, toClose)
            if (!entry.held) {
                entry.held = true
                if (entry.opened != null) entry.leases++
            }
            if (entry.attempt == null) startLocked(entry, app, databaseName, forceHelper = false)
        }
        toClose.forEach(::close)
    }

    /**
     * The file's status, for a screen or a check to follow. Only the flow is handed out: the file itself is not looked
     * at (whether it was replaced is checked by [start] and a store's open), so a screen asking for it does no disk work.
     */
    fun status(context: Context, databaseName: String = DEFAULT_NAME): StateFlow<Status> =
        statusLocked(key(context.applicationContext, databaseName, forceHelper = false)).asStateFlow()

    private fun statusLocked(key: String) = statuses.computeIfAbsent(key) { MutableStateFlow(Status.Opening) }

    /** The move to Room while it runs (design 1-4); null when no move runs. The screens show "準備中" after 1 s. */
    fun migrationProgress(context: Context, databaseName: String = DEFAULT_NAME): StateFlow<CompatMigrationProgress?> =
        progressLocked(key(context.applicationContext, databaseName, forceHelper = false)).asStateFlow()

    private fun progressLocked(key: String) = progresses.computeIfAbsent(key) { MutableStateFlow(null) }

    /** Opened when the database opened, failed with the reason when it stopped (StoreOpenGate of 12-S0). */
    fun gate(context: Context, databaseName: String = DEFAULT_NAME): StoreOpenGate {
        val app = context.applicationContext
        val now = identityOfRecorded(app, databaseName, forceHelper = false)
        val toClose = ArrayList<CompatOpenedDatabase>()
        val gate = synchronized(lock) { entryLocked(app, databaseName, forceHelper = false, now, toClose).gate }
        toClose.forEach(::close)
        return gate
    }

    /**
     * For background work (design 1-4): starts the database if needed and waits up to [timeoutMillis]. True once it
     * is open; false when it stopped, failed this time, or is still opening: the work then does nothing this run.
     */
    suspend fun awaitOpen(
        context: Context,
        databaseName: String = DEFAULT_NAME,
        timeoutMillis: Long = BACKGROUND_WAIT_MILLIS,
    ): Boolean {
        val app = context.applicationContext
        val flow = status(app, databaseName)
        // Open already: the start (it looks whether the file was replaced) goes on in the registry's scope, and a
        // store's first read looks again; the caller does not wait for the storage.
        if (flow.value is Status.Open) {
            scope.launch { startNow(app, databaseName) }
            return true
        }
        // One deadline from the call to its return: the start (a disk look, the lock) counts too; before, it ran
        // ahead of the deadline and a slow one kept the caller past it (CompatDatabaseLockTest). The start runs in the
        // registry's own scope, so a caller that gives up does not stop it; it is awaited, not only launched, so the
        // wait below sees this start's Opening, not a failure before it.
        val settled = withTimeoutOrNull(timeoutMillis) {
            scope.async { startNow(app, databaseName) }.await()
            flow.first { it !is Status.Opening }
        }
        return settled is Status.Open
    }

    /** "もう一度試す" after a stop: forgets the stop and opens the file again from the start. */
    suspend fun retry(context: Context, databaseName: String = DEFAULT_NAME) {
        val app = context.applicationContext
        // Off the caller's thread (dropping closes the old connection) and done before it returns, so a wait after it
        // sees the new attempt.
        withContext(Dispatchers.IO) {
            val toClose = ArrayList<CompatOpenedDatabase>()
            synchronized(lock) {
                val key = key(app, databaseName, forceHelper = false)
                val entry = entries[key]
                if (entry != null && entry.status.value is Status.Stopped) dropLocked(entry, toClose)
            }
            toClose.forEach(::close)
            startNow(app, databaseName)
        }
    }

    /** The user's database's files, for the stop screen. */
    fun asideDirectory(context: Context): File = File(context.applicationContext.noBackupFilesDir, ASIDE_DIRECTORY)

    /** The user's database's daily backups (design 1-5). */
    fun backupDirectory(context: Context): File = File(context.applicationContext.noBackupFilesDir, CompatUserDataBackup.DIRECTORY)

    private fun preRoomDirectory(context: Context) = File(context.applicationContext.noBackupFilesDir, PRE_ROOM_DIRECTORY)

    private fun numberFile(context: Context) = MigrationNumberFile(File(context.applicationContext.noBackupFilesDir, NUMBER_FILE_NAME))

    /**
     * "控えから戻す": what the user's database would be restored from; null when there is nothing (design 1-5). Once
     * `pre-room/` was deleted ([PreRoomCleanup]) only the daily backups are left, and a backup that would need a
     * deleted source back is not offered.
     */
    fun restoreCandidate(context: Context): CompatDatabaseRestore.Source? {
        if (newerFileStopped(context.applicationContext)) return null
        return CompatDatabaseRestore.candidate(backupDirectory(context), preRoomDirectory(context), numberFile(context), userDatabaseSources(context))
    }

    /** A newer app's file (version 18 and up) stopped the user's database: no restore is offered or done for it. */
    private fun newerFileStopped(app: Context): Boolean =
        (statuses[key(app, DEFAULT_NAME, forceHelper = false)]?.value as? Status.Stopped)?.newerFile == true

    /**
     * The user's database's sources (design 1-3), for [PreRoomCleanup] and "控えから戻す": futacha's history (12-S3; its
     * files are where [com.valoser.futacha.shared.state.room.compat.HistoryStoreChoice] reads them), the app's
     * auto-save index (12-S2, [SavedThreadIndexChoice]), futacha's own-post marks and the notified ledger (12-S4).
     */
    internal fun userDatabaseSources(context: Context): List<PreRoomCleanup.Source> {
        val files = com.valoser.futacha.shared.util.AndroidFileSystem(context.applicationContext)
        return listOf(
            PreRoomCleanup.Source(com.valoser.futacha.shared.state.room.history.HistoryTables.SOURCE) {
                com.valoser.futacha.shared.state.room.history.FileHistorySourceMover.RELATIVE_PATHS.any { File(files.resolveAbsolutePath(it)).exists() }
            },
            // 12-S2: the app's auto-save index (index.json, its backup, the delete operations' backups).
            PreRoomCleanup.Source(com.valoser.futacha.shared.state.room.savedthread.SavedThreadTables.SOURCE) {
                val directory = SavedThreadIndexChoice.autoSaveDirectory(context.applicationContext)
                SavedThreadIndexChoice.autoSaveIndexFiles(directory).any(File::exists) ||
                    SavedThreadIndexChoice.autoSaveOperationBackups(directory).isNotEmpty()
            },
            // 12-S4: futacha's own-post marks (the DataStore value, kept under pre-room/<number>/own_post/ once moved)
            // and the background work's notified ledger (its preference file). The patrol results are not a source
            // here: they move inside the database, and every copy and backup carries them, imported or not.
            PreRoomCleanup.Source(com.valoser.futacha.shared.state.room.rowset.RowSetTables.SOURCE_OWN_POST) {
                OwnPostChoice.inPlace(context.applicationContext)
            },
            PreRoomCleanup.Source(com.valoser.futacha.shared.state.room.rowset.RowSetTables.SOURCE_WATCH_ALERT_LEDGER) {
                WatchAlertLedgerChoice.inPlace(context.applicationContext)
            },
            // 12-S6 (design §5-6): the AppState board list (boards_json, kept under pre-room/<number>/app_boards/).
            PreRoomCleanup.Source(AppBoardsSource.SOURCE) { AppBoardsSource.inPlace(context.applicationContext) },
        )
    }

    private val preRoomCleanupRan = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Tests: [cleanUpPreRoomIfDue] runs once per process; this lets a test run it again. */
    internal fun allowPreRoomCleanupAgainForTest() = preRoomCleanupRan.set(false)

    /**
     * The copies of the user's data one at a time, without a lock (docs/work-queue-design-2026-12-14.md): the daily
     * backup, the moves aside (the board list, the own-post marks, the history, the auto-save index, the notified
     * ledger), [eraseCopiesHoldingHistory] and the pre-room clean-up. No copy made before a clear lands after it, and
     * no move is cut by it. Callers wait without holding a thread.
     */
    private val copiesQueue = com.valoser.futacha.shared.util.WorkQueue("copies", maxRequests = COPIES_QUEUE_MAX_REQUESTS)

    /**
     * Runs [block] after every copy queued before it, on an IO thread. Its commit point is its start: the file work in it
     * is blocking, so a cancel either comes before it (nothing runs) or lets it end (as the lock did). The order is the
     * database lease, then the compatibility store's Mutex, then the copies: [block] waits on neither of the first two.
     * A full queue (more than [COPIES_QUEUE_MAX_REQUESTS] waiting) or a failure of [block] is thrown, as before.
     */
    internal suspend fun <T> withCopies(block: () -> T): T =
        // A cancelled caller waits for [block]: callers hold the database lease or the store's Mutex around it and use the
        // connection inside, so letting them go on would close what [block] still uses.
        copiesQueue.run(com.valoser.futacha.shared.util.WorkQueue.CallerCancel.WaitsForItsWork) {
            commit { kotlinx.coroutines.withContext(Dispatchers.IO) { block() } }
        }.getOrThrow()

    /** Five moves aside at a start, the daily backup, the clear and the clean-up, with room for a second start's. */
    private const val COPIES_QUEUE_MAX_REQUESTS = 16

    /**
     * P12-15 / R-5 / S-3 (owner, 2026-12-06): after every mode's "clear all history", the copies of the user's data
     * that still hold the history go too - the daily backups (`db-backup/`), the files set aside after a corruption
     * (`db-aside/`) and the copies and sources from before the move to Room (`pre-room/` and the `*_skipped` tables).
     * "控えから戻す" then has nothing older to offer until the next daily backup. A failure is logged; the clear itself
     * already happened.
     */
    suspend fun eraseCopiesHoldingHistory(context: Context) {
        val app = context.applicationContext
        kotlinx.coroutines.withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            withCopies {
                listOf(backupDirectory(app), asideDirectory(app)).forEach { directory ->
                    if (!directory.deleteRecursively() && directory.exists()) Logger.w(TAG, "Could not delete ${directory.name}/")
                }
            }
            val lease = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { acquire(app, DEFAULT_NAME, forceHelper = false) }.getOrElse {
                Logger.w(TAG, "pre-room erase skipped: ${it::class.simpleName}")
                return@withContext
            }
            try {
                val opened = lease.database as? CompatOpenedDatabase.OnRoom
                runSuspendCatchingPreservingCancellation {
                    withCopies {
                        val cleanup = PreRoomCleanup(preRoomDirectory(app), userDatabaseSources(app))
                        if (opened != null) {
                            cleanup.eraseNow(opened.database.openHelper.writableDatabase)
                        } else if (!preRoomDirectory(app).deleteRecursively() && preRoomDirectory(app).exists()) {
                            error("could not delete $PRE_ROOM_DIRECTORY")
                        }
                    }
                }.onFailure { Logger.w(TAG, "pre-room erase failed: ${it::class.simpleName}") }
            } finally {
                lease.release()
            }
        }
    }

    /**
     * 12-S3 (design part 2, 1-3): once per process, after the gate opened and after the start's daily backup, counts
     * the start and deletes `pre-room/` and empties the `*_skipped` tables once every source has been done for 30
     * days and 10 starts ([PreRoomCleanup]). Nothing at 14 (no source is done there).
     *
     * 12-S4: first the own-post marks and the notified ledger are imported if they were not - they are otherwise
     * imported on their first use (a thread's own posts in futacha, the background work), and a source nobody uses
     * would keep `pre-room/` for ever. A failure there is counted by the import and told by the settings. 12-S5: the
     * app's auto-save index likewise (first use: an auto-save repository's first index operation).
     */
    suspend fun cleanUpPreRoomIfDue(context: Context) {
        if (!preRoomCleanupRan.compareAndSet(false, true)) return
        val app = context.applicationContext
        val lease = acquire(app, DEFAULT_NAME, forceHelper = false)
        try {
            val opened = lease.database as? CompatOpenedDatabase.OnRoom ?: return
            importRowSetsIfDue(app)
            val outcome = kotlinx.coroutines.withContext(Dispatchers.IO) {
                // Gemini 12-07 r2 R2-H6: on the copies' queue, as the erase (same order: lease, copies, connection).
                withCopies {
                    PreRoomCleanup(preRoomDirectory(app), userDatabaseSources(app), checkpoint = { preRoomCleanupCheckpointForTest(it) }).runAtStart(opened.database.openHelper.writableDatabase)
                }
            }
            Logger.i(TAG, "pre-room: $outcome")
        } finally {
            lease.release()
        }
    }

    private suspend fun importRowSetsIfDue(app: Context) {
        try {
            OwnPostChoice.choose(app, OwnPostChoice.source(app, com.valoser.futacha.shared.state.createPlatformStateStorage(app)), DEFAULT_NAME)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "The own-post marks were not decided at the start: ${failure.message}")
        }
        try {
            WatchAlertLedgerChoice.choose(app, DEFAULT_NAME)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "The notified ledger was not decided at the start: ${failure.message}")
        }
        // 12-S5: the app's auto-save index too - it is otherwise imported on the first use of an auto-save repository,
        // and a person who never opens anything that auto-saves would keep pre-room/ (and index.json) for ever.
        try {
            val files = com.valoser.futacha.shared.util.AndroidFileSystem(app)
            SavedThreadIndexChoice.choose(
                app,
                com.valoser.futacha.shared.state.room.StoreFactory.savedThreadRepository(files, com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY),
                DEFAULT_NAME,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "The auto-save index was not decided at the start: ${failure.message}")
        }
    }

    /**
     * "控えから戻す" after the person confirmed: only while the user's database is stopped (nothing has it open). The
     * caller then calls [retry]. The current file is set aside, never deleted.
     */
    fun restore(context: Context, source: CompatDatabaseRestore.Source, nowMillis: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val key = key(app, DEFAULT_NAME, forceHelper = false)
        synchronized(lock) {
            val entry = entries[key]
            check(entry == null || entry.status.value is Status.Stopped || entry.opened == null) {
                "the database is open; restoring is only offered on the stop screen"
            }
            check(entry?.attempt?.isActive != true) { "the database is being opened" }
            check((entry?.status?.value as? Status.Stopped)?.newerFile != true) { "a newer app's file is not restored over" }
            check(restoring.add(key)) { "a restore is running" }
        }
        try {
            restoreFiles(app, source, nowMillis)
        } finally {
            synchronized(lock) { restoring.remove(key) }
        }
    }

    private fun restoreFiles(app: Context, source: CompatDatabaseRestore.Source, nowMillis: Long) {
        CompatDatabaseRestore.restore(
            source = source,
            database = app.getDatabasePath(DEFAULT_NAME),
            asideDirectory = asideDirectory(app),
            preRoomDirectory = preRoomDirectory(app),
            dataDirectory = checkNotNull(app.filesDir.parentFile),
            numberFile = numberFile(app),
            nowMillis = nowMillis,
            checkpoint = { restoreCheckpointForTest(it) },
        )
    }

    /** Tests: called at each point of [restore]. */
    @Volatile internal var restoreCheckpointForTest: (CompatDatabaseRestore.Point) -> Unit = {}

    /** Tests (Phase 14 3-4, the debug kill switch): called at each point of the start-up backup ([CompatUserDataBackup.copy]). */
    @Volatile internal var backupCheckpointForTest: (CompatUserDataBackup.Point) -> Unit = {}

    /** Tests (Phase 14 3-4): called at each point of the cleanup of the copies before Room ([PreRoomCleanup]). */
    @Volatile internal var preRoomCleanupCheckpointForTest: (PreRoomCleanup.Point) -> Unit = {}

    /**
     * Tests (Phase 14 3-4): called at each point of the watch results' import, for every store. The store's own hook
     * is per instance, and stores are made after the debug kill switch's provider has run.
     */
    @Volatile internal var watchResultImportCheckpointForTest: (com.valoser.futacha.shared.state.classicstore.ClassicWatchResultRows.Point) -> Unit = {}

    /** Tests: called on the thread that writes the reset, right before it. */
    @Volatile internal var resetSchemaFailuresCheckpointForTest: () -> Unit = {}

    /**
     * The settings' "もう一度試す" after 10 failed changes to 15 (design 1-3's table): the count goes back to 0, so the
     * next start tries again. Written on the file's open connection (today's helper at 14). False when it is not
     * open at 14.
     */
    suspend fun resetSchemaFailures(context: Context, databaseName: String = DEFAULT_NAME): Boolean {
        val app = context.applicationContext
        val status = status(app, databaseName)
        val open = status.value as? Status.Open ?: return false
        if (open.legacyReason !is CompatLegacyReason.SchemaChangeFailed) return false
        // R-2: the settings call this from the main thread; the one connection can be held for seconds by another
        // writer (the daily backup copies every user table in one transaction), so the write runs off the main thread.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val lease = acquire(app, databaseName, forceHelper = false)
            try {
                resetSchemaFailuresCheckpointForTest()
                lease.database.writeSql().execSQL("UPDATE ${com.valoser.futacha.shared.state.room.MigrationStamp.TABLE} SET schema_failures=0 WHERE id=1")
            } finally {
                lease.release()
            }
        }
        val flow = statuses[key(app, databaseName, forceHelper = false)]
        flow?.compareAndSet(open, Status.Open(false, CompatLegacyReason.SchemaChangeFailed(0, tried = false)))
        return true
    }

    internal class Lease(private val entry: Entry, val database: CompatOpenedDatabase) {
        private var released = false

        fun release() {
            val toClose = synchronized(lock) {
                if (released) return
                released = true
                entry.leases--
                if (entry.leases > 0) return
                if (entries[entry.key] === entry) entries.remove(entry.key)
                entry.opened.also { entry.opened = null; entry.attempt = null; entry.detached = true }
            }
            toClose?.let(::close)
        }
    }

    /** A store's first read or write: waits for the file to open. Throws CompatDatabaseStoppedException on a stop. */
    internal suspend fun acquire(context: Context, databaseName: String, forceHelper: Boolean): Lease {
        while (true) {
            val now = identityOfRecorded(context.applicationContext, databaseName, forceHelper)
            val toClose = ArrayList<CompatOpenedDatabase>()
            val (entry, attempt) = synchronized(lock) {
                if (key(context.applicationContext, databaseName, forceHelper) in restoring) {
                    throw CompatDatabaseStoppedException("the database is being restored", null)
                }
                val entry = entryLocked(context.applicationContext, databaseName, forceHelper, now, toClose)
                // Stopped after it opened (set aside mid-session): the finished attempt only holds the old connection.
                val stop = entry.status.value as? Status.Stopped
                if (stop != null && entry.attempt != null) {
                    throw CompatDatabaseStoppedException(stop.reason, stop.setAsidePath?.let(::File), newerFile = stop.newerFile)
                }
                entry to (entry.attempt ?: startLocked(entry, context.applicationContext, databaseName, forceHelper))
            }
            toClose.forEach(::close)
            val database = try {
                attempt.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
            synchronized(lock) {
                // Released by its last store between the open and this caller, or an attempt left behind (its connection
                // was closed, not kept): open it again.
                if (entry.detached || entries[entry.key] !== entry || entry.opened !== database) return@synchronized null
                entry.leases++
                Lease(entry, database)
            }?.let { return it }
        }
    }

    /**
     * Device tests only (RoomPragmaInstrumentedTest): the values of [pragmas] on the connection a store of
     * [databaseName] writes through - FutachaDatabase's, or today's helper's with [forceHelper].
     */
    suspend fun connectionPragmasForTest(
        context: Context,
        databaseName: String,
        pragmas: List<String>,
        forceHelper: Boolean = false,
    ): Map<String, String> {
        val lease = acquire(context.applicationContext, databaseName, forceHelper)
        try {
            val sql = lease.database.writeSql()
            return pragmas.associateWith { pragma ->
                sql.rawQuery("PRAGMA $pragma", null).use { it.moveToFirst(); it.getString(0) }
            }
        } finally {
            lease.release()
        }
    }

    /** No lock: the path is worked out without the disk, and the map is a concurrent one. */
    private fun key(context: Context, databaseName: String, forceHelper: Boolean): String =
        databasePaths.computeIfAbsent(context to databaseName) { databaseFile(context, databaseName).absolutePath } +
            if (forceHelper) "#helper" else ""

    /**
     * The file getDatabasePath gives, found without the disk: getDatabasePath also makes the databases folder (a disk
     * read and write), and screens ask for a file's status on the main thread. CompatDatabasePathKeyTest checks the two
     * agree. The opener still calls getDatabasePath, off the main thread, and so makes the folder.
     */
    internal fun databaseFile(context: Context, databaseName: String): File =
        if (databaseName.startsWith(File.separatorChar)) File(databaseName)
        else File(File(context.applicationInfo.dataDir, "databases"), databaseName)

    /** The path of each file once found. */
    private val databasePaths = java.util.concurrent.ConcurrentHashMap<Pair<Context, String>, String>()

    /** Tests: the key of [databaseName], found the way every call finds it. */
    internal fun databaseKeyForTest(context: Context, databaseName: String): String = key(context, databaseName, forceHelper = false)

    /** Tests: how many paths are remembered. */
    internal fun databasePathCountForTest(): Int = databasePaths.size

    /** Tests: how many times a file's identity was read (each is a disk check). */
    @Volatile internal var identityReadsForTest = 0

    /** Tests: how long each identity read takes (slow storage). */
    @Volatile internal var identityDelayMillisForTest = 0L

    /** A disk read: never while holding [lock] (see there). */
    private fun identity(file: File): FileIdentity {
        check(!Thread.holdsLock(lock)) { "a file's identity is read outside the registry's lock" }
        identityReadsForTest++
        if (identityDelayMillisForTest > 0) Thread.sleep(identityDelayMillisForTest)
        return readIdentity(file)
    }

    /** Closes a connection: never while holding [lock] (see there). */
    private fun close(database: CompatOpenedDatabase) {
        check(!Thread.holdsLock(lock)) { "a connection is closed outside the registry's lock" }
        runCatching { database.close() }.onFailure { Logger.w(TAG, "Closing the database failed") }
    }

    /**
     * The identity of the file of an entry that recorded one, read now and before [lock] is taken (null when there is
     * no such entry): [entryLocked] compares it with the recorded one to tell a replaced file.
     */
    private fun identityOfRecorded(context: Context, databaseName: String, forceHelper: Boolean): FileIdentity? {
        val key = key(context, databaseName, forceHelper)
        val file = synchronized(lock) { entries[key]?.takeIf { it.identity != null }?.file } ?: return null
        return identity(file)
    }

    private fun readIdentity(file: File): FileIdentity = FileIdentity(
        exists = file.exists(),
        inode = if (!file.exists()) null else runCatching { android.system.Os.stat(file.path).st_ino }.getOrNull()?.takeIf { it != 0L },
    )

    /**
     * The entry of the file, made if needed. [now] is the file's identity read before the lock ([identityOfRecorded]);
     * an entry that recorded one meanwhile is kept as it is (the next call looks again). Connections to close are put
     * in [toClose], closed by the caller once the lock is let go.
     */
    private fun entryLocked(
        context: Context,
        databaseName: String,
        forceHelper: Boolean,
        now: FileIdentity?,
        toClose: MutableList<CompatOpenedDatabase>,
    ): Entry {
        val key = key(context, databaseName, forceHelper)
        entries[key]?.let { entry ->
            val recorded = entry.identity ?: return entry
            if (now == null) return entry
            val replaced = !now.exists || (recorded.inode != null && now.inode != null && recorded.inode != now.inode)
            val stillStopped = entry.status.value is Status.Stopped && now == recorded
            // R-3: moved aside right now (renamed, the stop not recorded yet): the same entry, which stops in a moment.
            if (!replaced || stillStopped || com.valoser.futacha.shared.state.room.SetAsideInProgress.contains(entry.file)) return entry
            // Deleted or replaced under this entry: the next store opens the new file. Holders keep the old one.
            val held = entry.held
            dropLocked(entry, toClose)
            // Held for the process by start(): the new file's entry is held too, without waiting for another start().
            return newEntryLocked(context, databaseName, key).also { it.held = held }
        }
        return newEntryLocked(context, databaseName, key)
    }

    private fun newEntryLocked(context: Context, databaseName: String, key: String): Entry {
        val status = statusLocked(key)
        return Entry(key, databaseFile(context, databaseName), status).also { entries[key] = it }
    }

    /**
     * Forgets [entry] (its file was replaced, or "もう一度試す" after a stop). The registry's own held lease goes with it:
     * kept, the count never reached 0 and the old connection stayed open for the process. Stores still holding it keep
     * it; the last one's release closes it.
     */
    private fun dropLocked(entry: Entry, toClose: MutableList<CompatOpenedDatabase>) {
        if (entries[entry.key] === entry) entries.remove(entry.key)
        entry.detached = true
        if (entry.held && entry.opened != null) entry.leases--
        entry.held = false
        if (entry.leases == 0) {
            entry.opened?.let(toClose::add)
            entry.opened = null
        }
    }

    private fun startLocked(entry: Entry, context: Context, databaseName: String, forceHelper: Boolean): Deferred<CompatOpenedDatabase> {
        entry.status.value = Status.Opening
        lateinit var self: Deferred<CompatOpenedDatabase>
        // Every write an attempt makes about the file (its status, its identity, the connection) is made only while it is
        // still the entry's attempt and the entry still the key's. The status flow is the key's, shared by every entry of
        // it: an attempt left behind ("もう一度試す" dropped its stopped entry, a restore) told its late stop over the
        // newer attempt's Opening or Open, and its late connection was kept by no one.
        fun isCurrentLocked() = entry.attempt === self && !entry.detached && entries[entry.key] === entry
        val onSetAside: (File) -> Unit = { aside ->
            // The file's identity now (gone): kept, entryLocked took the vanished file for a replaced one, dropped this
            // stop, and the next status()/start()/acquire() opened the path again and lost setAsidePath.
            val gone = identity(entry.file)
            synchronized(lock) {
                if (isCurrentLocked()) {
                    entry.identity = gone
                    entry.status.value = Status.Stopped("the database was corrupt and was set aside as ${aside.name}", aside.path)
                }
            }
            entry.gate.fail("corrupt: set aside as ${aside.path}")
        }
        val progress = progressLocked(entry.key)
        // Lazy, so the attempt is recorded before it can finish (a quick failure clears it again).
        self = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // Made inside the try: a failure here is a failed attempt like any other, which the next start retries
                // (outside, it left the status at Opening and the attempt in place, so nothing tried again).
                val opener = openerForTest?.invoke(context, databaseName, forceHelper, onSetAside)
                    ?: defaultOpener(context, databaseName, forceHelper, onSetAside)
                opener.onProgress = { progress.value = it }
                val opened = opener.open()
                val openedIdentity = identity(entry.file)
                val kept = synchronized(lock) {
                    isCurrentLocked().also { current ->
                        if (current) {
                            entry.opened = opened
                            entry.identity = openedIdentity
                            if (entry.held) entry.leases++
                            entry.status.value = Status.Open(opened is CompatOpenedDatabase.OnRoom, (opened as? CompatOpenedDatabase.OnHelper)?.reason)
                        }
                    }
                }
                // Left behind: no entry keeps this connection, so it is closed here (outside the lock), and a store that
                // waited for this attempt opens again (acquire looks whether its entry kept what it got).
                if (!kept) close(opened) else entry.gate.open()
                opened
            } catch (stopped: CompatDatabaseStoppedException) {
                Logger.e(TAG, "The compatibility database stopped: ${stopped.reason}", stopped)
                val stoppedIdentity = identity(entry.file)
                synchronized(lock) {
                    if (isCurrentLocked()) {
                        entry.identity = stoppedIdentity
                        entry.status.value = Status.Stopped(stopped.reason, stopped.setAside?.path, stopped.newerFile)
                    }
                }
                entry.gate.fail(stopped.reason, stopped)
                throw stopped
            } catch (failure: Throwable) {
                Logger.e(TAG, "Opening the compatibility database failed; the next read tries again", failure)
                synchronized(lock) {
                    // Cleared and told together, and only for the attempt still current: a newer attempt's status is
                    // never overwritten by this older failure.
                    if (isCurrentLocked()) {
                        entry.attempt = null
                        entry.status.value = Status.Failed(failure.message ?: failure.javaClass.simpleName)
                    }
                }
                throw failure
            } finally {
                progress.value = null
            }
        }
        entry.attempt = self
        self.start()
        return self
    }

    private fun defaultOpener(context: Context, databaseName: String, forceHelper: Boolean, onSetAside: (File) -> Unit) =
        CompatDatabaseOpener(
            context = context,
            databaseName = databaseName,
            numberFile = if (databaseName == DEFAULT_NAME) MigrationNumberFile(File(context.noBackupFilesDir, NUMBER_FILE_NAME)) else null,
            preRoomDirectory = File(context.noBackupFilesDir, PRE_ROOM_DIRECTORY),
            asideDirectory = File(context.noBackupFilesDir, ASIDE_DIRECTORY),
            forceHelperForTest = forceHelper,
            onSetAside = onSetAside,
            backupDirectory = if (databaseName == DEFAULT_NAME) backupDirectory(context) else null,
        )

    private const val TAG = "CompatDatabases"
}
