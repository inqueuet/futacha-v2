package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.classic.closedAtEpochMillis
import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.CatalogDroppedTracking
import com.valoser.futacha.shared.classic.CatalogSaveAfterRead
import com.valoser.futacha.shared.classic.CatalogSnapshotSave
import com.valoser.futacha.shared.classic.SharedThreadSnapshotSave
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.classic.ThreadSnapshotSave
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.CLASSIC_CLOSED_BATCH_MAX
import com.valoser.futacha.shared.classic.ClassicTabPlacement
import com.valoser.futacha.shared.classic.classicClosedBatchFor
import com.valoser.futacha.shared.classic.classicKeptClosedBatches
import com.valoser.futacha.shared.classic.classicPendingClosedBatch
import com.valoser.futacha.shared.classic.classicRestoredTab
import com.valoser.futacha.shared.classic.classicRestoredViews
import com.valoser.futacha.shared.classic.classicViewsWith
import com.valoser.futacha.shared.classic.mergeCompatReopenedTab
import com.valoser.futacha.shared.classic.newCompatClosedTabBatch
import com.valoser.futacha.shared.classic.noticeDeadlineEpochMillis
import com.valoser.futacha.shared.classic.isValidCompatImagePhash
import com.valoser.futacha.shared.classic.isCompatImagePhashCacheKey
import com.valoser.futacha.shared.classic.pinnedTo
import com.valoser.futacha.shared.classic.ClassicCatalogReplyCountUpdate
import com.valoser.futacha.shared.classic.ClosedCompatTab
import com.valoser.futacha.shared.classic.mirrorFingerprint
import com.valoser.futacha.shared.classic.CLASSIC_CATALOG_LAST_FETCH_COUNT_PREFERENCE_PREFIX
import com.valoser.futacha.shared.classic.CLASSIC_OWN_POST_PREFERENCE_PREFIX
import com.valoser.futacha.shared.classic.classicDroppedReferencePreferenceDeletions
import com.valoser.futacha.shared.classic.classicReferencedOwnPostTabKeys
import com.valoser.futacha.shared.classic.ClosedTabBatch
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAX_ROWS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAINTENANCE_BATCH_ROWS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAINTENANCE_START_ROWS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAINTENANCE_TARGET_ROWS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_RETENTION_MILLIS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_SENDING_STALE_MILLIS
import com.valoser.futacha.shared.classic.archiveReportStaleCutoffEpochMillis
import com.valoser.futacha.shared.util.saturatingEpochAdd
import com.valoser.futacha.shared.classic.ArchiveReportEnqueueResult
import com.valoser.futacha.shared.classic.ArchiveReportOutboxBatch
import com.valoser.futacha.shared.classic.ArchiveReportOutboxStats
import com.valoser.futacha.shared.classic.ArchiveReportPayload
import com.valoser.futacha.shared.classic.ArchiveReportTicket
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshotItem
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import com.valoser.futacha.shared.classic.buildCompatCatalogItemStates
import com.valoser.futacha.shared.classic.diffCompatCatalogGenerations
import com.valoser.futacha.shared.classic.mergeCompatHistoryEntry
import com.valoser.futacha.shared.classic.planModernHistoryImport
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.isCompatNgScopeValid
import com.valoser.futacha.shared.classic.classicBoardThreadScopeKeys
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicWorkspaceRecord
import com.valoser.futacha.shared.classic.ClassicSettingsBackup
import com.valoser.futacha.shared.classic.ClassicRestoreLeftOut
import com.valoser.futacha.shared.classic.ClassicRestoreRefusedException
import com.valoser.futacha.shared.classic.ClassicSettingsBackupImportReport
import com.valoser.futacha.shared.classic.withoutUnrestorableRows
import com.valoser.futacha.shared.classic.ClassicToolbarBackup
import com.valoser.futacha.shared.classic.ClassicToolbarBackupItem
import com.valoser.futacha.shared.classic.THREAD_CACHE_LIMIT_KEYS
import com.valoser.futacha.shared.classic.threadCacheLimitBytes
import com.valoser.futacha.shared.classic.MAX_COMPAT_THREAD_SNAPSHOT_POSTS
import com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_KEY_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_VALUE_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_IMAGE_URL_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_RULE_ID_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_RULES
import com.valoser.futacha.shared.classic.withOfficialHttps
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_SCOPE_KEY_CHARS
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_VALUE_CHARS
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.parseCompatThreadCacheQuotaBytes
import com.valoser.futacha.shared.classic.buildArchiveReportPayload
import com.valoser.futacha.shared.classic.normalizeArchiveReportThreadUrl
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.classic.validateCompatToolbar
import com.valoser.futacha.shared.classic.decodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.validateCompatSettingsBackup
import com.valoser.futacha.shared.classic.requireValidCompatPreference
import com.valoser.futacha.shared.classic.requireValidCompatSharedDataKey
import com.valoser.futacha.shared.classic.CLASSIC_SHARED_DATA_KEY_PREFIX
import com.valoser.futacha.shared.classic.isValidCompatNgRule
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase
import com.valoser.futacha.shared.state.shareddata.SHARED_BOARDS_RECORD_KEY
import com.valoser.futacha.shared.classic.shared.SharedBoardSide
import com.valoser.futacha.shared.state.shareddata.decodeSharedBoardsRecord
import com.valoser.futacha.shared.state.shareddata.encodeSharedBoardsRecord
import com.valoser.futacha.shared.state.shareddata.planSharedBoards
import com.valoser.futacha.shared.state.shareddata.sharedBoardKey
import com.valoser.futacha.shared.state.shareddata.sharedBoardsUpsertsNeeded
import com.valoser.futacha.shared.classic.removeDuplicateBoardSummaries
import com.valoser.futacha.shared.classic.synchronizeModernBoardsFromCompatibility
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 12-S6 (design §5): what the board import did. [onTable]: the boards are in compat_board's rows now. */
internal sealed interface AppBoardsImportOutcome {
    val onTable: Boolean
    data class Imported(val boards: Int) : AppBoardsImportOutcome { override val onTable = true }
    data object AlreadyImported : AppBoardsImportOutcome { override val onTable = true }
    data class Failed(val failures: Int, val reason: String) : AppBoardsImportOutcome { override val onTable = false }
    data class GaveUp(val failures: Int) : AppBoardsImportOutcome { override val onTable = false }
    /** The file is at 14 for this start (today's helper): the boards stay as today. */
    data object OnHelper : AppBoardsImportOutcome { override val onTable = false }
}

internal const val APP_BOARDS_IMPORT_MAX_FAILURES = 10

/** 12-S7 (docs/archive/v2-phase13-design-12-S7.md 5): the outcome of としあき(仮)'s history import. */
internal sealed interface ClassicHistoryImportOutcome {
    val onTable: Boolean
    data class Imported(val rows: Int, val orphans: Int) : ClassicHistoryImportOutcome { override val onTable = true }
    data object AlreadyImported : ClassicHistoryImportOutcome { override val onTable = true }
    data class Failed(val failures: Int, val reason: String) : ClassicHistoryImportOutcome { override val onTable = false }
    data class GaveUp(val failures: Int) : ClassicHistoryImportOutcome { override val onTable = false }
    /** The file is at 14 for this start (today's helper): the history stays on compat_history. */
    data object OnHelper : ClassicHistoryImportOutcome { override val onTable = false }
    /** futacha's history is not on the table yet (no room_import 'history'): nothing is imported this start. */
    data object NotReady : ClassicHistoryImportOutcome { override val onTable = false }
}

internal const val CLASSIC_HISTORY_IMPORT_MAX_FAILURES = 10

private enum class ClassicObservableState { BOARDS, TABS, HISTORY, WORKSPACE, PREFERENCES, NG_RULES, TAB_VIEWS }
private val ALL_COMPAT_OBSERVABLE_STATES = ClassicObservableState.entries.toSet()
// "Everything" as before plan B6: TAB_VIEWS follows TABS (a view goes with its tab), so a write naming the six
// states still counts as a whole-store write (the reconciliation and the first load).
private val CORE_COMPAT_OBSERVABLE_STATES = ALL_COMPAT_OBSERVABLE_STATES - ClassicObservableState.TAB_VIEWS
// 12-S6: what a board pass may change (deleteBoard's states).
private val BOARD_PASS_REFRESH = setOf(
    ClassicObservableState.BOARDS, ClassicObservableState.TABS, ClassicObservableState.HISTORY,
    ClassicObservableState.WORKSPACE, ClassicObservableState.NG_RULES, ClassicObservableState.PREFERENCES,
)
private val NO_COMPAT_OBSERVABLE_STATES = emptySet<ClassicObservableState>()

// The NG rules read and applied: the newest valid rows, up to MAX_COMPAT_NG_RULES (rowid decides a tie) (L91).
internal const val NG_RULE_READ_SELECTION = "length(rule_id) BETWEEN 1 AND ? AND length(scope_key) BETWEEN 1 AND ? AND " +
    "length(normalized_value) BETWEEN 1 AND ? AND length(payload_json) <= ?"
internal val NG_RULE_READ_ARGS = arrayOf(
    MAX_COMPAT_NG_RULE_ID_CHARS.toString(),
    MAX_COMPAT_NG_SCOPE_KEY_CHARS.toString(),
    MAX_COMPAT_NG_VALUE_CHARS.toString(),
    (MAX_COMPAT_NG_IMAGE_URL_CHARS + MAX_COMPAT_NG_MEMO_CHARS + 512).toString()
)
internal const val NG_RULE_READ_ORDER = "created_at DESC, rowid DESC"

@MustUseReturnValues
class AndroidCompatibilityStore(
    context: Context,
    private val attachmentFileSystem: FileSystem? = null,
    databaseName: String = "classic_tabs_compat.db",
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val threadSnapshotQuotaOverrideBytes: (() -> Long?)? = null
) : ClassicStore, com.valoser.futacha.shared.classic.ClassicBoardPassHost {
    private val appContext: Context = context.applicationContext
    private val databaseName: String = databaseName
    /**
     * This store's share of the file's opened database (design part 2, 1-2 and 1-7: one per file, opened once by the
     * opening sequence; Room at 15, today's helper at 14 for a start that could not migrate). Taken on the first read
     * or write, which waits for the opening; given back by [closeForTest].
     */
    @Volatile
    private var lease: CompatDatabases.Lease? = null
    private val leaseMutex = Mutex()
    private val mutex = Mutex()

    /**
     * Where the writes run, one at a time and in the order they were asked for. On [Dispatchers.IO] two writes asked for
     * one after the other (two quick taps of a setting) could reach [mutex] in either order, and the older value could
     * be the one stored. Not a lock: a write that asks for another from inside runs it at once.
     */
    private val writes = Dispatchers.IO.limitedParallelism(1, "compat-store-writes")

    /**
     * Every write of this store runs here: on [writes], and to its end once asked for, even when the caller is cancelled
     * meanwhile (a screen or a dialog that leaves). A write waiting its turn behind others is not dropped, and one under
     * way is not cut; a closed store still refuses it. A cancelled caller's coroutine ends once the write did, with no
     * thread held while it waits. `OwnerWritesFinishArchitectureTest` keeps every write on it.
     */
    private suspend fun <T> onTheWriter(block: suspend kotlinx.coroutines.CoroutineScope.() -> T): T =
        withContext(NonCancellable + writes, block)
    private val lifecycleJob = SupervisorJob()
    private val lifecycleScope = CoroutineScope(lifecycleJob + Dispatchers.IO)
    // The expiry job is scheduled from IO callers and UI callers alike. Each
    // schedule carries the sequence number of the DB observation it is based
    // on (taken under [mutex]); a stale observation that finishes later must
    // not cancel the job scheduled for a newer closed batch.
    private val closedBatchExpiryLock = Any()
    private var closedBatchExpiryJob: Job? = null
    private var appliedClosedBatchObservation = 0L
    /** Written only while holding [mutex]. */
    private var closedBatchObservationSequence = 0L
    @Volatile
    private var closed = false
    private val initializationMutex = Mutex()
    @Volatile
    private var initialized = false
    private val json = Json { ignoreUnknownKeys = true }
    private val anchorSerializer = ScrollAnchor.serializer()
    private val closedBatchSerializer = ClosedTabBatch.serializer()
    private val postsSerializer = ListSerializer(ClassicPostSnapshot.serializer())
    private val catalogItemSerializer = ClassicCatalogSnapshotItem.serializer()

    private val boardsState = MutableStateFlow<List<ClassicBoard>>(emptyList())
    private val tabsState = MutableStateFlow<List<ClassicTab>>(emptyList())
    private val historyState = MutableStateFlow<List<ClassicHistoryEntry>>(emptyList())
    private val workspaceState = MutableStateFlow(ClassicWorkspaceRecord())
    private val preferencesState = MutableStateFlow<Map<String, String>>(emptyMap())
    private val ngRulesState = MutableStateFlow<List<ClassicNgRule>>(emptyList())
    private val tabViewsState = MutableStateFlow<List<ClassicSharedTabView>>(emptyList())

    private val loadedState = MutableStateFlow(false)

    /**
     * The states above start as empty placeholders and receive the stored
     * data from [initialize]'s full refresh. Until then the public flows
     * emit nothing: an empty list or map read too early was taken as the
     * user's data (theme flicker, shared NG rules missing for a frame, a
     * default save location written over the stored one, the background
     * scheduler cancelling its work).
     */
    override val isLoaded: StateFlow<Boolean> = loadedState.asStateFlow()
    private val loadFailedState = MutableStateFlow(false)
    override val loadFailed: StateFlow<Boolean> = loadFailedState.asStateFlow()
    override val boards: Flow<List<ClassicBoard>> = boardsState.afterLoaded()
    override val tabs: Flow<List<ClassicTab>> = tabsState.afterLoaded()
    override val history: Flow<List<ClassicHistoryEntry>> = historyState.afterLoaded()
    override val workspace: Flow<ClassicWorkspaceRecord> = workspaceState.afterLoaded()
    override val preferences: Flow<Map<String, String>> = preferencesState.afterLoaded()
    override val ngRules: Flow<List<ClassicNgRule>> = ngRulesState.afterLoaded()
    private val migrationsSettledFlow = kotlinx.coroutines.flow.MutableStateFlow(true)
    override val sharedMigrationsSettled: kotlinx.coroutines.flow.StateFlow<Boolean> get() = migrationsSettledFlow
    override fun setSharedMigrationsSettled(settled: Boolean) { migrationsSettledFlow.value = settled }

    override val tabViews: Flow<List<ClassicSharedTabView>> = tabViewsState.afterLoaded()

    private fun <T> StateFlow<T>.afterLoaded(): Flow<T> {
        val source = this
        return flow {
            loadedState.first { it }
            emitAll(source)
        }
    }

    /** Tests: how many times [initialize] ran its whole start-up. */
    @Volatile internal var initializeRunsForTest = 0

    suspend fun initialize() {
        initializeRunsForTest++
        try {
            initializeOnce()
        } catch (error: Throwable) {
            if (error !is CancellationException) {
                cleanUpAfter(error) { publishStatesAfterFailedInitialization() }
                // Placeholders stay private (M7); report the failure so the app can offer a retry (M74).
                if (!loadedState.value) loadFailedState.value = true
            }
            throw error
        }
    }

    override suspend fun retryLoading() {
        try {
            ensureInitialized()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.e("AndroidCompatibilityStore", "Retrying the compatibility load failed", failure)
        }
    }

    /**
     * A failed repair/migration may still leave readable persisted state.
     * Publish it only after every observable was read successfully. If reads
     * fail too, keep placeholders private until a later initialization succeeds.
     */
    private suspend fun publishStatesAfterFailedInitialization() {
        if (loadedState.value) return
        try {
            read { db -> refreshStates(db, ALL_COMPAT_OBSERVABLE_STATES) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.e("AndroidCompatibilityStore", "Compatibility state could not be read after a failed initialization", failure)
        }
    }

    private suspend fun initializeOnce() {
        var observation = 0L
        mutateThenCleanup(afterCommit = { cleanup -> scheduleClosedBatchExpiry(cleanup.value, observation) }) { db ->
            // Before anything reads preferences: the old per-image rows could
            // push real settings past the 4096-row read limit.
            db.migrateImagePhashPreferences()
            db.trimTransientPreferences()
            db.trimHistoryTombstones()
            db.trimNgRules()
            db.upgradeOfficialHttpBoards()
            val repairDiscardedAttachments = db.repairCanonicalBoards()
            db.repairThreadSnapshotCache()
            db.enforceThreadSnapshotQuota()
            val expired = db.readClosedBatches { it.expiresAtEpochMillis <= currentTimeMillis() }
            expired.forEach { batch ->
                db.delete("compat_closed_batch", "batch_id=?", arrayOf(batch.id))
            }
            // Plan B6: records live 24 hours; only the newest one still within its 7-second notice is offered again.
            val pending = classicPendingClosedBatch(db.readClosedBatches(), currentTimeMillis())
            observation = nextClosedBatchObservation()
            // As on iOS and desktop: a limit lowered earlier closes the extra tabs at the next start (audit L3).
            val trimmedAttachments = db.trimTabs()
            AttachmentCleanupMutation(
                value = pending,
                candidates = expired.attachmentLocators() + repairDiscardedAttachments + trimmedAttachments,
                retained = db.readRetainedAttachmentLocators()
            )
        }
        initialized = true
    }

    /**
     * Runs [initialize] once per store instance and lets every other caller
     * (the Application's startup job, a cold-start WorkManager run) wait for
     * it.  Reading [preferences] before this completes observes the empty
     * placeholder state instead of the stored settings.  A failed attempt is
     * retried by the next caller.
     */
    suspend fun ensureInitialized() {
        if (initialized) return
        initializationMutex.withLock {
            if (!initialized) initialize()
        }
    }

    /** Test-only lifecycle shutdown. Production code never closes this store synchronously. */
    suspend fun closeForTest() {
        // Mark the store closed before waiting for the lifecycle/mutation lock.
        // Calls already inside a transaction are allowed to finish; callbacks
        // queued behind this point fail as coroutine cancellation instead of
        // reopening the helper while teardown is in progress.
        closed = true
        // The あいもげ icon cache keeps the last store it loaded from as its save target. A closed store answers with
        // cancellation, which would silently cancel a later picker's load in the same process.
        com.valoser.futacha.shared.classic.AimogeBoardIcons.detachStore(this)
        synchronized(closedBatchExpiryLock) { closedBatchExpiryJob?.cancel() }
        lifecycleScope.cancel()
        // An expiry job may already be inside mutate(). Waiting only for the
        // mutex is not sufficient when cancellation is propagating: a canceled
        // coroutine can still be unwinding its transaction while the helper is
        // being closed. Join the whole lifecycle job first, then close while
        // holding the same mutex used by every DB operation.
        lifecycleJob.join()
        mutex.withLock {
            leaseMutex.withLock {
                lease?.release()
                lease = null
            }
        }
    }

    /**
     * 12-S1 (design part 2, 1-5): the daily backup of the user's data into [directory], unless one was made within a
     * day. On the connection every write goes through (Room's, or today's helper's at 14) and inside this store's
     * [mutex], so no write of this store or of the new tables' DAOs lands in the middle of it. Not recorded by
     * [compatSqlWrapperForTest]: it is not one of the store's own statements. Null when nothing was written. Only the
     * rows are copied under [mutex]; the indexes and the check run with nothing held.
     */
    @IgnorableReturnValue // what was written, for tests; a failure throws
    suspend fun backUpUserDataIfDue(
        directory: java.io.File,
        nowMillis: Long = currentTimeMillis(),
    ): com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.Result? = withContext(Dispatchers.IO) {
        if (closed) throw CancellationException("Compatibility store is closed")
        if (!com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.isDue(directory, nowMillis)) return@withContext null
        val opened = database()
        val checkpoint: (com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.Point) -> Unit =
            { com.valoser.futacha.shared.state.room.compat.CompatDatabases.backupCheckpointForTest(it) }
        // Once begun it ends whole, also for a caller cancelled meanwhile: a copy let go half way made that day's backup late.
        withContext(kotlinx.coroutines.NonCancellable) {
            val copied = mutex.withLock {
                if (closed) throw CancellationException("Compatibility store is closed")
                if (!com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.isDue(directory, nowMillis)) return@withLock null
                com.valoser.futacha.shared.state.room.compat.CompatDatabases.withCopies {
                    com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.copyRows(opened.writeSql(), directory, nowMillis, checkpoint = checkpoint)
                }
            }
            if (copied == null || !com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.checkCopy(copied, checkpoint)) null
            else com.valoser.futacha.shared.state.room.compat.CompatDatabases.withCopies {
                com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup.publish(copied, checkpoint)
            }
        }
    }

    /** Official boards only (see [validatedModernBoards]): the bundled tutorial is never stored here. */
    override val holdsBundledTutorialBoard: Boolean get() = false

    @IgnorableReturnValue // whether boards were added; a failure throws
    override suspend fun bootstrapBoardsIfNeeded(modernBoards: List<BoardSummary>): Boolean = mutate(
        refresh = setOf(ClassicObservableState.BOARDS)
    ) { db ->
        if (db.metadataValue(METADATA_BOARD_BOOTSTRAP_VERSION) != null) return@mutate false
        val imported = validatedModernBoards(modernBoards)
        imported.forEach { board -> db.insertBoardIfMissing(board) }
        db.requireBoardCapacity()
        db.putMetadata(METADATA_BOARD_BOOTSTRAP_VERSION, BOARD_BOOTSTRAP_VERSION.toString())
        true
    }

    override suspend fun rememberModernBoardAliases(modernBoards: List<BoardSummary>) = mutate(
        refresh = setOf(ClassicObservableState.PREFERENCES)
    ) { db -> db.rememberModernBoardAliasesLocked(modernBoards) }

    private fun ClassicSql.rememberModernBoardAliasesLocked(modernBoards: List<BoardSummary>) {
        val db = this
        val key = com.valoser.futacha.shared.classic.CLASSIC_SHARED_BOARD_ALIASES
        val aliases = com.valoser.futacha.shared.classic.updatedCompatBoardAliases(db.readPreferenceValue(key), modernBoards)
        if (db.readPreferenceValue(key) != aliases) db.insertWithOnConflict("compat_preference", null,
            ContentValues().apply { put("key", key); put("value_json", aliases) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @IgnorableReturnValue // the count is for reports; a failure throws
    override suspend fun importModernBoards(modernBoards: List<BoardSummary>): Int = mutate(
        refresh = setOf(ClassicObservableState.BOARDS, ClassicObservableState.PREFERENCES)
    ) { db -> db.importModernBoardsLocked(modernBoards) }

    @IgnorableReturnValue // the count is for the public import; the board pass only needs the boards in
    private fun ClassicSql.importModernBoardsLocked(modernBoards: List<BoardSummary>): Int {
        val db = this
        val added = validatedModernBoards(modernBoards).count { board -> db.insertBoardIfMissing(board) }
        db.requireBoardCapacity()
        val aliasKey = com.valoser.futacha.shared.classic.CLASSIC_SHARED_BOARD_ALIASES
        val aliases = com.valoser.futacha.shared.classic.updatedCompatBoardAliases(db.readPreferenceValue(aliasKey), modernBoards)
        if (db.readPreferenceValue(aliasKey) != aliases) db.insertWithOnConflict("compat_preference", null,
            ContentValues().apply { put("key", aliasKey); put("value_json", aliases) }, SQLiteDatabase.CONFLICT_REPLACE)
        return added
    }

    @IgnorableReturnValue // the count is for reports; a failure throws
    override suspend fun importModernHistory(
        modernHistory: List<com.valoser.futacha.shared.model.ThreadHistoryEntry>
    ): Int = mutate(refresh = setOf(ClassicObservableState.HISTORY)) { db ->
        // Only rows which change and survive trimHistory() are written, and
        // the compatibility update time is kept (see planModernHistoryImport).
        val writes = planModernHistoryImport(
            modernHistory = modernHistory,
            current = db.readHistory(limit = null),
            knownBoardKeys = db.readBoards().mapTo(mutableSetOf()) { it.key },
            tombstoneAt = { url ->
                com.valoser.futacha.shared.classic.classicHistoryDeletedAt(
                    db.historyTombstoneAt(url),
                    db.historyTombstoneAt(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER),
                    db.hasHistoryTombstone(com.valoser.futacha.shared.classic.classicHistoryKeptKey(url)),
                )
            },
            historyLimit = HISTORY_LIMIT_TRIGGER,
            retain = { entries -> retainedAfterHistoryTrim(entries) }
        )
        writes.forEach { entry ->
            db.deleteHistoryTombstone(entry.canonicalUrl)
            db.upsertHistory(entry)
        }
        if (writes.isNotEmpty()) db.trimHistory()
        writes.size
    }

    override suspend fun upsertBoard(board: ClassicBoard) = mutate(
        refresh = setOf(ClassicObservableState.BOARDS)
    ) { db ->
        require(storeCanonicalBoardUrlOf(board.originalUrl) == board.canonicalUrl) { "Invalid Futaba board URL" }
        db.upsertBoard(board)
        db.requireBoardCapacity()
    }

    override suspend fun upsertBoards(boards: List<ClassicBoard>) = mutate(
        refresh = setOf(ClassicObservableState.BOARDS)
    ) { db -> db.upsertBoardsLocked(boards) }

    private fun ClassicSql.upsertBoardsLocked(boards: List<ClassicBoard>) {
        boards.forEach { board ->
            require(storeCanonicalBoardUrlOf(board.originalUrl) == board.canonicalUrl) {
                "Invalid Futaba board URL"
            }
            upsertBoard(board)
        }
        requireBoardCapacity()
    }

    /**
     * Installs the checked-in tutorial board for the profileable benchmark variants.
     *
     * The public import path intentionally accepts only official Futaba hosts. The
     * tutorial fixture uses example.com so a performance test cannot accidentally
     * send posting or refresh traffic to the live service. The only caller is the
     * manifest-disabled [com.valoser.futacha.BenchmarkFixtureReceiver].
     */
    suspend fun upsertBenchmarkTutorialBoard(board: ClassicBoard) = mutate(
        refresh = setOf(ClassicObservableState.BOARDS)
    ) { db ->
        require(
            board.originalUrl == "https://www.example.com/t/futaba.php" &&
                board.canonicalUrl == "https://img.2chan.net/b/"
        ) { "Only the checked-in benchmark tutorial board may bypass URL validation" }
        db.upsertBoard(board)
    }

    override suspend fun reorderBoards(orderedKeys: List<String>) = mutate(
        refresh = setOf(ClassicObservableState.BOARDS)
    ) { db ->
        val existing = db.readBoards().map { it.key }
        require(existing.toSet() == orderedKeys.toSet() && existing.size == orderedKeys.size) {
            "Board reorder must contain every existing board exactly once"
        }
        orderedKeys.forEachIndexed { index, key ->
            db.update("compat_board", ContentValues().apply { put("sort_order", index) }, "board_key=?", arrayOf(key))
        }
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteBoard(boardKey: String) {
        mutateThenCleanup(
            refresh = setOf(
                ClassicObservableState.BOARDS,
                ClassicObservableState.TABS,
                ClassicObservableState.HISTORY,
                ClassicObservableState.WORKSPACE,
                ClassicObservableState.NG_RULES,
                ClassicObservableState.PREFERENCES
            )
        ) { db ->
            val candidates = db.deleteBoardLocked(boardKey)
            AttachmentCleanupMutation(Unit, candidates, db.readRetainedAttachmentLocators())
        }
    }

    /**
     * [deleteBoard]'s statements, run by the caller already holding [mutex] in its transaction (12-S6 design §3-1 3,
     * S6R-M2: the board pass holds it, and [deleteBoard] would wait for itself). Returns the attachment locators to
     * clean once the transaction has committed. Once the boards are on the table, the AppState board tied to the row
     * moves to a row of its own first (design §2, S6R-C3).
     */
    private fun ClassicSql.deleteBoardLocked(boardKey: String): Set<String> {
        val db = this
        run {
            val candidates = db.readDraftAttachmentLocatorsForBoard(boardKey).toMutableSet()
            // The board's thread scopes (its tabs, closed tabs and history) go with it, like its
            // board scope (L86). Read before the closed batches below are cut down.
            val boardThreadKeys = classicBoardThreadScopeKeys(
                boardKey,
                db.readTabs() + db.readClosedBatches().flatMap { batch -> batch.tabs.map(ClosedCompatTab::tab) },
                db.readHistory(limit = null)
            )
            db.query(
                "compat_tab",
                arrayOf("tab_key"),
                "board_key=?",
                arrayOf(boardKey),
                null,
                null,
                null
            ).use { cursor ->
                while (cursor.moveToNext()) db.removeThreadSnapshotAccess(cursor.getString(0))
            }
            db.readClosedBatches().forEach { batch ->
                val removed = batch.tabs.filter { it.tab.boardKey == boardKey }
                if (removed.isEmpty()) return@forEach
                candidates += removed.mapNotNull { it.draft?.attachmentUri }
                val remaining = batch.tabs.filterNot { it.tab.boardKey == boardKey }
                if (remaining.isEmpty()) {
                    db.delete("compat_closed_batch", "batch_id=?", arrayOf(batch.id))
                } else {
                    val repaired = batch.copy(
                        tabs = remaining,
                        selectedTabKey = batch.selectedTabKey?.takeIf { selected ->
                            remaining.any { it.tab.key == selected }
                        }
                    )
                    db.updateClosedBatch(repaired)
                }
            }
            // Every stored row, not only the ones read for the screens (the newest ones of known kinds) (L79).
            db.readNgRuleIdsScopedToRemovedBoard(boardKey, boardThreadKeys)
                .forEach { ruleId -> db.delete("compat_ng_rule", "rule_id=?", arrayOf(ruleId)) }
            // としあき(仮)'s "そ順"/"監視" of the board: a board added again starts in its own order.
            db.delete(
                "compat_preference",
                "key=?",
                arrayOf(com.valoser.futacha.shared.classic.classicCatalogExtraModePreferenceKey(boardKey))
            )
            if (boardsOnTable) ClassicAppBoardRows.moveAppBoardOff(db, boardKey)
            // 12-S7 (design 3-3): the board's history leaves the table as compat_history's cascade took it.
            if (historyOnTable) ClassicHistoryRows.releaseBoard(db, boardKey)
            db.delete("compat_board", "board_key=?", arrayOf(boardKey))
            val workspace = db.readWorkspace()
            val active = workspace.activeTabKey?.takeIf { key -> db.readTab(key) != null }
                ?: workspace.activeTabKey?.let { db.readTabs().firstOrNull()?.key }
            // The catalog shown for the board goes with it, as on iOS and Desktop (L105).
            val host = workspace.catalogHostBoardKey?.takeIf { key -> key != boardKey }
            if (active != workspace.activeTabKey || host != workspace.catalogHostBoardKey) {
                db.updateWorkspace(workspace.copy(activeTabKey = active, catalogHostBoardKey = host))
            }
            return candidates
        }
    }

    override suspend fun openTab(tab: ClassicTab, historyEntry: ClassicHistoryEntry?, select: Boolean) {
        mutateThenCleanup(
            refresh = setOf(
                ClassicObservableState.TABS,
                ClassicObservableState.HISTORY,
                ClassicObservableState.WORKSPACE
            )
        ) { db ->
            val currentAnchor = db.readTab(tab.key)?.scrollAnchor
            val durableTab = currentAnchor?.let { tab.copy(scrollAnchor = it) } ?: tab
            db.upsertTab(durableTab)
            historyEntry?.let { entry ->
                db.deleteHistoryTombstone(entry.canonicalUrl)
                val current = db.readHistory().firstOrNull { it.canonicalUrl == entry.canonicalUrl }
                db.upsertHistory(mergeCompatHistoryEntry(entry, current, recordVisit = true))
            }
            if (select) {
                db.updateWorkspace(db.readWorkspace().copy(activeTabKey = tab.key, generation = db.readWorkspace().generation + 1))
            }
            val trimmedAttachments = db.trimTabs()
            db.trimHistory()
            AttachmentCleanupMutation(Unit, trimmedAttachments, db.readRetainedAttachmentLocators())
        }
    }

    @IgnorableReturnValue // the count is for reports; a failure throws
    override suspend fun addTabsIfAbsent(tabs: List<ClassicTab>, expectedPreferences: Map<String, String?>): Int {
        var added = 0
        mutate(refresh = setOf(ClassicObservableState.TABS)) { db ->
            if (expectedPreferences.any { (key, value) -> db.readPreferenceValue(key) != value }) { added = -1; return@mutate }
            // The boards are read once for the whole batch (audit D6: they were read again for every tab).
            val boardKeys = db.readBoards().mapTo(HashSet()) { it.key }
            tabs.distinctBy { it.key }.forEach { tab ->
                // A tab of a board this store does not hold would break the foreign key.
                if (tab.boardKey in boardKeys && db.readTab(tab.key) == null) {
                    db.upsertTab(tab)
                    added++
                }
            }
        }
        return added
    }

    override suspend fun updateTab(tab: ClassicTab) = mutate(
        refresh = setOf(ClassicObservableState.TABS)
    ) { db ->
        // Metadata/status refreshes frequently operate on a snapshot captured
        // before the latest scroll write. Never let that stale whole-tab copy
        // roll the durable anchor back.
        val currentAnchor = db.readTab(tab.key)?.scrollAnchor
        db.upsertTab(
            if (currentAnchor != null) tab.copy(scrollAnchor = currentAnchor) else tab
        )
    }

    override suspend fun updateTabIfPresent(
        tabKey: String,
        transform: (ClassicTab) -> ClassicTab?
    ): TabUpdate = mutate(refresh = setOf(ClassicObservableState.TABS)) { db ->
        val current = db.readTab(tabKey) ?: return@mutate TabUpdate.Gone
        val next = transform(current)?.pinnedTo(current)?.takeIf { it != current } ?: return@mutate TabUpdate.Unchanged
        db.upsertTab(next)
        TabUpdate.Written
    }

    override suspend fun selectTab(tabKey: String?) = mutate(
        refresh = setOf(ClassicObservableState.WORKSPACE)
    ) { db ->
        require(tabKey == null || db.readTab(tabKey) != null) { "Unknown compatibility tab: $tabKey" }
        val current = db.readWorkspace()
        db.updateWorkspace(current.copy(activeTabKey = tabKey, generation = current.generation + 1))
    }

    @IgnorableReturnValue // the batch is for the undo notice; a failure throws
    override suspend fun closeTabs(
        tabKeys: Set<String>,
        nowEpochMillis: Long,
        finalScrollAnchors: Map<String, ScrollAnchor>,
        closedBy: String?
    ): ClosedTabBatch? {
        var observation = 0L
        val cleanup = mutateThenCleanup(
            afterCommit = { committed -> if (observation != 0L) scheduleClosedBatchExpiry(committed.value, observation) },
            reconcileSharedTabs = true,
            refresh = setOf(
                ClassicObservableState.TABS,
                ClassicObservableState.HISTORY,
                ClassicObservableState.WORKSPACE
            )
        ) { db ->
            // Commit the last frame's anchor in the same transaction that
            // snapshots and removes the tab. A DisposableEffect write can run
            // after deletion and cannot repair the Undo payload.
            finalScrollAnchors.forEach { (tabKey, anchor) ->
                db.readTab(tabKey)?.let { tab ->
                    db.upsertTab(tab.copy(scrollAnchor = anchor))
                    db.readHistory()
                        .firstOrNull { it.canonicalUrl == tab.canonicalUrl }
                        ?.let { db.upsertHistory(it.copy(scrollAnchor = anchor)) }
                }
            }
            val currentTabs = db.readTabs()
            val views = db.readAllTabViews().groupBy(ClassicSharedTabView::tabKey)
            val closed = currentTabs.mapIndexedNotNull { index, tab ->
                // The draft goes into the record (the row cascades with the tab), so the undo brings it back.
                if (tab.key !in tabKeys) null
                else ClosedCompatTab(tab = tab, originalIndex = index, draft = db.readDraft(tab.key), views = views[tab.key].orEmpty())
            }
            if (closed.isEmpty()) {
                return@mutateThenCleanup AttachmentCleanupMutation<ClosedTabBatch?>(null)
            }
            observation = nextClosedBatchObservation()
            val previousBatches = db.readClosedBatches()
            val closedDraftAttachments = closed.mapNotNullTo(mutableSetOf()) { db.readDraft(it.tab.key)?.attachmentUri }
            closed.forEach { db.deleteTabAndRetainSnapshot(it.tab.key, TabDraftFate.KeptInClosedRecord(it)) }
            val workspace = db.readWorkspace()
            val remaining = db.readTabs()
            val selected = workspace.activeTabKey?.takeIf { key -> remaining.any { it.key == key } }
                ?: remaining.firstOrNull()?.key
            db.updateWorkspace(workspace.copy(activeTabKey = selected, generation = workspace.generation + 1))
            val batch = newCompatClosedTabBatch(closed, workspace.activeTabKey, nowEpochMillis, closedBy)
            // Plan B6: the record keeps 20 batches for 24 hours (before, a close dropped every earlier batch).
            val kept = classicKeptClosedBatches(listOf(batch) + previousBatches, nowEpochMillis)
            val dropped = previousBatches.filter { previous -> kept.none { it.id == previous.id } }
            dropped.forEach { db.delete("compat_closed_batch", "batch_id=?", arrayOf(it.id)) }
            db.delete("compat_closed_batch", "batch_id=?", arrayOf(batch.id))
            db.insertClosedBatch(batch)
            val supersededAttachments = dropped.attachmentLocators()
            AttachmentCleanupMutation(batch, supersededAttachments + closedDraftAttachments, db.readRetainedAttachmentLocators())
        }
        return cleanup.value
    }

    override suspend fun restoreClosedTabs(batch: ClosedTabBatch) {
        var observation = 0L
        mutateThenCleanup(
            afterCommit = { if (observation != 0L) scheduleClosedBatchExpiry(null, observation) },
            refresh = setOf(ClassicObservableState.TABS, ClassicObservableState.WORKSPACE, ClassicObservableState.TAB_VIEWS)
        ) { db ->
            // Match the reference app: Undo restores the closed thread row only. A record already brought back (by
            // another mode, plan B6) does nothing.
            val durableBatch = db.readClosedBatches().firstOrNull { it.id == batch.id }
                ?: return@mutateThenCleanup AttachmentCleanupMutation(Unit)
            val trimmedAttachments = db.restoreClosedBatch(durableBatch)
            observation = nextClosedBatchObservation()
            AttachmentCleanupMutation(
                Unit,
                durableBatch.tabs.mapNotNullTo(mutableSetOf()) { it.draft?.attachmentUri } + trimmedAttachments,
                db.readRetainedAttachmentLocators()
            )
        }
    }

    override suspend fun popClosedTabBatch(profile: String, nowEpochMillis: Long, closedSinceEpochMillis: Long): ClosedTabBatch? {
        var observation = 0L
        val cleanup = mutateThenCleanup(
            afterCommit = { if (observation != 0L) scheduleClosedBatchExpiry(null, observation) },
            refresh = setOf(ClassicObservableState.TABS, ClassicObservableState.WORKSPACE, ClassicObservableState.TAB_VIEWS)
        ) { db ->
            val batch = classicClosedBatchFor(db.readClosedBatches(), profile, nowEpochMillis)
                ?.takeIf { it.closedAtEpochMillis >= closedSinceEpochMillis }
                ?: return@mutateThenCleanup AttachmentCleanupMutation<ClosedTabBatch?>(null)
            val trimmedAttachments = db.restoreClosedBatch(batch)
            observation = nextClosedBatchObservation()
            AttachmentCleanupMutation(
                batch,
                batch.tabs.mapNotNullTo(mutableSetOf()) { it.draft?.attachmentUri } + trimmedAttachments,
                db.readRetainedAttachmentLocators()
            )
        }
        return cleanup.value
    }

    override suspend fun countClosedTabBatches(profile: String, nowEpochMillis: Long): Int = read { db ->
        classicKeptClosedBatches(db.readClosedBatches(), nowEpochMillis).count { batch ->
            batch.closedBy == profile || batch.tabs.any { closed -> closed.views.any { it.profile == profile } }
        }
    }

    override suspend fun openSharedTab(
        tab: ClassicTab,
        profile: String?,
        placement: ClassicTabPlacement,
        select: Boolean,
        board: ClassicBoard?
    ): Boolean {
        // G2: the board first (its own validated write), then the tab, its view and the selection as one change.
        if (board != null && read { db -> db.readBoards().none { it.key == board.key } }) upsertBoard(board)
        var opened = false
        mutateThenCleanup(
            refresh = setOf(ClassicObservableState.TABS, ClassicObservableState.WORKSPACE, ClassicObservableState.TAB_VIEWS)
        ) { db ->
            if (db.readBoards().none { it.key == tab.boardKey }) return@mutateThenCleanup AttachmentCleanupMutation(Unit)
            val existing = db.readTab(tab.key)
            val next = mergeCompatReopenedTab(existing, tab)
            if (next != existing) db.upsertTab(next)
            if (profile != null) {
                val views = db.readAllTabViews()
                db.replaceAllTabViews(setOf(profile), classicViewsWith(views, profile, tab.key, placement, tab.insertedAtEpochMillis))
            }
            if (select) db.updateWorkspace(db.readWorkspace().let { it.copy(activeTabKey = tab.key, generation = it.generation + 1) })
            val trimmedAttachments = if (existing == null) db.trimTabs() else emptySet()
            opened = db.readTab(tab.key) != null
            AttachmentCleanupMutation(Unit, trimmedAttachments, db.readRetainedAttachmentLocators())
        }
        return opened
    }

    override suspend fun loadPendingClosedTabs(nowEpochMillis: Long): ClosedTabBatch? {
        var observation = 0L
        val cleanup = mutateThenCleanup(
            afterCommit = { committed -> scheduleClosedBatchExpiry(committed.value, observation) },
            refresh = NO_COMPAT_OBSERVABLE_STATES
        ) { db ->
            val expired = db.readClosedBatches { it.expiresAtEpochMillis <= nowEpochMillis }
            expired.forEach { batch ->
                db.delete("compat_closed_batch", "batch_id=?", arrayOf(batch.id))
            }
            val pending = classicPendingClosedBatch(db.readClosedBatches(), nowEpochMillis)
            observation = nextClosedBatchObservation()
            AttachmentCleanupMutation(
                pending,
                expired.attachmentLocators(),
                db.readRetainedAttachmentLocators()
            )
        }
        return cleanup.value
    }

    override suspend fun upsertHistory(entry: ClassicHistoryEntry) = mutate(
        refresh = setOf(ClassicObservableState.HISTORY)
    ) { db ->
        if (db.hasHistoryTombstone(entry.canonicalUrl)) return@mutate
        // A write of a visit before the clear of everything (begun before it) does not make the row again, whether or not
        // the clear's mark for that address is still kept: the clear's own mark decides.
        val deletedAt = com.valoser.futacha.shared.classic.classicHistoryDeletedAt(
            null,
            db.historyTombstoneAt(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER),
            db.hasHistoryTombstone(com.valoser.futacha.shared.classic.classicHistoryKeptKey(entry.canonicalUrl)),
        )
        val current = db.readHistory().firstOrNull { it.canonicalUrl == entry.canonicalUrl }
        if (current == null && deletedAt != null && entry.lastVisitedEpochMillis <= deletedAt) return@mutate
        db.upsertHistory(mergeCompatHistoryEntry(entry, current))
        db.trimHistory()
    }

    @IgnorableReturnValue // false only means the entry is gone (deleted meanwhile); a failure throws
    override suspend fun updateHistoryIfPresent(
        canonicalUrl: String,
        transform: (ClassicHistoryEntry) -> ClassicHistoryEntry?
    ): Boolean = mutate(refresh = setOf(ClassicObservableState.HISTORY)) { db ->
        if (db.hasHistoryTombstone(canonicalUrl)) return@mutate false
        val current = db.readHistory().firstOrNull { it.canonicalUrl == canonicalUrl } ?: return@mutate false
        val next = transform(current)?.copy(canonicalUrl = current.canonicalUrl) ?: return@mutate false
        db.upsertHistory(next)
        true
    }

    /**
     * One-transaction form of [applyCatalogReplyCountsOneByOne]: the same per-row rules
     * (counts only grow, missing rows and tombstoned history are never created, key/URL/anchor
     * stay as stored), but all rows are written, and the observable tabs/history are re-read,
     * once for the whole catalog instead of once per update.
     */
    @IgnorableReturnValue // the count is for reports; a failure throws
    override suspend fun applyCatalogReplyCounts(updates: List<ClassicCatalogReplyCountUpdate>): Int {
        if (updates.isEmpty()) return 0
        return mutate(
            refresh = setOf(ClassicObservableState.TABS, ClassicObservableState.HISTORY)
        ) { db ->
            var changedTabs = 0
            // Read the history once; later updates of the same URL see earlier ones.
            var historyByUrl: MutableMap<String, ClassicHistoryEntry>? = null
            for (update in updates) {
                val currentTab = db.readTab(update.tabKey)
                if (currentTab != null && currentTab.replyCount < update.replyCount) {
                    db.upsertTab(currentTab.copy(replyCount = update.replyCount).pinnedTo(currentTab))
                    changedTabs++
                }
                if (db.hasHistoryTombstone(update.canonicalUrl)) continue
                val byUrl = historyByUrl ?: db.readHistory().associateByTo(HashMap<String, ClassicHistoryEntry>()) { it.canonicalUrl }
                    .also { historyByUrl = it }
                val currentEntry = byUrl[update.canonicalUrl] ?: continue
                if (currentEntry.replyCount >= update.replyCount) continue
                val next = currentEntry.copy(replyCount = update.replyCount, canonicalUrl = currentEntry.canonicalUrl)
                db.upsertHistory(next)
                byUrl[update.canonicalUrl] = next
            }
            changedTabs
        }
    }

    override suspend fun recordHistoryVisit(entry: ClassicHistoryEntry) = mutate(
        refresh = setOf(ClassicObservableState.HISTORY)
    ) { db ->
        db.deleteHistoryTombstone(entry.canonicalUrl)
        val current = db.readHistory().firstOrNull { it.canonicalUrl == entry.canonicalUrl }
        db.upsertHistory(mergeCompatHistoryEntry(entry, current, recordVisit = true))
        db.trimHistory()
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteHistory(canonicalUrl: String) = mutate(
        refresh = setOf(ClassicObservableState.HISTORY)
    ) { db ->
        db.putHistoryTombstone(canonicalUrl)
        db.deleteHistoryRows(listOf(canonicalUrl))
        db.trimHistoryTombstones()
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteHistories(canonicalUrls: Collection<String>) {
        if (canonicalUrls.isEmpty()) return
        mutate(refresh = setOf(ClassicObservableState.HISTORY)) { db ->
            canonicalUrls.distinct().forEach { canonicalUrl ->
                db.putHistoryTombstone(canonicalUrl)
                db.deleteHistoryRows(listOf(canonicalUrl))
            }
            db.trimHistoryTombstones()
        }
    }

    private val screenHeldTabs = com.valoser.futacha.shared.classic.ClassicScreenHeldTabs()

    override fun setScreenHeldTabs(profile: com.valoser.futacha.shared.mode.ExperienceProfile, keys: Set<String>) =
        screenHeldTabs.set(profile, keys)

    override suspend fun forgetHistoryTombstones(canonicalUrls: Collection<String>) {
        if (canonicalUrls.isEmpty()) return
        mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
            // Each reopened row alone is excepted from the last clear; the clear's time stays for every other row.
            canonicalUrls.distinct().forEach { canonicalUrl -> db.keepHistoryRowFromClear(canonicalUrl) }
            db.trimHistoryTombstones()
        }
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun clearHistory() {
        mutate(
            refresh = setOf(ClassicObservableState.HISTORY)
        ) { db ->
            (db.readHistory().map { it.canonicalUrl } + db.readTabs().map { it.canonicalUrl })
                .distinct()
                .forEach { canonicalUrl -> db.putHistoryTombstone(canonicalUrl) }
            db.putHistoryTombstone(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER)
            // The exceptions were from the clear before; this one has none.
            db.deleteHistoryTombstonesStartingWith(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_KEPT_PREFIX)
            db.deleteAllHistoryRows()
            db.trimHistoryTombstones()
        }
        // P12-15 / R-5 / S-3: the backups and pre-move copies that still hold it go too.
        if (databaseName == com.valoser.futacha.shared.state.room.compat.CompatDatabases.DEFAULT_NAME) {
            com.valoser.futacha.shared.state.room.compat.CompatDatabases.eraseCopiesHoldingHistory(appContext)
        }
    }

    override suspend fun saveDraft(draft: ClassicReplyDraft) = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db -> db.upsertDraft(draft) }

    override suspend fun loadDraft(tabKey: String): ClassicReplyDraft? = read { it.readDraft(tabKey) }

    override suspend fun editDraft(tabKey: String, edit: (ClassicReplyDraft?) -> ClassicReplyDraft?): ClassicReplyDraft? =
        mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
            edit(db.readDraft(tabKey))?.also { changed -> db.upsertDraft(changed) }
        }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteDraft(tabKey: String) = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        db.removeDraftRow(tabKey)
        Unit
    }

    override suspend fun changeDraft(
        tabKey: String,
        change: (ClassicReplyDraft?) -> com.valoser.futacha.shared.classic.DraftChange<ClassicReplyDraft>,
    ): com.valoser.futacha.shared.classic.DraftChange<ClassicReplyDraft> = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        change(db.readDraft(tabKey)).also { done ->
            when (done) {
                is com.valoser.futacha.shared.classic.DraftChange.Store -> db.upsertDraft(done.row)
                com.valoser.futacha.shared.classic.DraftChange.Remove -> db.removeDraftRow(tabKey)
                com.valoser.futacha.shared.classic.DraftChange.Leave -> Unit
            }
        }
    }

    override suspend fun mirrorModeDrafts(
        profile: String,
        drafts: Map<String, com.valoser.futacha.shared.classic.ModeDraftText?>,
        complete: Boolean,
        claims: List<com.valoser.futacha.shared.classic.DraftMirrorClaim>
    ) = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        val prefix = "$DRAFT_MIRROR_KEY_PREFIX$profile:"
        val records = db.query("compat_metadata", arrayOf("key", "value"), "key GLOB ?", arrayOf("$prefix*"), null, null, null).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    com.valoser.futacha.shared.classic.DraftMirrorRecord.decode(cursor.getString(1))?.let { put(cursor.getString(0).removePrefix(prefix), it) }
                }
            }
        }.toMutableMap()
        claims.forEach { claim ->
            // Taken over only while the row is still the one the writing opened with.
            if (db.readDraft(claim.tabKey) == claim.seen) {
                records[claim.tabKey] = com.valoser.futacha.shared.classic.DraftMirrorRecord(claim.seen.mirrorFingerprint(), Long.MIN_VALUE)
                db.putMetadata(prefix + claim.tabKey, records.getValue(claim.tabKey).encode())
            }
        }
        val keys = LinkedHashSet(drafts.keys).apply { if (complete) addAll(records.keys) }
        keys.forEach { tabKey ->
            val step = com.valoser.futacha.shared.classic.classicDraftMirrorStep(
                tabKey, db.readDraft(tabKey), records[tabKey], drafts[tabKey], db.tabRowExistsForDraft(tabKey)
            )
            when (step) {
                is com.valoser.futacha.shared.classic.DraftMirrorStep.Write -> db.upsertDraft(step.row)
                com.valoser.futacha.shared.classic.DraftMirrorStep.Remove -> db.removeDraftRow(tabKey)
                is com.valoser.futacha.shared.classic.DraftMirrorStep.Release -> db.upsertDraft(step.row)
                is com.valoser.futacha.shared.classic.DraftMirrorStep.Keep -> Unit
            }
            val record = step.record
            if (record == null) db.delete("compat_metadata", "key=?", arrayOf(prefix + tabKey)) else db.putMetadata(prefix + tabKey, record.encode())
        }
    }

    override suspend fun saveBuildDraft(draft: ClassicBuildDraft) = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db -> db.upsertBuildDraft(draft) }

    override suspend fun loadBuildDraft(boardKey: String): ClassicBuildDraft? = read { it.readBuildDraft(boardKey) }

    override suspend fun editBuildDraft(boardKey: String, edit: (ClassicBuildDraft?) -> ClassicBuildDraft?): ClassicBuildDraft? =
        mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
            edit(db.readBuildDraft(boardKey))?.also { changed -> db.upsertBuildDraft(changed) }
        }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteBuildDraft(boardKey: String) = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        db.delete("compat_build_draft", "board_key=?", arrayOf(boardKey))
        Unit
    }

    override suspend fun changeBuildDraft(
        boardKey: String,
        change: (ClassicBuildDraft?) -> com.valoser.futacha.shared.classic.DraftChange<ClassicBuildDraft>,
    ): com.valoser.futacha.shared.classic.DraftChange<ClassicBuildDraft> = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        change(db.readBuildDraft(boardKey)).also { done ->
            when (done) {
                is com.valoser.futacha.shared.classic.DraftChange.Store -> db.upsertBuildDraft(done.row)
                com.valoser.futacha.shared.classic.DraftChange.Remove -> { val _ = db.delete("compat_build_draft", "board_key=?", arrayOf(boardKey)) }
                com.valoser.futacha.shared.classic.DraftChange.Leave -> Unit
            }
        }
    }

    override suspend fun saveThreadSnapshot(snapshot: ClassicThreadSnapshot, replyCount: TabReplyCount): ThreadSnapshotSave = mutate(
        refresh = setOf(ClassicObservableState.TABS)
    ) { db ->
        validateThreadSnapshot(snapshot)
        val saved = db.writeThreadSnapshot(snapshot, replyCount, rejectStale = true)
        if (saved is ThreadSnapshotSave.Saved) db.enforceThreadSnapshotQuota()
        saved
    }

    override suspend fun markOwnPostDeleted(tabKey: String, postNo: String, imageOnly: Boolean): ClassicThreadSnapshot? = mutate(
        refresh = setOf(ClassicObservableState.TABS)
    ) { db ->
        val stored = db.readThreadSnapshot(tabKey).snapshot ?: return@mutate null
        val revised = com.valoser.futacha.shared.classic.applyCompatOwnDeletion(
            snapshot = stored, postNo = postNo, imageOnly = imageOnly, revision = stored.revision + 1
        ) ?: return@mutate null
        validateThreadSnapshot(revised)
        when (db.writeThreadSnapshot(revised, TabReplyCount.Kept, rejectStale = true)) {
            is ThreadSnapshotSave.Saved -> revised
            // Not reached: nothing else writes inside this step, and the revision is one after the stored one.
            is ThreadSnapshotSave.Stale -> null
        }
    }

    // Loading a body is a read; every thread open used to hold a write
    // transaction for the whole decode. The access time used by the cache
    // quota only orders bodies, so it is written afterwards and only when
    // another body was accessed later (reopening or reloading the most
    // recent thread writes nothing).
    override suspend fun loadThreadSnapshot(tabKey: String): ClassicThreadSnapshot? =
        finishThreadSnapshotReads(read { db -> listOf(db.readThreadSnapshot(tabKey)) })

    override suspend fun loadThreadSnapshotByCanonicalUrl(
        canonicalUrl: String
    ): ClassicThreadSnapshot? {
        val parsed = canonicalizeThreadUrl(canonicalUrl) ?: return null
        val tabKey = compatTabKey(parsed.canonicalUrl)
        val reads = read { db ->
            val direct = db.readThreadSnapshot(tabKey)
            if (direct.snapshot != null) return@read listOf(direct)
            val byTab = db.readTabs().firstOrNull { it.canonicalUrl == parsed.canonicalUrl }
                ?.let { tab -> db.readThreadSnapshot(tab.key) }
            listOfNotNull(direct, byTab)
        }
        return finishThreadSnapshotReads(reads)
    }

    private suspend fun finishThreadSnapshotReads(reads: List<ThreadSnapshotRead>): ClassicThreadSnapshot? {
        val now = currentTimeMillis()
        val pending = reads.filter { it.needsWrite(now) }
        if (pending.isNotEmpty()) {
            try {
                mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
                    pending.forEach { db.applyThreadSnapshotRead(it, now) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Bookkeeping only: the body was read successfully.
                Logger.e("AndroidCompatibilityStore", "Failed to record a compatibility thread cache access", failure)
            }
        }
        return reads.firstNotNullOfOrNull { it.snapshot }
    }

    private fun ThreadSnapshotRead.needsWrite(now: Long): Boolean = when {
        corruptPositions.isNotEmpty() -> true
        snapshot == null -> accessedAt != null
        accessedAt == null -> true
        else -> !isMostRecentlyAccessed || now < accessedAt
    }

    override suspend fun saveSharedThreadSnapshot(
        canonicalUrl: String,
        originalUrl: String,
        boardName: String,
        title: String,
        thumbnailUrl: String?,
        snapshot: ClassicThreadSnapshot,
        replyCount: TabReplyCount,
    ): SharedThreadSnapshotSave {
        // The tabs read inside are shown after the commit (audit 2026-12-08 S04-03): set inside the transaction, a
        // commit that then failed (no space) left the screens on rows that were never written. They are shown under the
        // lock, before the next write (2026-12-15): shown once the call returned, a late caller hid a newer write.
        val (saved, _) = mutate(
            refresh = NO_COMPAT_OBSERVABLE_STATES,
            publishLocked = { (_, tabsAfter) -> tabsAfter?.let(::publishTabs) },
        ) { db ->
            saveSharedThreadSnapshotLocked(db, canonicalUrl, snapshot, replyCount)
        }
        return saved
    }

    private fun saveSharedThreadSnapshotLocked(
        db: ClassicSql,
        canonicalUrl: String,
        snapshot: ClassicThreadSnapshot,
        replyCount: TabReplyCount,
    ): Pair<SharedThreadSnapshotSave, List<ClassicTab>?> {
        val parsed = canonicalizeThreadUrl(canonicalUrl) ?: return SharedThreadSnapshotSave.Unusable to null
        val tabKey = compatTabKey(parsed.canonicalUrl)
        validateThreadSnapshot(snapshot)
        // Body cache writes are not visits. Keep compatibility tabs/history
        // untouched so deleting history cannot be undone by a modern load.
        val sharedSnapshot = snapshot.copy(tabKey = tabKey)
        val saved = db.writeThreadSnapshot(
            sharedSnapshot,
            replyCount,
            rejectStale = true,
            allowMissingTab = true
        )
        if (saved is ThreadSnapshotSave.Saved) {
            db.enforceThreadSnapshotQuota()
            // An already open compatibility tab gets its reply count and
            // snapshot revision updated (and the quota may clear others'
            // revisions). Scroll-anchor writes no longer re-read every tab,
            // so publish the change (after the commit); StateFlow drops an equal list.
            return saved to db.readTabs()
        }
        return saved to null
    }

    override suspend fun threadSnapshotCacheUsageBytes(): Long = read { db ->
        db.threadSnapshotCacheTotalBytes()
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @IgnorableReturnValue
    override suspend fun clearThreadSnapshotCache(): Long = mutate(
        refresh = setOf(ClassicObservableState.TABS)
    ) { db ->
        val removedBytes = db.threadSnapshotCacheTotalBytes()
        db.delete("compat_post", null, null)
        db.delete("compat_thread_snapshot", null, null)
        db.update("compat_tab", ContentValues().apply { put("snapshot_revision", 0L) }, null, null)
        db.delete(
            "compat_metadata",
            "key LIKE ?",
            arrayOf("$THREAD_SNAPSHOT_ACCESS_PREFIX%")
        )
        removedBytes
    }

    // Runs on every scroll stop. Re-reading every tab and the whole history
    // from SQLite and re-emitting fresh copies replaced the compatibility
    // UI's top-level state and recomposed everything. Patch only the affected
    // tab and history entry in memory; every other element keeps its identity.
    override suspend fun updateScrollAnchor(tabKey: String, anchor: ScrollAnchor) {
        // Which in-memory lists to patch is decided inside, the patch made after the commit (audit 2026-12-08 S04-03),
        // under the lock (2026-12-15: patched once the call returned, a late caller put an older anchor over a newer one).
        val _ = mutate(
            refresh = NO_COMPAT_OBSERVABLE_STATES,
            publishLocked = { (historyUrl, tabUpdated) -> publishScrollAnchor(tabKey, anchor, historyUrl, tabUpdated) },
        ) { db -> updateScrollAnchorLocked(db, tabKey, anchor) }
    }

    private fun publishScrollAnchor(tabKey: String, anchor: ScrollAnchor, historyUrl: String?, tabUpdated: Boolean) {
        checkPublishing()
        historyUrl?.let { historyState.value = historyState.value.withCompatHistoryScrollAnchor(it, anchor) }
        if (tabUpdated) tabsState.value = tabsState.value.withCompatTabScrollAnchor(tabKey, anchor)
    }

    private fun publishTabs(tabs: List<ClassicTab>) {
        checkPublishing()
        tabsState.value = tabs
    }

    /**
     * What the screens are shown changes only under [mutex], right after the commit that made it (or the read that
     * found it): shown later, outside, an earlier write could hide a later one.
     */
    private fun checkPublishing() = check(mutex.isLocked) { "the store's state is shown only under its lock" }

    /** The scroll anchor's writes: the history row's URL when one was updated, and whether the tab was. */
    private fun updateScrollAnchorLocked(db: ClassicSql, tabKey: String, anchor: ScrollAnchor): Pair<String?, Boolean> {
        var historyUrl: String? = null
        val encodedAnchor = json.encodeToString(anchorSerializer, anchor)
        val updatedTabs = db.update(
            "compat_tab",
            ContentValues().apply { put("scroll_anchor_json", encodedAnchor) },
            "tab_key=?",
            arrayOf(tabKey)
        )
        // History entries are also used to recreate a tab after it was closed.
        // Keeping only compat_tab up to date made a close/reopen path fall back
        // to the older history anchor even though the open tab had been saved.
        db.query(
            "compat_tab",
            arrayOf("canonical_url"),
            "tab_key=?",
            arrayOf(tabKey),
            null,
            null,
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val canonicalUrl = cursor.getString(0)
                val updatedHistory = if (historyOnTable) {
                    ClassicHistoryRows.updatePosition(db, canonicalUrl, encodedAnchor)
                } else db.update(
                    "compat_history",
                    ContentValues().apply { put("scroll_anchor_json", encodedAnchor) },
                    "canonical_url=?",
                    arrayOf(canonicalUrl)
                )
                if (updatedHistory > 0) historyUrl = canonicalUrl
            }
        }
        return historyUrl to (updatedTabs > 0)
    }

    override suspend fun updateWorkspace(record: ClassicWorkspaceRecord) = mutate(
        refresh = setOf(ClassicObservableState.WORKSPACE)
    ) { db -> db.updateWorkspace(record) }

    override suspend fun loadCatalogPreference(boardKey: String): ClassicCatalogPreference = read { db ->
        db.readCatalogPreference(boardKey)
    }

    override suspend fun saveCatalogPreference(preference: ClassicCatalogPreference) = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        require(db.readBoards().any { it.key == preference.boardKey }) { "Unknown compatibility board" }
        db.upsertCatalogPreference(preference)
        Unit
    }

    override suspend fun saveCatalogSnapshot(
        snapshot: ClassicCatalogSnapshot,
        dropped: CatalogDroppedTracking,
    ): CatalogSnapshotSave = mutate(refresh = setOf(ClassicObservableState.TABS)) { db ->
        val written = db.writeCatalogSnapshotLocked(snapshot, dropped) { current ->
            snapshot.revision.takeIf { current == null || current < it }
        }
        when (written) {
            is CatalogWrite.Written -> CatalogSnapshotSave.Saved
            is CatalogWrite.Refused -> CatalogSnapshotSave.Stale(checkNotNull(written.storedRevision))
        }
    }

    override suspend fun saveCatalogSnapshotAfter(
        readRevision: Long?,
        snapshot: ClassicCatalogSnapshot,
        dropped: CatalogDroppedTracking,
    ): CatalogSaveAfterRead = mutate(refresh = setOf(ClassicObservableState.TABS)) { db ->
        // The store gives the revision: after the stored one whatever the device clock says (2026-12-15: a clock set
        // back made every later catalog older than the stored one, refused until the clock caught up).
        val written = db.writeCatalogSnapshotLocked(snapshot, dropped) { current ->
            if (current != readRevision) null else maxOf(snapshot.revision, (current ?: -1L) + 1L)
        }
        when (written) {
            is CatalogWrite.Written -> CatalogSaveAfterRead.Saved(written.revision)
            is CatalogWrite.Refused -> CatalogSaveAfterRead.Changed(written.storedRevision)
        }
    }

    /** What [writeCatalogSnapshotLocked] did: written at a revision, or refused with the stored one. */
    private sealed interface CatalogWrite {
        data class Written(val revision: Long) : CatalogWrite
        data class Refused(val storedRevision: Long?) : CatalogWrite
    }

    /**
     * Under the store's lock: writes [snapshot] as a new generation at the revision [revisionFor] gives for the stored
     * one (null refuses), keeping the items' states, the dropped threads ([dropped]) and the tabs' reply counts.
     */
    private fun ClassicSql.writeCatalogSnapshotLocked(
        snapshot: ClassicCatalogSnapshot,
        dropped: CatalogDroppedTracking,
        revisionFor: (storedRevision: Long?) -> Long?,
    ): CatalogWrite {
        val db = this
        val trackDropped = dropped is CatalogDroppedTracking.On
        val requestedThreadCount = (dropped as? CatalogDroppedTracking.On)?.requestedThreadCount ?: snapshot.items.size
        val probedGoneThreadIds = (dropped as? CatalogDroppedTracking.On)?.probedGoneThreadIds.orEmpty()
        require(snapshot.boardKey.isNotBlank()) { "Compatibility catalog snapshot requires a board" }
        require(snapshot.revision >= 0L) { "Compatibility catalog revision must be non-negative" }
        require(snapshot.items.size <= MAX_COMPAT_CATALOG_SNAPSHOT_ITEMS) {
            "Compatibility catalog snapshot exceeds $MAX_COMPAT_CATALOG_SNAPSHOT_ITEMS items"
        }
        require(snapshot.items.map { it.id }.toSet().size == snapshot.items.size) {
            "Compatibility catalog item IDs must be unique"
        }
        require(db.readBoards().any { it.key == snapshot.boardKey }) { "Unknown compatibility board" }
        val mode = snapshot.sort.name
        val currentHeader = db.query(
            "compat_catalog_snapshot",
            arrayOf("revision", "fetched_at"),
            "board_key=? AND mode=?",
            arrayOf(snapshot.boardKey, mode),
            null,
            null,
            "revision DESC",
            "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) to cursor.getLong(1) else null }
        val currentRevision = currentHeader?.first
        val revision = revisionFor(currentRevision) ?: return CatalogWrite.Refused(currentRevision)
        val previousItems = if (currentRevision != null) {
            db.query(
                "compat_catalog_item",
                arrayOf("item_json"),
                "board_key=? AND mode=? AND revision=? AND length(item_json)<=?",
                arrayOf(
                    snapshot.boardKey,
                    mode,
                    currentRevision.toString(),
                    MAX_COMPAT_CATALOG_ITEM_JSON_CHARS.toString()
                ),
                null,
                null,
                "position ASC",
                MAX_COMPAT_CATALOG_SNAPSHOT_ITEMS.toString()
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        runCatching {
                            json.decodeFromString(catalogItemSerializer, cursor.getString(0))
                        }.getOrNull()?.let(::add)
                    }
                }
            }
        } else {
            emptyList()
        }
        val previousStates = previousItems.associate { it.id to it.toState() }
        val itemStates = buildCompatCatalogItemStates(
            items = snapshot.items,
            previousStates = previousStates + snapshot.itemStates,
            fetchedAtEpochMillis = snapshot.fetchedAtEpochMillis,
            sort = snapshot.sort,
            requestedThreadCount = requestedThreadCount
        )
        db.insertOrThrow(
            "compat_catalog_snapshot",
            null,
            ContentValues().apply {
                put("board_key", snapshot.boardKey)
                put("mode", mode)
                put("revision", revision)
                put("fetched_at", snapshot.fetchedAtEpochMillis)
            }
        )
        snapshot.items.forEachIndexed { position, item ->
            db.insertOrThrow(
                "compat_catalog_item",
                null,
                ContentValues().apply {
                    put("board_key", snapshot.boardKey)
                    put("mode", mode)
                    put("revision", revision)
                    put("position", position)
                    put(
                        "item_json",
                        json.encodeToString(
                            catalogItemSerializer,
                            ClassicCatalogSnapshotItem.from(item, itemStates[item.id])
                        )
                    )
                }
            )
        }
        if (trackDropped) {
            db.recordDroppedCatalogItems(snapshot, previousItems, requestedThreadCount, probedGoneThreadIds, currentHeader?.second ?: 0L)
        }
        db.pruneCatalogGenerationsAndCountReplies(snapshot, mode)
        return CatalogWrite.Written(revision)
    }

    private fun ClassicSql.recordDroppedCatalogItems(
        snapshot: ClassicCatalogSnapshot,
        previousItems: List<ClassicCatalogSnapshotItem>,
        requestedThreadCount: Int,
        probedGoneThreadIds: Set<String>,
        lastSeenAt: Long,
    ) {
        val currentIds = snapshot.items.mapTo(mutableSetOf()) { it.id }
        currentIds.forEach { threadId ->
            delete(
                "compat_catalog_dropped",
                "board_key=? AND thread_id=?",
                arrayOf(snapshot.boardKey, threadId)
            )
        }
        val diff = diffCompatCatalogGenerations(
            current = snapshot.items,
            previous = previousItems.map(ClassicCatalogSnapshotItem::toCatalogItem),
            requestedThreadCount = requestedThreadCount,
            enabled = true
        )
        val classified = buildList {
            diff.vanishedWithin.forEach { item ->
                add(
                    item to if (item.id in probedGoneThreadIds) {
                        ClassicCatalogDroppedClass.DELETED
                    } else {
                        ClassicCatalogDroppedClass.ISOLATED
                    }
                )
            }
            diff.vanishedBottom.forEach { add(it to ClassicCatalogDroppedClass.DIE) }
        }
        val previousById = previousItems.associateBy(ClassicCatalogSnapshotItem::id)
        classified.forEach { (droppedItem, classification) ->
            putDroppedCatalogItem(
                snapshot.boardKey, previousById[droppedItem.id] ?: ClassicCatalogSnapshotItem.from(droppedItem),
                droppedAt = snapshot.fetchedAtEpochMillis, lastSeenAt = lastSeenAt, classification = classification
            )
        }
        pruneDroppedCatalogItems(snapshot.boardKey)
    }

    private fun ClassicSql.putDroppedCatalogItem(
        boardKey: String, dropped: ClassicCatalogSnapshotItem, droppedAt: Long, lastSeenAt: Long, classification: ClassicCatalogDroppedClass,
    ) {
        insertWithOnConflict(
            "compat_catalog_dropped",
            null,
            ContentValues().apply {
                put("board_key", boardKey)
                put("thread_id", dropped.id)
                put("item_json", json.encodeToString(catalogItemSerializer, dropped))
                put("dropped_at", droppedAt)
                put("last_seen_at", lastSeenAt)
                put("drop_class", classification.name)
                put("inserted_at", droppedAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun ClassicSql.pruneDroppedCatalogItems(boardKey: String) {
        execSQL(
            """DELETE FROM compat_catalog_dropped
                WHERE board_key=? AND thread_id NOT IN (
                    SELECT thread_id FROM compat_catalog_dropped
                    WHERE board_key=? ORDER BY last_seen_at DESC LIMIT ?
                )""".trimIndent(),
            arrayOf<Any?>(boardKey, boardKey, MAX_COMPAT_CATALOG_DROPPED_ITEMS)
        )
    }

    private fun ClassicSql.pruneCatalogGenerationsAndCountReplies(snapshot: ClassicCatalogSnapshot, mode: String) {
        execSQL(
            """DELETE FROM compat_catalog_snapshot
                WHERE board_key=? AND mode=? AND revision NOT IN (
                    SELECT revision FROM compat_catalog_snapshot
                    WHERE board_key=? AND mode=? ORDER BY revision DESC LIMIT ?
                )""".trimIndent(),
            arrayOf<Any?>(
                snapshot.boardKey,
                mode,
                snapshot.boardKey,
                mode,
                MAX_COMPAT_CATALOG_SNAPSHOT_GENERATIONS
            )
        )
        // The six generations are kept per board and sort; across many boards that is still
        // unbounded, so the oldest-fetched generations of the whole table are dropped
        // beyond a global limit (items go with them through the foreign key cascade).
        execSQL(
            """DELETE FROM compat_catalog_snapshot WHERE rowid IN (
                    SELECT rowid FROM compat_catalog_snapshot ORDER BY fetched_at ASC, revision ASC
                    LIMIT MAX(0, (SELECT COUNT(*) FROM compat_catalog_snapshot) - ?)
                )""".trimIndent(),
            arrayOf<Any?>(MAX_COMPAT_CATALOG_SNAPSHOT_TOTAL_GENERATIONS)
        )
        val replyCounts = com.valoser.futacha.shared.classic.catalogReplyCountsByUrl(snapshot.items)
        readTabs().forEach { tab ->
            val updated = com.valoser.futacha.shared.classic.updatedCatalogReplyCount(tab, replyCounts, snapshot.fetchedAtEpochMillis)
            if (updated != tab) update("compat_tab", ContentValues().apply {
                put("reply_count", updated.replyCount)
                put("content_updated_at", updated.contentUpdatedAtEpochMillis)
            }, "tab_key=?", arrayOf(tab.key))
        }
    }

    override suspend fun loadCatalogSnapshot(
        boardKey: String,
        sort: ClassicCatalogSort,
        generation: Int
    ): ClassicCatalogSnapshot? = read { db ->
        if (generation < 0 || generation >= MAX_COMPAT_CATALOG_SNAPSHOT_GENERATIONS) return@read null
        val mode = sort.name
        val header = db.query(
            "compat_catalog_snapshot",
            arrayOf("revision", "fetched_at"),
            "board_key=? AND mode=?",
            arrayOf(boardKey, mode),
            null,
            null,
            "revision DESC",
            // Android 8's SQLiteQueryBuilder only accepts the legacy
            // "offset,count" spelling.  Although SQLite itself accepts
            // "count OFFSET offset", the framework rejects that clause
            // before it reaches SQLite on API 26.
            "$generation,1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getLong(1)
        } ?: return@read null
        val storedItems = db.query(
            "compat_catalog_item",
            arrayOf("item_json"),
            "board_key=? AND mode=? AND revision=? AND length(item_json)<=?",
            arrayOf(boardKey, mode, header.first.toString(), MAX_COMPAT_CATALOG_ITEM_JSON_CHARS.toString()),
            null,
            null,
            "position ASC",
            MAX_COMPAT_CATALOG_SNAPSHOT_ITEMS.toString()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    runCatching {
                        json.decodeFromString(catalogItemSerializer, cursor.getString(0))
                    }.getOrNull()?.let(::add)
                }
            }
        }
        ClassicCatalogSnapshot(
            boardKey = boardKey,
            sort = sort,
            revision = header.first,
            fetchedAtEpochMillis = header.second,
            items = storedItems.map(ClassicCatalogSnapshotItem::toCatalogItem),
            itemStates = storedItems.associate { it.id to it.toState() }
        )
    }

    override suspend fun recordDroppedCatalogItems(
        boardKey: String, listedThreadIds: Set<String>, dropped: List<ClassicDroppedCatalogItem>
    ) = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        if (db.readBoards().none { it.key == boardKey }) return@mutate
        // Only the rows there are looked up: a catalog lists thousands of threads, the record has few.
        db.recordedDroppedThreadIds(boardKey).filter { it in listedThreadIds }.forEach { threadId ->
            db.delete("compat_catalog_dropped", "board_key=? AND thread_id=?", arrayOf(boardKey, threadId))
        }
        val left = dropped.filterNot { it.item.id in listedThreadIds }
        left.forEach {
            db.putDroppedCatalogItem(boardKey, ClassicCatalogSnapshotItem.from(it.item), it.droppedAtEpochMillis, it.lastSeenAtEpochMillis, it.classification)
        }
        if (left.isNotEmpty()) db.pruneDroppedCatalogItems(boardKey)
    }

    private fun ClassicSql.recordedDroppedThreadIds(boardKey: String): List<String> =
        query("compat_catalog_dropped", arrayOf("thread_id"), "board_key=?", arrayOf(boardKey), null, null, null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    override suspend fun loadDroppedCatalogItems(boardKey: String): List<ClassicDroppedCatalogItem> = read { db ->
        db.query(
            "compat_catalog_dropped",
            arrayOf("item_json", "dropped_at", "last_seen_at", "drop_class"),
            "board_key=? AND length(item_json)<=?",
            arrayOf(boardKey, MAX_COMPAT_CATALOG_ITEM_JSON_CHARS.toString()),
            null,
            null,
            "last_seen_at DESC",
            MAX_COMPAT_CATALOG_DROPPED_ITEMS.toString()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    runCatching {
                        json.decodeFromString(catalogItemSerializer, cursor.getString(0)).toCatalogItem()
                    }.getOrNull()?.let { item ->
                        add(
                            ClassicDroppedCatalogItem(
                                boardKey = boardKey,
                                item = item,
                                droppedAtEpochMillis = cursor.getLong(1),
                                lastSeenAtEpochMillis = cursor.getLong(2),
                                classification = runCatching {
                                    ClassicCatalogDroppedClass.valueOf(cursor.getString(3))
                                }.getOrDefault(ClassicCatalogDroppedClass.DIE)
                            )
                        )
                    }
                }
            }
        }
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @IgnorableReturnValue // the count is for reports; a failure throws
    override suspend fun deleteDroppedCatalogItems(
        boardKey: String,
        classification: ClassicCatalogDroppedClass
    ): Int = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        db.delete(
            "compat_catalog_dropped",
            "board_key=? AND drop_class=?",
            arrayOf(boardKey, classification.name)
        )
    }

    override suspend fun loadSharedData(): Map<String, String> = read { db ->
        db.query(
            "compat_metadata", arrayOf("key", "value"), "key GLOB ?",
            arrayOf("$CLASSIC_SHARED_DATA_KEY_PREFIX*"), null, null, null
        ).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) }
        }
    }

    override suspend fun saveSharedData(values: Map<String, String?>) {
        if (values.isEmpty()) return
        values.keys.forEach(::requireValidCompatSharedDataKey)
        // Nothing the screens observe changes.
        mutate(refresh = emptySet()) { db ->
            values.forEach { (key, value) ->
                if (value == null) db.delete("compat_metadata", "key=?", arrayOf(key)) else db.putMetadata(key, value)
            }
        }
    }

    override suspend fun loadTabViews(profile: String): List<ClassicSharedTabView> = read { db ->
        db.query(
            "compat_tab_view", arrayOf("tab_key", "ordinal", "added_at"),
            // Only views of tabs that exist, as on iOS and desktop (plan B6).
            "profile=? AND EXISTS(SELECT 1 FROM compat_tab WHERE compat_tab.tab_key=compat_tab_view.tab_key)", arrayOf(profile),
            null, null, "ordinal ASC"
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(ClassicSharedTabView(cursor.getString(0), profile, cursor.getInt(1), cursor.getLong(2))) }
        }
    }

    override suspend fun replaceTabViews(profile: String, views: List<ClassicSharedTabView>) {
        // Plan B6: the screens observe the marks ([tabViews]).
        mutate(refresh = setOf(ClassicObservableState.TAB_VIEWS)) { db ->
            db.delete("compat_tab_view", "profile=?", arrayOf(profile))
            views.filter { it.profile == profile }.distinctBy { it.tabKey }.forEach { view ->
                // A tab that does not exist has no view (the foreign key would refuse it).
                db.execSQL(
                    "INSERT INTO compat_tab_view(tab_key, profile, ordinal, added_at) " +
                        "SELECT ?, ?, ?, ? WHERE EXISTS(SELECT 1 FROM compat_tab WHERE tab_key=?)",
                    arrayOf<Any?>(view.tabKey, profile, view.ordinal, view.addedAtEpochMillis, view.tabKey)
                )
            }
        }
    }

    override suspend fun loadPreference(key: String): String? = read { db ->
        watchSlotOnTable(key)?.let { slot -> return@read ClassicWatchResultRows.read(db.unrecorded(), slot) }
        db.query(
            "compat_preference",
            arrayOf("value_json"),
            "key=?",
            arrayOf(key),
            null,
            null,
            null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }

    override suspend fun savePreference(key: String, value: String) = mutate(
        // Tabs change only when the cache-size setting trims snapshots.
        refresh = if (key in THREAD_CACHE_LIMIT_KEYS) {
            setOf(ClassicObservableState.PREFERENCES, ClassicObservableState.TABS)
        } else {
            setOf(ClassicObservableState.PREFERENCES)
        }
    ) { db ->
        requireValidCompatPreference(key, value)
        db.writePreference(key, value)
        if (key in THREAD_CACHE_LIMIT_KEYS) db.enforceThreadSnapshotQuota()
        if (isTransientPreferenceKey(key)) db.trimTransientPreferences()
        Unit
    }

    override suspend fun savePreferencesIfUnchanged(expected: Map<String, String?>, values: Map<String, String?>): Boolean {
        values.forEach { (key, value) -> if (value != null) requireValidCompatPreference(key, value) }
        require(values.keys.none { it in THREAD_CACHE_LIMIT_KEYS || isTransientPreferenceKey(it) }) {
            "A conditional write is for plain preferences"
        }
        var wrote = false
        mutate(refresh = setOf(ClassicObservableState.PREFERENCES)) { db ->
            if (expected.all { (key, value) -> db.readPreferenceValue(key).orEmpty() == value.orEmpty() }) {
                values.forEach { (key, value) -> db.writePreference(key, value) }
                wrote = true
            }
        }
        return wrote
    }

    override suspend fun removePreferencesIfUnchanged(expected: Map<String, String>): Set<String> {
        if (expected.isEmpty()) return emptySet()
        val removed = HashSet<String>()
        mutate(refresh = setOf(ClassicObservableState.PREFERENCES)) { db ->
            expected.forEach { (key, value) ->
                if (db.readPreferenceValue(key) == value) {
                    db.writePreference(key, null)
                    removed += key
                }
            }
        }
        return removed
    }

    override suspend fun removeUnreferencedMarkers(tabKeys: Set<String>, boardKeys: Set<String>): Set<String> {
        if (tabKeys.isEmpty() && boardKeys.isEmpty()) return emptySet()
        val removed = HashSet<String>()
        mutate(refresh = setOf(ClassicObservableState.PREFERENCES)) { db ->
            // What references them now, read in the transaction that removes: a tab that moved to the history, or came
            // back, between the screen's look and this removal keeps its marks.
            val referencedTabs = classicReferencedOwnPostTabKeys(
                db.readTabs() + db.readClosedBatches().flatMap { batch -> batch.tabs.map(ClosedCompatTab::tab) },
                db.readHistory(limit = null),
                pendingClose = null
            )
            val referencedBoards = db.readBoards().mapTo(HashSet(), ClassicBoard::key)
            val keys = HashMap<String, String>()
            db.query(
                "compat_preference", arrayOf("key"), "key LIKE ? OR key LIKE ?",
                arrayOf("$CLASSIC_OWN_POST_PREFERENCE_PREFIX%", "$CLASSIC_CATALOG_LAST_FETCH_COUNT_PREFERENCE_PREFIX%"),
                null, null, null
            ).use { cursor -> while (cursor.moveToNext()) keys[cursor.getString(0)] = "" }
            classicDroppedReferencePreferenceDeletions(keys, tabKeys - referencedTabs, boardKeys - referencedBoards).keys.forEach { key ->
                db.writePreference(key, null)
                removed += key
            }
        }
        return removed
    }

    override suspend fun savePreferences(values: Map<String, String?>) {
        if (values.isEmpty()) return
        val touchesCacheSize = THREAD_CACHE_LIMIT_KEYS.any { it in values }
        mutate(
            refresh = if (touchesCacheSize) {
                setOf(ClassicObservableState.PREFERENCES, ClassicObservableState.TABS)
            } else {
                setOf(ClassicObservableState.PREFERENCES)
            }
        ) { db ->
            values.forEach { (key, value) -> if (value != null) requireValidCompatPreference(key, value) }
            values.forEach { (key, value) -> db.writePreference(key, value) }
            if (touchesCacheSize) db.enforceThreadSnapshotQuota()
            if (values.keys.any(::isTransientPreferenceKey)) db.trimTransientPreferences()
        }
    }

    override suspend fun loadImagePhashes(keys: Collection<String>): Map<String, String> {
        if (keys.isEmpty()) return emptyMap()
        var newestRowId = 0L
        val hits = read { db ->
            newestRowId = db.longForQuery("SELECT COALESCE(MAX(rowid),0) FROM compat_metadata", null)
            db.readImagePhashRows(keys.distinct())
        }
        // Hits are re-inserted to mark them recently used (rowid order is the
        // LRU order). Re-inserting every hit rewrote each row under
        // secure_delete on every catalog load; only rows old enough to be near
        // the trimmed end are refreshed, in one statement per chunk.
        val stale = hits.filter { it.rowId <= newestRowId - IMAGE_PHASH_TOUCH_WINDOW_ROWS }.map { it.key }
        if (stale.isNotEmpty()) {
            try {
                mutate(refresh = emptySet()) { db -> db.touchImagePhashes(stale) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.e("AndroidCompatibilityStore", "Failed to refresh cached image hashes", failure)
            }
        }
        return hits.associate { it.key to it.value }
    }

    override suspend fun saveImagePhashes(entries: Map<String, String>) {
        val valid = entries.filter { (key, value) -> isCompatImagePhashCacheKey(key) && isValidCompatImagePhash(value) }
        if (valid.isEmpty()) return
        mutate(refresh = emptySet()) { db ->
            valid.forEach { (key, value) -> db.putImagePhash(key, value) }
            db.trimImagePhashes()
        }
    }

    override suspend fun exportSettingsBackup(): String = read { db -> encodeCompatSettingsBackup(db.readSettingsBackupData().withoutUnrestorableRows().first) }

    override suspend fun exportSettingsBackupPart(part: com.valoser.futacha.shared.classic.SettingsBackupPart): com.valoser.futacha.shared.classic.SettingsBackupFile =
        read { db -> com.valoser.futacha.shared.classic.encodeSettingsBackupPart(db.readSettingsBackupData(), part) }

    /** Everything a settings backup can hold, read in the caller's transaction and not yet encoded or size-checked. */
    private fun ClassicSql.readSettingsBackupData(): ClassicSettingsBackup {
        val db = this
        val boards = db.readBoards()
        val boardKeys = boards.mapTo(mutableSetOf()) { it.key }
        val tabs = db.readTabs()
        val tabKeys = tabs.mapTo(mutableSetOf()) { it.key }
        val catalogPreferences = boards.map { board -> db.readCatalogPreference(board.key) }
        val toolbars = ClassicToolbarSurface.entries.mapNotNull { surface ->
            val items = db.readToolbarItems(surface)
            items.takeIf { it.isNotEmpty() }?.let { persisted ->
                ClassicToolbarBackup(
                    surface = surface.name,
                    items = persisted.map { item ->
                        ClassicToolbarBackupItem(item.key, item.position, item.active, item.hidden)
                    }
                )
            }
        }
        return ClassicSettingsBackup(
                exportedAtEpochMillis = currentTimeMillis(),
                boards = boards,
                tabs = tabs.filter { it.boardKey in boardKeys },
                tabViews = com.valoser.futacha.shared.classic.classicBackupTabViews(
                    db.readAllTabViews(),
                    tabs.filter { it.boardKey in boardKeys }
                ),
                history = db.readHistory().filter { it.boardKey in boardKeys },
                catalogPreferences = catalogPreferences,
                preferences = com.valoser.futacha.shared.classic.classicBackupExportPreferences(
                    db.readPreferences(totalLimit = MAX_COMPAT_PREFERENCES)
                ),
                ngRules = db.readNgRules().filter { rule ->
                    com.valoser.futacha.shared.classic.isCompatNgScopeValid(
                        rule.kind,
                        rule.scopeKey,
                        boardKeys,
                        tabKeys
                    )
                },
                workspace = db.readWorkspace(),
                toolbars = toolbars
            )
    }

    override suspend fun importSettingsBackup(
        payload: String,
        restoreUserSettings: Boolean,
        restoreNgRules: Boolean
    ): ClassicSettingsBackupImportReport {
        val backup = decodeCompatSettingsBackup(payload)
        validateCompatSettingsBackup(backup)
        val cleanup = mutateThenCleanup { db ->
            // Before any write: every row holds together with the boards it will be stored under (the file's boards
            // replace the stored ones of the same key).
            com.valoser.futacha.shared.classic.requireRestorableRows(
                backup,
                (db.readBoards().associate { it.key to it.canonicalUrl } + backup.boards.associate { it.key to it.canonicalUrl })::get,
            )
            val existingBoardKeys = db.readBoards().mapTo(mutableSetOf()) { it.key }
            var restoredToolbars = 0
            val importedBoards = if (restoreUserSettings) {
                backup.boards.forEach { board ->
                    require(storeCanonicalBoardUrlOf(board.originalUrl) == board.canonicalUrl) {
                        "バックアップの板URLが不正です"
                    }
                    db.upsertBoard(board)
                }
                backup.boards.size
            } else 0
            val validBoardKeys = db.readBoards().mapTo(mutableSetOf()) { it.key }
            val restoredTabKeys = if (restoreUserSettings) {
                backup.tabs.filter { it.boardKey in validBoardKeys }.also { tabs ->
                    tabs.forEach { tab -> db.upsertTab(tab) }
                }.map { it.key }
            } else emptyList()
            if (restoreUserSettings && backup.tabViews.isNotEmpty()) {
                // Before the trim below, which takes the tabs only ふたったー風 lists first (plan B10).
                val merged = com.valoser.futacha.shared.classic.classicMergedBackupTabViews(
                    db.readAllTabViews(),
                    backup.tabViews,
                    db.readTabs().mapTo(mutableSetOf()) { it.key }
                )
                db.replaceAllTabViews(merged.mapTo(mutableSetOf()) { it.profile }, merged)
            }
            val restoredHistoryUrls = if (restoreUserSettings) {
                backup.history.filter { it.boardKey in validBoardKeys }.also { entries ->
                    // Each restored row alone is excepted from the last clear; the clear's time stays for every other row.
                    entries.forEach { entry ->
                        db.keepHistoryRowFromClear(entry.canonicalUrl)
                        db.upsertHistory(entry)
                    }
                    if (entries.isNotEmpty()) db.trimHistoryTombstones()
                }.map { it.canonicalUrl }
            } else emptyList()
            val importedPreferences = if (restoreUserSettings) {
                backup.preferences.forEach { (key, value) ->
                    if (key == com.valoser.futacha.shared.classic.CLASSIC_WATCH_WORDS_PREFERENCE_KEY &&
                        com.valoser.futacha.shared.classic.CLASSIC_WATCH_RULES_KEY !in backup.preferences) {
                        db.delete("compat_preference", "key = ?", arrayOf(com.valoser.futacha.shared.classic.CLASSIC_WATCH_RULES_KEY))
                    }
                    require(key.startsWith("compat.")) { "バックアップの設定キーが不正です" }
                    db.writePreference(key, value)
                }
                backup.catalogPreferences.filter { it.boardKey in validBoardKeys }.forEach { preference ->
                    db.upsertCatalogPreference(preference)
                }
                // Only the toolbars written are counted (one of another version that does not fit was counted too).
                restoredToolbars = backup.toolbars.count { toolbar ->
                    val surface = runCatching { ClassicToolbarSurface.valueOf(toolbar.surface) }.getOrNull()
                        ?: return@count false
                    val items = toolbar.items.map { item ->
                        ClassicToolbarItem(item.key, item.position, item.active, item.hidden)
                    }
                    validateCompatToolbar(surface, items).also { fits -> if (fits) db.replaceToolbar(surface, items) }
                }
                // Watch/NG-only restores carry no workspace and must keep
                // the open tabs and selector state as they are.
                backup.workspace?.let { workspace ->
                    db.updateWorkspace(
                        workspace.copy(
                            activeTabKey = workspace.activeTabKey?.takeIf { key -> db.readTab(key) != null },
                            catalogHostBoardKey = workspace.catalogHostBoardKey?.takeIf { key -> key in validBoardKeys }
                        )
                    )
                }
                backup.preferences.size
            } else 0
            // Apply the normal tab/history limits now (after the workspace so
            // its active tab is protected); otherwise the next tab open drops
            // up to 110 restored tabs at once.
            if (restoreUserSettings && restoredTabKeys.isNotEmpty()) {
                // The saved limit is not restored: raise it once so the tabs just restored are not closed (plan 1-7, audit M1).
                com.valoser.futacha.shared.classic.classicTabLimitAfterRestore(db.readPreferences(), db.readTabs())?.let { limit ->
                    db.insertWithOnConflict(
                        "compat_preference",
                        null,
                        ContentValues().apply {
                            put("key", com.valoser.futacha.shared.classic.CLASSIC_SHARED_TAB_LIMIT_KEY)
                            put("value_json", limit.toString())
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
            if (restoreUserSettings && restoredTabKeys.isNotEmpty()) {
                // Every tab is kept, or nothing is restored: the restored tabs past what the store keeps were closed at
                // once (the oldest first, restored or not) and the restore said how many were left. A restore that brings
                // no tab leaves the device's own trim as it is.
                val closing = db.planTabTrim()
                if (closing.isNotEmpty()) throw ClassicRestoreRefusedException(
                    "復元するとタブが上限を超え、${closing.size}件が閉じるため、復元しませんでした。" +
                        "この端末のタブを閉じてから、もう一度復元してください"
                )
            }
            val trimmedAttachments = if (restoreUserSettings) {
                db.trimTabs().also { db.trimHistory() }
            } else emptySet()
            // Report the restored records still kept after those limits (P4-4).
            val keptTabs = if (restoreUserSettings) com.valoser.futacha.shared.classic.countCompatRestoredKept(
                restoredTabKeys,
                db.readTabs().mapTo(mutableSetOf()) { it.key }
            ) else 0
            val keptHistory = if (restoreUserSettings) com.valoser.futacha.shared.classic.countCompatRestoredKept(
                restoredHistoryUrls,
                db.readHistory().mapTo(mutableSetOf()) { it.canonicalUrl }
            ) else 0
            val importedNgRules = if (restoreNgRules) {
                // The threads the file's rules name, of boards that are here: their rules wait for the thread to be opened.
                val tabKeys = db.readTabs().mapTo(mutableSetOf()) { it.key } +
                    com.valoser.futacha.shared.classic.classicNgRuleThreadTabKeys(backup.ngRuleThreads, validBoardKeys)
                backup.ngRules.filter { rule ->
                    if (!com.valoser.futacha.shared.classic.isCompatNgScopeValid(
                            rule.kind,
                            rule.scopeKey,
                            validBoardKeys,
                            tabKeys
                        )
                    ) return@filter false
                    db.insertWithOnConflict(
                        "compat_ng_rule",
                        null,
                        ContentValues().apply {
                            put("rule_id", rule.id)
                            put("kind", rule.kind.name)
                            put("scope_key", rule.scopeKey)
                            put("normalized_value", rule.normalizedValue)
                            put("payload_json", rule.classicPayloadJson())
                            put("created_at", rule.createdAtEpochMillis)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    ) > 0
                }.map { it.id }.let { restoredIds ->
                    // Every rule here and in the file is kept, or nothing is restored: past the limit the oldest rules
                    // of this device were deleted in silence (or the file's own, by their times).
                    val over = db.readableNgRuleCount() - MAX_COMPAT_NG_RULES
                    if (over > 0) throw ClassicRestoreRefusedException(
                        "復元するとNGが上限の${MAX_COMPAT_NG_RULES}件を${over}件超えるため、復元しませんでした。" +
                            "この端末のNGを減らしてから、もう一度復元してください"
                    )
                    // Only rows of a kind this version cannot read are left to go here (they would take the room).
                    db.trimNgRules()
                    db.countStoredNgRules(restoredIds)
                }
            } else 0
            AttachmentCleanupMutation(
                value = ClassicSettingsBackupImportReport(
                    boardsImported = importedBoards,
                    tabsImported = keptTabs,
                    historyImported = keptHistory,
                    preferencesImported = importedPreferences,
                    ngRulesImported = importedNgRules,
                    toolbarsImported = restoredToolbars,
                    leftOut = ClassicRestoreLeftOut(
                        tabs = if (restoreUserSettings) backup.tabs.size - keptTabs else 0,
                        history = if (restoreUserSettings) backup.history.size - keptHistory else 0,
                        boardSettings = if (restoreUserSettings) {
                            backup.catalogPreferences.count { it.boardKey !in validBoardKeys }
                        } else 0,
                        ngRules = if (restoreNgRules) backup.ngRules.size - importedNgRules else 0,
                        toolbars = if (restoreUserSettings) backup.toolbars.size - restoredToolbars else 0,
                    ),
                ),
                candidates = trimmedAttachments,
                retained = db.readRetainedAttachmentLocators()
            )
        }
        return cleanup.value
    }

    override suspend fun archiveReportTicket(): ArchiveReportTicket? = read { db -> db.currentArchiveReportTicket() }

    override suspend fun archiveReportTicketCurrent(ticket: ArchiveReportTicket): Boolean = read { db ->
        db.currentArchiveReportTicket()?.generation == ticket.generation
    }

    override suspend fun enqueueArchiveReport(
        rawThreadUrl: String,
        nowEpochMillis: Long,
        ticket: ArchiveReportTicket,
    ): ArchiveReportEnqueueResult {
        val normalized = normalizeArchiveReportThreadUrl(rawThreadUrl)
            ?: return ArchiveReportEnqueueResult(inserted = false, sendableCount = 0)
        return mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
            // The switch is checked in the transaction that notes: turned off (or off and on, or the reports erased)
            // after the view began, nothing of that view goes in.
            if (db.currentArchiveReportTicket()?.generation != ticket.generation) {
                return@mutate ArchiveReportEnqueueResult(inserted = false, sendableCount = 0)
            }
            // One delete of the expired finalized rows (audit 59): it already covers this thread's own row, which the
            // second, per-thread delete removed again for nothing.
            db.delete(
                "archive_report_outbox",
                "state IN ('accepted','abandoned') AND expires_at IS NOT NULL AND expires_at<=?",
                arrayOf(nowEpochMillis.toString())
            )
            // A thread already queued inserts nothing, so it must not make room first (audit 55: at the cap it
            // deleted another unsent row and then added nothing).
            val alreadyQueued = db.query(
                "archive_report_outbox", arrayOf("thread_id"), "thread_id=?", arrayOf(normalized.threadId),
                null, null, null, "1"
            ).use { it.moveToFirst() }
            val droppedForCapacity = if (!alreadyQueued && db.archiveReportRowCount() >= ARCHIVE_REPORT_MAX_ROWS) {
                !db.makeArchiveReportCapacity()
            } else false
            val inserted = if (alreadyQueued || droppedForCapacity) {
                false
            } else {
                db.insertWithOnConflict(
                    "archive_report_outbox",
                    null,
                    ContentValues().apply {
                        put("thread_id", normalized.threadId)
                        put("thread_url", normalized.url)
                        put("state", "pending")
                        put("first_seen_at", nowEpochMillis)
                        put(
                            "next_attempt_at",
                            saturatingEpochAdd(
                                nowEpochMillis,
                                com.valoser.futacha.shared.classic.ARCHIVE_REPORT_SEND_DELAY_MILLIS
                            )
                        )
                        put("attempt_count", 0)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                ) != -1L
            }
            ArchiveReportEnqueueResult(
                inserted = inserted,
                sendableCount = db.archiveReportSendableCount(),
                droppedForCapacity = droppedForCapacity,
                dueCount = db.archiveReportDueCount(nowEpochMillis)
            )
        }
    }

    override suspend fun maintainArchiveReportOutbox(nowEpochMillis: Long): Int = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        db.maintainArchiveReportOutbox(nowEpochMillis)
    }

    @IgnorableReturnValue // the count is for reports; a failure throws
    override suspend fun recoverStaleArchiveReports(nowEpochMillis: Long): Int = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        val staleBefore = archiveReportStaleCutoffEpochMillis(nowEpochMillis)
        db.update(
            "archive_report_outbox",
            ContentValues().apply {
                put("state", "retry")
                put("next_attempt_at", nowEpochMillis)
                putNull("sending_started_at")
                put("last_error", "stale_sending")
            },
            // A sending row without its start time (written by an older build or a restore) counts from when it was
            // due, as archiveReportNextAttemptAt already does (audit 60): it was never taken back and woke the retry
            // work again and again.
            // CAST: an expression has no type of its own, and SQLite puts every number before every text (arguments are
            // bound as text). Without it the compare was always true, and each batch still being sent was taken back.
            "state='sending' AND COALESCE(sending_started_at,next_attempt_at)<=CAST(? AS INTEGER)",
            arrayOf(staleBefore.toString())
        )
    }

    override suspend fun claimArchiveReportBatch(
        nowEpochMillis: Long,
        newRequestId: String
    ): ArchiveReportOutboxBatch? = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        // Nothing is claimed while the switch is off.
        if (db.currentArchiveReportTicket() == null) return@mutate null
        val retainedRequestId = db.query(
            "archive_report_outbox",
            arrayOf("batch_request_id"),
            "state='retry' AND batch_request_id IS NOT NULL AND next_attempt_at<=?",
            arrayOf(nowEpochMillis.toString()),
            null,
            null,
            "next_attempt_at ASC, thread_id ASC",
            "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

        val rows = if (retainedRequestId != null) {
            db.readArchiveReportRows(
                "state='retry' AND batch_request_id=?",
                arrayOf(retainedRequestId)
            ).takeIf { group -> group.isNotEmpty() && group.all { it.nextAttemptAt <= nowEpochMillis } }
                ?: return@mutate null
        } else {
            db.readArchiveReportRows(
                "state IN ('pending','retry') AND batch_request_id IS NULL AND next_attempt_at<=?",
                arrayOf(nowEpochMillis.toString()),
                limit = com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAX_BATCH_SIZE.toString()
            )
        }
        if (rows.isEmpty()) return@mutate null
        val retainedPayload = retainedRequestId?.let { id ->
            buildArchiveReportPayload(id, rows.map(ArchiveReportDbRow::normalized))
        }
        val expectedHash = rows.mapNotNull(ArchiveReportDbRow::batchPayloadHash).distinct().singleOrNull()
        val payload = retainedPayload?.takeIf {
            it.threadIds.size == rows.size && expectedHash != null && it.sha256 == expectedHash
        } ?: buildArchiveReportPayload(newRequestId, rows.map(ArchiveReportDbRow::normalized))
            ?: return@mutate null
        val selectedRows = rows.filter { it.threadId in payload.threadIds }
        val updated = db.updateArchiveReportRows(
            payload.threadIds,
            ContentValues().apply {
                put("state", "sending")
                put("batch_request_id", payload.requestId)
                put("batch_payload_hash", payload.sha256)
                put("sending_started_at", nowEpochMillis)
                putNull("last_error")
            },
            additionalWhere = "state IN ('pending','retry')"
        )
        if (updated != payload.threadIds.size) return@mutate null
        ArchiveReportOutboxBatch(payload, selectedRows.maxOfOrNull(ArchiveReportDbRow::attemptCount) ?: 0)
    }

    override suspend fun reassignSendingArchiveReportBatch(
        oldRequestId: String,
        payload: ArchiveReportPayload,
        nowEpochMillis: Long
    ): Boolean = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        if (payload.bytes.size > com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAX_BODY_BYTES ||
            buildArchiveReportPayload(payload.requestId, payload.threadIds.zip(payload.urls).map {
                com.valoser.futacha.shared.classic.NormalizedArchiveThread(it.first, it.second)
            })?.sha256 != payload.sha256
        ) return@mutate false
        db.updateArchiveReportRows(
            payload.threadIds,
            ContentValues().apply {
                put("batch_request_id", payload.requestId)
                put("batch_payload_hash", payload.sha256)
                put("sending_started_at", nowEpochMillis)
            },
            additionalWhere = "state='sending' AND batch_request_id=?",
            additionalArgs = arrayOf(oldRequestId)
        ) == payload.threadIds.size
    }

    override suspend fun splitSendingArchiveReportBatch(
        oldRequestId: String,
        first: ArchiveReportPayload,
        second: ArchiveReportPayload,
        nowEpochMillis: Long
    ): Boolean = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        if (first.requestId == second.requestId ||
            first.threadIds.toSet().intersect(second.threadIds.toSet()).isNotEmpty() ||
            !first.isValidArchiveReportPayload() || !second.isValidArchiveReportPayload()
        ) return@mutate false
        val sourceRows = db.readArchiveReportRows(
            "state='sending' AND batch_request_id=?",
            arrayOf(oldRequestId)
        )
        val sourceIds = sourceRows.mapTo(linkedSetOf(), ArchiveReportDbRow::threadId)
        if (sourceIds != (first.threadIds + second.threadIds).toSet()) return@mutate false
        val firstUpdated = db.updateArchiveReportRows(
            first.threadIds,
            ContentValues().apply {
                put("batch_request_id", first.requestId)
                put("batch_payload_hash", first.sha256)
                put("sending_started_at", nowEpochMillis)
                putNull("last_error")
            },
            additionalWhere = "state='sending' AND batch_request_id=?",
            additionalArgs = arrayOf(oldRequestId)
        )
        check(firstUpdated == first.threadIds.size) { "Archive report split first-half update failed" }
        val secondUpdated = db.updateArchiveReportRows(
            second.threadIds,
            ContentValues().apply {
                put("batch_request_id", second.requestId)
                put("batch_payload_hash", second.sha256)
                put("sending_started_at", nowEpochMillis)
                putNull("last_error")
            },
            additionalWhere = "state='sending' AND batch_request_id=?",
            additionalArgs = arrayOf(oldRequestId)
        )
        check(secondUpdated == second.threadIds.size) { "Archive report split second-half update failed" }
        true
    }

    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    override suspend fun markArchiveReportAccepted(requestId: String, nowEpochMillis: Long): Int = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        db.update(
            "archive_report_outbox",
            ContentValues().apply {
                put("state", "accepted")
                put("accepted_at", nowEpochMillis)
                put("expires_at", saturatingEpochAdd(nowEpochMillis, ARCHIVE_REPORT_RETENTION_MILLIS))
                putNull("batch_request_id")
                putNull("batch_payload_hash")
                putNull("sending_started_at")
                putNull("last_error")
            },
            "state='sending' AND batch_request_id=?",
            arrayOf(requestId)
        )
    }

    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    override suspend fun releaseArchiveReportBatch(requestId: String, nowEpochMillis: Long): Int = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        db.update(
            "archive_report_outbox",
            ContentValues().apply {
                put("state", "retry")
                put("next_attempt_at", nowEpochMillis)
                putNull("sending_started_at")
                put("last_error", "switched_off")
            },
            "state='sending' AND batch_request_id=?",
            arrayOf(requestId)
        )
    }

    override suspend fun markArchiveReportRetry(
        requestId: String,
        nextAttemptAt: Long,
        errorCode: String
    ): Int = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        db.update(
            "archive_report_outbox",
            ContentValues().apply {
                put("state", "retry")
                put("next_attempt_at", nextAttemptAt)
                putNull("sending_started_at")
                put("last_error", errorCode.cutText(256))
            },
            "state='sending' AND batch_request_id=?",
            arrayOf(requestId)
        ).also { updated ->
            if (updated > 0) {
                // ContentValues cannot express arithmetic; apply it with bound arguments.
                db.execSQL(
                    "UPDATE archive_report_outbox SET attempt_count=CASE " +
                        "WHEN attempt_count<0 THEN 1 WHEN attempt_count>=2147483647 THEN 2147483647 " +
                        "ELSE attempt_count+1 END WHERE state='retry' AND batch_request_id=? AND next_attempt_at=?",
                    arrayOf<Any>(requestId, nextAttemptAt)
                )
            }
        }
    }

    override suspend fun markArchiveReportBatchForSplit(requestId: String, nowEpochMillis: Long): Int = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        db.update(
            "archive_report_outbox",
            ContentValues().apply {
                put("state", "retry")
                put("next_attempt_at", nowEpochMillis)
                putNull("batch_request_id")
                putNull("batch_payload_hash")
                putNull("sending_started_at")
                put("last_error", "batch_split")
            },
            "state='sending' AND batch_request_id=?",
            arrayOf(requestId)
        )
    }

    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    override suspend fun markArchiveReportAbandoned(
        requestId: String,
        nowEpochMillis: Long,
        errorCode: String
    ): Int = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        db.update(
            "archive_report_outbox",
            ContentValues().apply {
                put("state", "abandoned")
                put("expires_at", saturatingEpochAdd(nowEpochMillis, ARCHIVE_REPORT_RETENTION_MILLIS))
                putNull("batch_request_id")
                putNull("batch_payload_hash")
                putNull("sending_started_at")
                put("last_error", errorCode.cutText(256))
            },
            "state='sending' AND batch_request_id=?",
            arrayOf(requestId)
        )
    }

    override suspend fun archiveReportOutboxStats(): ArchiveReportOutboxStats = read { db ->
        ArchiveReportOutboxStats(
            total = db.archiveReportRowCount(),
            pendingOrRetry = db.query(
                "archive_report_outbox", arrayOf("COUNT(*)"), "state IN ('pending','retry')",
                null, null, null, null
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        )
    }

    override suspend fun archiveReportNextAttemptAt(): Long? = read { db ->
        val readyAt = db.rawQuery(
            "SELECT MIN(next_attempt_at) FROM archive_report_outbox " +
                "WHERE state IN ('pending','retry')",
            null
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
        val sendingStartedAt = db.rawQuery(
            "SELECT MIN(COALESCE(sending_started_at,next_attempt_at)) " +
                "FROM archive_report_outbox WHERE state='sending'",
            null
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
        listOfNotNull(
            readyAt,
            sendingStartedAt?.let { saturatingEpochAdd(it, ARCHIVE_REPORT_SENDING_STALE_MILLIS) }
        ).minOrNull()
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @IgnorableReturnValue
    override suspend fun clearArchiveReportOutbox(): Int = mutate(refresh = NO_COMPAT_OBSERVABLE_STATES) { db ->
        // A view or a run begun before the erase can no longer note or send.
        db.bumpArchiveReportGeneration()
        db.delete("archive_report_outbox", null, null)
    }

    override suspend fun loadToolbar(surface: ClassicToolbarSurface): List<ClassicToolbarItem> = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        val persisted = db.query(
            "compat_toolbar",
            arrayOf("command_key", "position", "active"),
            "surface=?",
            arrayOf(surface.name),
            null,
            null,
            "position ASC"
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(classicToolbarItemFromColumn(cursor.getString(0), cursor.getInt(1), cursor.getInt(2)))
                }
            }
        }
        val reconciled = reconcileCompatToolbar(surface, persisted)
        if (reconciled != persisted) db.replaceToolbar(surface, reconciled)
        reconciled
    }

    override suspend fun saveToolbar(surface: ClassicToolbarSurface, items: List<ClassicToolbarItem>) = mutate(
        refresh = NO_COMPAT_OBSERVABLE_STATES
    ) { db ->
        require(validateCompatToolbar(surface, items)) { "Invalid compatibility toolbar" }
        db.replaceToolbar(surface, items)
        Unit
    }

    override suspend fun upsertNgRule(rule: ClassicNgRule): Boolean = mutate(
        refresh = setOf(ClassicObservableState.NG_RULES)
    ) { db -> writeNgRule(db, rule) }

    override suspend fun replaceNgRule(previousRuleId: String, rule: ClassicNgRule): Boolean = mutate(
        refresh = setOf(ClassicObservableState.NG_RULES)
    ) { db -> writeNgRule(db, rule, previousRuleId) }

    override suspend fun fillTrimmedHashes(ruleId: String, trimmedHashes: List<String>) = mutate(
        refresh = setOf(ClassicObservableState.NG_RULES)
    ) { db ->
        val stored = db.readNgRules().firstOrNull { it.id == ruleId }
        if (stored != null && stored.trimmedHashes.isEmpty() && trimmedHashes.isNotEmpty()) {
            val filled = stored.copy(trimmedHashes = trimmedHashes)
            if (isValidCompatNgRule(filled)) db.execSQL(
                "UPDATE compat_ng_rule SET payload_json=? WHERE rule_id=?", arrayOf<Any?>(filled.classicPayloadJson(), ruleId)
            )
        }
    }

    private fun writeNgRule(db: ClassicSql, rule: ClassicNgRule, previousRuleId: String? = null): Boolean {
        if (!isValidCompatNgRule(rule)) return false
        val boardKeys = db.readBoards().mapTo(mutableSetOf()) { it.key }
        val tabKeys = db.readTabs().mapTo(mutableSetOf()) { it.key }
        if (!isCompatNgScopeValid(rule.kind, rule.scopeKey, boardKeys, tabKeys)) {
            // A user can tap NG while a board/tab close or mode transition is still
            // committing. The rule is no longer applicable in that case; do not let
            // an expected stale UI callback crash the app.
            Logger.w(
                "AndroidCompatibilityStore",
                "Ignoring compatibility NG rule for a missing scope: kind=${rule.kind}"
            )
            return false
        }
        val alreadyExists = db.longForQuery(
            "SELECT EXISTS(SELECT 1 FROM compat_ng_rule WHERE rule_id=? LIMIT 1)",
            arrayOf(rule.id)
        ) != 0L
        if (previousRuleId != null) {
            val previousExists = db.longForQuery(
                "SELECT EXISTS(SELECT 1 FROM compat_ng_rule WHERE rule_id=? LIMIT 1)", arrayOf(previousRuleId)) != 0L
            if (!previousExists || (previousRuleId != rule.id && alreadyExists)) return false
        }
        if (
            previousRuleId == null && !alreadyExists &&
            db.longForQuery("SELECT COUNT(*) FROM compat_ng_rule", null) >= MAX_COMPAT_NG_RULES
        ) {
            return false
        }
        val inserted = db.insertWithOnConflict(
            "compat_ng_rule",
            null,
            ContentValues().apply {
                put("rule_id", rule.id)
                put("kind", rule.kind.name)
                put("scope_key", rule.scopeKey)
                put("normalized_value", rule.normalizedValue)
                put("payload_json", rule.classicPayloadJson())
                put("created_at", rule.createdAtEpochMillis)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        check(inserted != -1L) { "NG rule could not be written" }
        if (previousRuleId != null && previousRuleId != rule.id) {
            db.delete("compat_ng_rule", "rule_id=?", arrayOf(previousRuleId))
        }
        return true
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteNgRule(ruleId: String) = mutate(
        refresh = setOf(ClassicObservableState.NG_RULES)
    ) { db ->
        db.delete("compat_ng_rule", "rule_id=?", arrayOf(ruleId))
        Unit
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteNgRules(ruleIds: Collection<String>) = mutate(
        refresh = setOf(ClassicObservableState.NG_RULES)
    ) { db ->
        // SQLite limits bind arguments. Chunking keeps a 1,000+ item cleanup
        // in one transaction/Flow refresh instead of issuing one mutation per
        // row from the Compose dialog.
        ruleIds.filter(String::isNotBlank).distinct().chunked(900).forEach { chunk ->
            db.delete(
                "compat_ng_rule",
                "rule_id IN (${chunk.joinToString(",") { "?" }})",
                chunk.toTypedArray()
            )
        }
        Unit
    }

    private suspend fun <T> read(block: (ClassicSql) -> T): T = withContext(Dispatchers.IO) {
        if (closed) throw CancellationException("Compatibility store is closed")
        val database = database()
        mutex.withLock {
            // Do not let a late Flow collector or Compose callback reopen the
            // SQLiteOpenHelper after test/process teardown has begun.  Apart
            // from producing a closed-database exception, reopening here can
            // race the closing transaction and leave the caller waiting on the
            // same database mutex indefinitely.
            if (closed) throw CancellationException("Compatibility store is closed")
            decideWatchResults(database)
            block(compatSqlWrapperForTest(database.readSql()))
        }
    }

    /**
     * One write. [publishLocked] shows what the block decided (a patch of the lists the screens see) once the write
     * committed, under the lock, before any other write: never after the call returned.
     */
    private suspend fun <T> mutate(
        refresh: Set<ClassicObservableState> = ALL_COMPAT_OBSERVABLE_STATES,
        reconcileSharedTabs: Boolean = false,
        publishLocked: (T) -> Unit = {},
        block: (ClassicSql) -> T
    ): T = onTheWriter { transaction(refresh, block, reconcileSharedTabs, publishLocked) }

    /**
     * [mutate] whose attachments are cleaned once it has committed, even when the caller is cancelled meanwhile (a
     * cancelled `withContext` drops its result, and the cleanup after it never ran) (L93). [afterCommit] runs the
     * same way, after the cleanup.
     */
    @IgnorableReturnValue // most callers need only the commit and its clean-up, not the block's value
    private suspend fun <T> mutateThenCleanup(
        refresh: Set<ClassicObservableState> = ALL_COMPAT_OBSERVABLE_STATES,
        afterCommit: (AttachmentCleanupMutation<T>) -> Unit = {},
        reconcileSharedTabs: Boolean = false,
        block: (ClassicSql) -> AttachmentCleanupMutation<T>
    ): AttachmentCleanupMutation<T> = onTheWriter {
        val committed = transaction(refresh, block, reconcileSharedTabs)
        withContext(NonCancellable) {
            cleanupAttachments(committed)
            afterCommit(committed)
        }
        committed
    }

    /**
     * Test seam: wraps the [ClassicSql] each read and write runs on (a recorder, for instance). The identity in
     * production, where every statement goes straight to the opened database.
     */
    internal var compatSqlWrapperForTest: (ClassicSql) -> ClassicSql = { it }

    /**
     * Test seam (the statement log's (a) side, design part 2, 2-3): this store's file is opened by today's helper at
     * 14, as before 12-S1, instead of being taken to 15 and opened by Room. Read on the first read or write.
     */
    internal var openWithHelperForTest: Boolean = false

    /**
     * 12-S4 (design part 2, 5-2): whether this store keeps the patrol results in watch_result (true once room_import
     * has their mark) or as preference rows (at 14, or while their import failed). Decided under [mutex] by the first
     * read or write ([decideWatchResults]); null before.
     */
    @Volatile
    private var watchResultsOnTable: Boolean? = null

    /**
     * Tests: called at each point of the patrol results' import with its connection; throwing a CheckpointStop there
     * stops it as a killed process would.
     */
    internal var watchResultImportCheckpointForTest: (ClassicWatchResultRows.Point, ClassicSql) -> Unit = { _, _ -> }

    /**
     * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §0-5, §0-8): true once both board lists are in compat_board's rows (the
     * board import, design §5, on Room). Until then the boards' statements are today's (a file at 14, a store whose
     * import has not run or failed): no `compat_listed` condition, no AppState columns.
     */
    @Volatile
    internal var boardsOnTable: Boolean = false
        private set

    /** Tests of the steps before the import (design §9 4): the boards taken as on the table. */
    internal fun takeBoardsAsOnTableForTest() { boardsOnTable = true }

    /**
     * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 3-2): true once としあき(仮)'s history is on history_entry's rows (the
     * import's mark, design 5, on Room). Until then its statements are today's on compat_history. Decided under [mutex]
     * before anything reads or writes the history ([decideWatchResults], before initializeOnce's work).
     */
    @Volatile
    internal var historyOnTable: Boolean = false
        private set
    private var historyDecided = false

    /**
     * 12-S7 (design 6-1): a store tied to the statement log (CompatSqlLogForTest.attach) imports nothing - the log's two
     * modes would split (the helper's (a) never imports) - and its choice is today's sync. Production never sets it.
     */
    @Volatile
    internal var historyImportOffForTest: Boolean = false

    /** Whether this store's history is on the rows, as decided under its mutex (the import's mark). */
    internal suspend fun historyOnTableDecided(): Boolean = locked { _, _ -> historyOnTable }

    /** The rows the tab trim reads; past them it trims nothing ([planTabTrim]). Tests set a small number. */
    @Volatile
    private var tabTrimReadRows: Int = MAX_COMPAT_TAB_TRIM_READ_ROWS

    /** Tests: the tab trim's read limit, so a test reaches "more rows than the trim reads" with a few hundred rows. */
    internal fun setTabTrimReadRowsForTest(rows: Int) { tabTrimReadRows = rows }

    /** Tests of the steps before the import (design 9 4): the history taken as on the table. */
    internal fun takeHistoryAsOnTableForTest() { historyOnTable = true; historyDecided = true }

    /** Tests: [block] on the store's write connection under its mutex (the history rows' invariants, design 2-3). */
    internal suspend fun <T> withSqlForTest(block: (ClassicSql) -> T): T = locked { opened, _ -> block(opened.writeSql()) }

    /**
     * Tests: called before each read a decision of the route makes ([DecisionRead]); throwing there is that read failing.
     */
    @Volatile
    internal var decisionReadForTest: (DecisionRead) -> Unit = {}

    /** The reads that decide which rows this store uses (the import's marks, the boards shown once on the table). */
    internal enum class DecisionRead { HISTORY_MARK, BOARDS_MARK, BOARDS_LIST }

    /**
     * Decided once, and only after every read it needs went through: a read that fails leaves it undecided, so the next
     * use reads again (before 2026-12-15 the "decided" mark came first, and one failed read kept the store on the
     * other rows until the process ended).
     */
    private fun decideHistoryOnTable(opened: CompatOpenedDatabase) {
        if (historyDecided) return
        if (opened is CompatOpenedDatabase.OnRoom) {
            decisionReadForTest(DecisionRead.HISTORY_MARK)
            if (classicHistoryImportMark(opened.writeSql())) historyOnTable = true
        }
        historyDecided = true
    }

    private fun classicHistoryImportMark(sql: ClassicSql): Boolean = sql.longForQuery(
        "SELECT COUNT(*) FROM ${com.valoser.futacha.shared.state.room.MigrationStamp.IMPORT_TABLE} WHERE source = ?",
        arrayOf(ClassicHistoryRows.SOURCE),
    ) > 0

    /** Under [mutex]: imports the patrol results into watch_result on Room unless done (ClassicWatchResultRows). */
    private fun decideWatchResults(opened: CompatOpenedDatabase) {
        decideBoardsOnTable(opened)
        decideHistoryOnTable(opened)
        if (watchResultsOnTable != null) return
        if (opened !is CompatOpenedDatabase.OnRoom) {
            watchResultsOnTable = false
            return
        }
        val raw = opened.writeSql()
        val onTable = ClassicWatchResultRows.importIfDue(
            sql = raw,
            readPreferences = { onTable, totalLimit ->
                if (totalLimit == null) raw.readPreferences(watchOnTable = onTable) else raw.readPreferences(totalLimit, watchOnTable = onTable)
            },
            backupLimit = MAX_COMPAT_PREFERENCES,
            // Not the store's clock: the mark's time is not one of the store's own values (a test's counting clock
            // would move by one more tick on Room than on today's helper).
            nowMillis = System.currentTimeMillis(),
            checkpoint = { point, sql ->
                watchResultImportCheckpointForTest(point, sql)
                com.valoser.futacha.shared.state.room.compat.CompatDatabases.watchResultImportCheckpointForTest(point)
            },
        )
        if (!onTable) {
            com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus.setReset(
                com.valoser.futacha.shared.state.room.rowset.RowSetTables.SOURCE_WATCH_RESULT
            ) { resetWatchResultFailures() }
        }
        watchResultsOnTable = onTable
    }

    /** The settings' "もう一度試す" for the patrol results: the count back to 0 (the next start tries again). */
    private suspend fun resetWatchResultFailures(): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val opened = database() as? CompatOpenedDatabase.OnRoom ?: return@withContext false
        mutex.withLock { ClassicWatchResultRows.resetFailures(opened.writeSql()) }
        true
    }

    private fun watchSlotOnTable(key: String): Int? =
        if (watchResultsOnTable == true) ClassicWatchResultRows.slotOf(key) else null

    /** A preference write ([value] null deletes), the patrol results' slots to their rows once on the table. */
    private fun ClassicSql.writePreference(key: String, value: String?) {
        // Every change of the archive reports' switch makes the tickets taken before it stale (whatever writes it).
        if (key == ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY && readPreferenceValue(key) != value) bumpArchiveReportGeneration()
        val slot = watchSlotOnTable(key)
        when {
            slot != null && value == null -> ClassicWatchResultRows.delete(unrecorded(), slot)
            slot != null -> ClassicWatchResultRows.put(unrecorded(), slot, checkNotNull(value))
            value == null -> delete("compat_preference", "key=?", arrayOf(key))
            else -> insertWithOnConflict(
                "compat_preference",
                null,
                ContentValues().apply { put("key", key); put("value_json", value) },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
    }

    /** The file's opened database, taken on the first read or write (it waits for the opening sequence). */
    private suspend fun database(): CompatOpenedDatabase {
        lease?.let { return it.database }
        return leaseMutex.withLock {
            lease?.database ?: run {
                if (closed) throw CancellationException("Compatibility store is closed")
                val acquired = CompatDatabases.acquire(appContext, databaseName, openWithHelperForTest)
                if (closed) {
                    acquired.release()
                    throw CancellationException("Compatibility store is closed")
                }
                lease = acquired
                acquired.database
            }
        }
    }

    /** What [beforeCommitForTest] gets: the write's own connection, inside its transaction. */
    interface CommitHookDatabase {
        fun execSQL(sql: String)
    }

    /** Test seam: runs inside each write's transaction, after its changes and before the commit. */
    var beforeCommitForTest: ((CommitHookDatabase) -> Unit)? = null

    private suspend fun <T> transaction(
        refresh: Set<ClassicObservableState>,
        block: (ClassicSql) -> T,
        reconcileSharedTabs: Boolean = false,
        publishLocked: (T) -> Unit = {},
    ): T {
        var pendingCleanup = AttachmentCleanupMutation(Unit)
        var passCleanup = AttachmentCleanupMutation(Unit)
        if (closed) throw CancellationException("Compatibility store is closed")
        val opened = database()
        val committed = mutex.withLock {
            // Compose/test teardown can cancel the lifecycle while a UI
            // callback is still queued on its own scope. Treat a late write
            // as normal coroutine cancellation instead of throwing an
            // uncaught IllegalStateException from the worker thread.
            if (closed) throw CancellationException("Compatibility store is closed")
            decideWatchResults(opened)
            val raw = opened.writeSql()
            val db = compatSqlWrapperForTest(raw)
            val result: T
            val refreshed: RefreshedStates
            var refreshedAppBoards: List<BoardSummary>? = null
            var refreshedInitialized = false
            val boardsBefore = boardsState.value
            appBoardsWritten = false
            db.beginTransaction()
            try {
                val reconcileTabs = reconcileSharedTabs || refresh.containsAll(CORE_COMPAT_OBSERVABLE_STATES)
                val beforeTabs = if (reconcileTabs) db.readTabs() else emptyList()
                result = block(db)
                var effectiveRefresh = refresh
                if (reconcileTabs) {
                    val removed = com.valoser.futacha.shared.classic.classicRemovedTabKeys(beforeTabs, db.readTabs())
                    if (removed.isNotEmpty()) {
                        val attachmentCandidates = removed.mapNotNullTo(mutableSetOf()) { db.readDraft(it)?.attachmentUri }
                        removed.forEach { db.deleteTabAndRetainSnapshot(it, TabDraftFate.AlreadyGone) }
                        pendingCleanup = AttachmentCleanupMutation(Unit, attachmentCandidates, db.readRetainedAttachmentLocators())
                        val workspace = db.readWorkspace()
                        val remaining = db.readTabs()
                        db.updateWorkspace(workspace.copy(activeTabKey = workspace.activeTabKey?.takeIf { key -> remaining.any { it.key == key } } ?: remaining.firstOrNull()?.key))
                        effectiveRefresh = refresh + setOf(ClassicObservableState.TABS, ClassicObservableState.WORKSPACE)
                    }
                }
                beforeCommitForTest?.invoke(object : CommitHookDatabase { override fun execSQL(sql: String) = raw.execSQL(sql) })
                // Read inside the transaction (what is about to be committed) but published only once the commit
                // succeeded: a failed commit (a full disk) rolls the write back, and the screens must not show it
                // (L92). A failed read here fails the write instead of committing it behind the caller's error.
                refreshed = readStates(db, effectiveRefresh)
                if (boardsOnTable && (appBoardsWritten || ClassicObservableState.BOARDS in effectiveRefresh)) {
                    refreshedAppBoards = ClassicAppBoardRows.readAppBoards(db)
                    refreshedInitialized = ClassicAppBoardRows.appBoardsInitialized(db)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            publishStates(refreshed)
            refreshedAppBoards?.let { publishAppBoards(it, refreshedInitialized) }
            publishLocked(result)
            // 12-S6 (design §3-1 3, §3-2): the pass of the mode in use, after the person's write has committed, in its
            // own transaction, the Mutex still held. Only the side's own list starts it, as today's collectors.
            if (boardsOnTable) {
                val compatChanged = refreshed.boards != null && refreshed.boards != boardsBefore
                val side = boardSide
                val due = (side == SharedBoardSide.APP_STATE && appBoardsWritten) || (side == SharedBoardSide.COMPAT && compatChanged)
                if (due) runBoardPassLocked(opened, checkNotNull(side), rethrow = false)?.let { passCleanup = it }
            }
            result
        }
        withContext(NonCancellable) {
            cleanupAttachments(pendingCleanup)
            cleanupAttachments(passCleanup)
        }
        return committed
    }

    // ---- 12-S6 (docs/archive/v2-phase13-design-12-S6.md §5): the board import ----

    private var boardsDecided = false

    /**
     * Under [mutex], on the first use: the boards are on the table when room_import has their mark (design §0-5). Not
     * left to the import's caller: a store opened in a process that runs no import must not read the AppState-only rows
     * as boards of としあき(仮).
     */
    private fun decideBoardsOnTable(opened: CompatOpenedDatabase) {
        if (boardsDecided) return
        if (opened is CompatOpenedDatabase.OnRoom) {
            val sql = opened.writeSql()
            decisionReadForTest(DecisionRead.BOARDS_MARK)
            if (appBoardsImportMark(sql)) {
                decisionReadForTest(DecisionRead.BOARDS_LIST)
                val boards = ClassicAppBoardRows.readAppBoards(sql)
                val initialized = ClassicAppBoardRows.appBoardsInitialized(sql)
                boardsOnTable = true
                publishAppBoards(boards, initialized)
            }
        }
        boardsDecided = true
    }

    private fun appBoardsImportMark(sql: ClassicSql): Boolean = sql.longForQuery(
        "SELECT COUNT(*) FROM ${com.valoser.futacha.shared.state.room.MigrationStamp.IMPORT_TABLE} WHERE source = ?",
        arrayOf(com.valoser.futacha.shared.state.room.compat.AppBoardsSource.SOURCE),
    ) > 0

    private fun appBoardsImportFailures(sql: ClassicSql): Int = sql.rawQuery(
        "SELECT import_failures FROM row_set_meta WHERE source = ?", arrayOf(com.valoser.futacha.shared.state.room.compat.AppBoardsSource.SOURCE),
    ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** Whether the board import is done: null on today's helper (a file at 14: the boards stay as today). */
    internal suspend fun appBoardsImported(): Boolean? = locked { opened, _ ->
        if (opened is CompatOpenedDatabase.OnRoom) boardsOnTable else null
    }

    /**
     * Design §5 1-4 in ONE transaction under [mutex]: [rawBoardsJson] (null: no key) read by today's strict reader
     * (unreadable or over the limits fails the import), both lists written as rows with no sync computation, the two
     * lists made again from the table compared with what was read (order and every field), and room_import's mark (and
     * `app.boards.initialized` unless there was no key). A failure rolls it all back and is counted (row_set_meta);
     * after [APP_BOARDS_IMPORT_MAX_FAILURES] it is not tried by itself any more. The value itself is moved aside by the
     * caller after the commit (AppBoardsImporter).
     */
    internal suspend fun importAppBoards(
        rawBoardsJson: String?,
        nowMillis: Long = currentTimeMillis(),
        insideImport: () -> Unit = {},
    ): AppBoardsImportOutcome = locked { opened, _ ->
        if (opened !is CompatOpenedDatabase.OnRoom) return@locked AppBoardsImportOutcome.OnHelper
        val sql = opened.writeSql()
        if (boardsOnTable || appBoardsImportMark(sql)) {
            boardsOnTable = true
            return@locked AppBoardsImportOutcome.AlreadyImported
        }
        val failures = appBoardsImportFailures(sql)
        if (failures >= APP_BOARDS_IMPORT_MAX_FAILURES) return@locked AppBoardsImportOutcome.GaveUp(failures)
        val app: List<BoardSummary>
        try {
            sql.beginTransaction()
            try {
                app = if (rawBoardsJson == null) emptyList() else {
                    com.valoser.futacha.shared.state.decodeAppStateBoardsResult(rawBoardsJson, com.valoser.futacha.shared.state.APP_STATE_BOARDS_JSON).getOrThrow()
                }
                com.valoser.futacha.shared.state.checkedAppStateBoardsJson(app)
                val compat = sql.readBoards()
                ClassicAppBoardRows.writeAppBoards(sql, app, historyOnTable)
                sql.execSQL(
                    "INSERT INTO ${com.valoser.futacha.shared.state.room.MigrationStamp.IMPORT_TABLE}(source, imported_at, rows) VALUES(?, ?, ?)",
                    arrayOf<Any?>(com.valoser.futacha.shared.state.room.compat.AppBoardsSource.SOURCE, nowMillis, app.size),
                )
                if (rawBoardsJson != null) ClassicAppBoardRows.markAppBoardsInitialized(sql)
                sql.delete("row_set_meta", "source = ?", arrayOf(com.valoser.futacha.shared.state.room.compat.AppBoardsSource.SOURCE))
                insideImport()
                val appBack = ClassicAppBoardRows.readAppBoards(sql)
                val compatBack = ClassicAppBoardRows.readCompatBoards(sql)
                check(appBack == app) { "the AppState list read back differs (${appBack.size}/${app.size} boards)" }
                check(compatBack == compat) { "the compatibility list read back differs (${compatBack.size}/${compat.size} boards)" }
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
        } catch (stop: com.valoser.futacha.shared.state.room.history.CheckpointStop) {
            throw stop
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("AndroidCompatibilityStore", "The boards were not imported this time; they stay as today", failure)
            val counted = failures + 1
            runCatching {
                sql.insertWithOnConflict("row_set_meta", null, ContentValues().apply {
                    put("source", com.valoser.futacha.shared.state.room.compat.AppBoardsSource.SOURCE); put("import_failures", counted)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }.onFailure { Logger.w("AndroidCompatibilityStore", "Counting the failure failed: ${it.message}") }
            return@locked AppBoardsImportOutcome.Failed(counted, failure.message ?: failure.javaClass.simpleName)
        }
        boardsOnTable = true
        publishAppBoards(sql)
        refreshStates(sql, setOf(ClassicObservableState.BOARDS))
        Logger.i("AndroidCompatibilityStore", "Imported ${app.size} AppState boards into compat_board")
        AppBoardsImportOutcome.Imported(app.size)
    }

    private fun classicHistoryImportFailures(sql: ClassicSql): Int = sql.rawQuery(
        "SELECT import_failures FROM row_set_meta WHERE source = ?", arrayOf(ClassicHistoryRows.SOURCE),
    ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /**
     * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 5) in ONE transaction under [mutex]: every compat_history row (the
     * position's text as it was) onto history_entry's rows by design 2-1's rules with no sync computation, the deletions
     * to side 'compat', then the comparisons - the list made again from the rows equals today's list (order, every
     * field, the positions' text), the deletions are the same, futacha's side is unchanged to the character, and the
     * rows keep design 2-3 (a row whose board was already gone passes as compat_orphan = 1) - then compat_history and its
     * tombstones emptied and room_import's mark. A failure rolls it all back and is counted (row_set_meta, source
     * 'compat_history'); after [CLASSIC_HISTORY_IMPORT_MAX_FAILURES] it is not tried by itself any more. Only after
     * futacha's history is on the table (room_import 'history') and the store's start-up repairs ran.
     */
    internal suspend fun importCompatHistory(
        nowMillis: Long = currentTimeMillis(),
        insideImport: () -> Unit = {},
    ): ClassicHistoryImportOutcome {
        // Once per store (audit 2026-12-08 S04-01): initialize() ran the repairs and the full re-read again each time.
        ensureInitialized()
        return locked { opened, _ ->
            if (opened !is CompatOpenedDatabase.OnRoom) return@locked ClassicHistoryImportOutcome.OnHelper
            val sql = opened.writeSql()
            if (historyOnTable || classicHistoryImportMark(sql)) {
                historyOnTable = true
                return@locked ClassicHistoryImportOutcome.AlreadyImported
            }
            val historyMark = sql.longForQuery(
                "SELECT COUNT(*) FROM ${com.valoser.futacha.shared.state.room.MigrationStamp.IMPORT_TABLE} WHERE source = ?",
                arrayOf(com.valoser.futacha.shared.state.room.history.HistoryTables.SOURCE),
            ) > 0
            if (!historyMark) return@locked ClassicHistoryImportOutcome.NotReady
            val failures = classicHistoryImportFailures(sql)
            if (failures >= CLASSIC_HISTORY_IMPORT_MAX_FAILURES) return@locked ClassicHistoryImportOutcome.GaveUp(failures)
            var rows = 0
            var orphans = 0
            try {
                sql.beginTransaction()
                try {
                    val today = sql.readHistory(limit = null)
                    val rawPositions = sql.rawQuery("SELECT canonical_url, scroll_anchor_json FROM compat_history ORDER BY canonical_url", null)
                        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
                    val positionByUrl = rawPositions.toMap()
                    val orphanUrls = sql.rawQuery(
                        "SELECT h.canonical_url FROM compat_history h LEFT JOIN compat_board b ON b.board_key = h.board_key WHERE b.board_key IS NULL", null,
                    ).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
                    val deletions = sql.rawQuery("SELECT canonical_url, deleted_at FROM compat_history_tombstone ORDER BY canonical_url", null)
                        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getLong(1)) } }
                    val appBefore = ClassicHistoryRows.appSide(sql)
                    today.forEach { entry ->
                        ClassicHistoryRows.importRow(sql, entry, positionByUrl.getValue(entry.canonicalUrl), orphan = entry.canonicalUrl in orphanUrls)
                    }
                    deletions.forEach { (url, at) -> ClassicHistoryRows.putTombstone(sql, url, at) }
                    insideImport()
                    val back = ClassicHistoryRows.read(sql, null) { entry, payload ->
                        entry.copy(scrollAnchor = payload?.let { runCatching { json.decodeFromString(anchorSerializer, it) }.getOrNull() } ?: ScrollAnchor())
                    }
                    check(back == today) { "the list read back differs (${back.size}/${today.size} rows)" }
                    check(ClassicHistoryRows.positions(sql) == rawPositions) { "the reading positions read back differ" }
                    check(ClassicHistoryRows.tombstones(sql) == deletions) { "the deletions read back differ (${deletions.size})" }
                    check(ClassicHistoryRows.appSide(sql) == appBefore) { "futacha's history changed" }
                    val broken = sql.longForQuery(
                        "SELECT COUNT(*) FROM history_entry h LEFT JOIN compat_board b ON b.board_key = h.compat_board_key " +
                            "WHERE (h.in_app = 0 AND h.in_compat = 0) OR (h.in_compat = 1 AND b.board_key IS NULL AND h.compat_orphan IS NOT 1)",
                        null,
                    )
                    check(broken == 0L) { "$broken rows break the table's rules" }
                    sql.delete("compat_history", null, null)
                    sql.delete("compat_history_tombstone", null, null)
                    sql.execSQL(
                        "INSERT INTO ${com.valoser.futacha.shared.state.room.MigrationStamp.IMPORT_TABLE}(source, imported_at, rows) VALUES(?, ?, ?)",
                        arrayOf<Any?>(ClassicHistoryRows.SOURCE, nowMillis, today.size),
                    )
                    sql.delete("row_set_meta", "source = ?", arrayOf(ClassicHistoryRows.SOURCE))
                    rows = today.size
                    orphans = orphanUrls.size
                    sql.setTransactionSuccessful()
                } finally {
                    sql.endTransaction()
                }
            } catch (stop: com.valoser.futacha.shared.state.room.history.CheckpointStop) {
                throw stop
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Logger.e("AndroidCompatibilityStore", "としあき(仮)'s history was not imported this time; it stays as today", failure)
                val counted = failures + 1
                runCatching {
                    sql.insertWithOnConflict("row_set_meta", null, ContentValues().apply {
                        put("source", ClassicHistoryRows.SOURCE); put("import_failures", counted)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                }.onFailure { Logger.w("AndroidCompatibilityStore", "Counting the failure failed: ${it.message}") }
                return@locked ClassicHistoryImportOutcome.Failed(counted, failure.message ?: failure.javaClass.simpleName)
            }
            historyOnTable = true
            refreshStates(sql, setOf(ClassicObservableState.HISTORY))
            if (orphans > 0) Logger.w("AndroidCompatibilityStore", "$orphans history rows whose board was already gone were imported as they were")
            Logger.i("AndroidCompatibilityStore", "Imported $rows history rows of としあき(仮) into history_entry")
            ClassicHistoryImportOutcome.Imported(rows, orphans)
        }
    }

    /** The settings' "もう一度試す" for the history import: its count back to 0. */
    internal suspend fun resetCompatHistoryImportFailures(): Boolean = locked { opened, _ ->
        if (opened !is CompatOpenedDatabase.OnRoom) return@locked false
        opened.writeSql().delete("row_set_meta", "source = ?", arrayOf(ClassicHistoryRows.SOURCE))
        true
    }

    /** The database's creation number (`pre-room/<number>/`), null on today's helper. */
    internal suspend fun creationNumber(): String? = locked { opened, _ ->
        (opened as? CompatOpenedDatabase.OnRoom)?.let { com.valoser.futacha.shared.state.room.MigrationStamp.read(it.database.openHelper.writableDatabase)?.creationNumber }
    }

    /** The settings' "もう一度試す": the count back to 0. */
    internal suspend fun resetAppBoardsImportFailures(): Boolean = locked { opened, _ ->
        if (opened !is CompatOpenedDatabase.OnRoom) return@locked false
        opened.writeSql().delete("row_set_meta", "source = ?", arrayOf(com.valoser.futacha.shared.state.room.compat.AppBoardsSource.SOURCE))
        true
    }

    // ---- 12-S6 (docs/archive/v2-phase13-design-12-S6.md §3): the AppState board list and the board pass in this store ----

    private val appBoardsState = MutableStateFlow<List<BoardSummary>>(emptyList())

    /** The AppState board list on the table (design §2-1); meaningful once [boardsOnTable]. */
    internal val appBoards: StateFlow<List<BoardSummary>> = appBoardsState.asStateFlow()

    private val appBoardsInitializedState = MutableStateFlow(false)

    /** `app.boards.initialized` (design §4 「最初の板と空」): with an empty [appBoards], today's `boards_json` of `[]`. */
    internal val appBoardsInitialized: StateFlow<Boolean> = appBoardsInitializedState.asStateFlow()

    private fun publishAppBoards(boards: List<BoardSummary>, initialized: Boolean) {
        checkPublishing()
        appBoardsInitializedState.value = initialized
        appBoardsState.value = boards
    }

    private fun publishAppBoards(sql: ClassicSql) =
        publishAppBoards(ClassicAppBoardRows.readAppBoards(sql), ClassicAppBoardRows.appBoardsInitialized(sql))

    private val appBoardWriteFailuresFlow = MutableSharedFlow<Throwable>(extraBufferCapacity = 16)

    /**
     * Design §2-2 (S6R-H3): a pass's AppState write over the limits, skipped while the rest of the pass went on. The
     * board store shows it as today's `updateBoards` failure (`lastStorageError`).
     */
    internal val appBoardWriteFailures: SharedFlow<Throwable> = appBoardWriteFailuresFlow.asSharedFlow()

    private val boardPassFailuresFlow = MutableSharedFlow<Throwable>(extraBufferCapacity = 16)

    /** A pass that failed and was rolled back (today's `onFailure` of the collectors); the next pass goes on from it. */
    override val boardPassFailures: SharedFlow<Throwable> = boardPassFailuresFlow.asSharedFlow()

    // Under [mutex].
    private var appBoardsWritten = false
    private var boardSide: SharedBoardSide? = null
    private var boardSideOwner: Any? = null
    private var restoreHolds = 0
    private val heldPassSides = mutableSetOf<SharedBoardSide>()

    /** Under [mutex], outside a transaction: [block] with the opened database, attachments cleaned after the lock. */
    // Its block runs on the writer, off the main thread.
    private suspend fun <T> locked(
        @com.valoser.futacha.shared.util.OffMainOnly block: (CompatOpenedDatabase, MutableList<AttachmentCleanupMutation<Unit>>) -> T
    ): T =
        onTheWriter {
            if (closed) throw CancellationException("Compatibility store is closed")
            val opened = database()
            val cleanups = mutableListOf<AttachmentCleanupMutation<Unit>>()
            val result = mutex.withLock {
                if (closed) throw CancellationException("Compatibility store is closed")
                decideWatchResults(opened)
                block(opened, cleanups)
            }
            withContext(NonCancellable) { cleanups.forEach { cleanupAttachments(it) } }
            result
        }

    /**
     * Design §3-1 (`updateAppBoards`): [transform] on the AppState list, refused with today's messages over the limits,
     * written and committed; then, in the AppState modes, the pass in its own transaction. Returns the list written.
     */
    @IgnorableReturnValue // the list written; a failure throws
    internal suspend fun updateAppBoards(
        /**
         * Whether an unchanged list still writes the mark: today's `setBoards` always writes `boards_json` (a `[]` set
         * on a new device is the person's empty list), today's `updateBoards` writes nothing when nothing changed.
         */
        markUnchanged: Boolean = true,
        transform: (List<BoardSummary>) -> List<BoardSummary>,
    ): List<BoardSummary> = updateAppBoardsWith(markUnchanged) { current, _ -> transform(current) }

    /**
     * The first screen's `seedIfEmpty` on the table (design §4 「最初の板と空」): [defaults] when the list is empty and
     * was never written (today: no `boards_json` key), [repair] of the list otherwise (today's fixes of a stored list).
     */
    @IgnorableReturnValue // the list written; a failure throws
    internal suspend fun seedAppBoards(
        defaults: List<BoardSummary>,
        repair: (List<BoardSummary>) -> List<BoardSummary>,
    ): List<BoardSummary> = updateAppBoardsWith(markUnchanged = false) { current, initialized ->
        if (current.isEmpty() && !initialized) defaults else repair(current)
    }

    private suspend fun updateAppBoardsWith(
        markUnchanged: Boolean,
        transform: (List<BoardSummary>, Boolean) -> List<BoardSummary>,
    ): List<BoardSummary> =
        mutate(refresh = emptySet()) { db ->
            check(boardsOnTable) { "The boards are not on the table" }
            val current = ClassicAppBoardRows.readAppBoards(db)
            val initialized = ClassicAppBoardRows.appBoardsInitialized(db)
            val next = transform(current, initialized)
            com.valoser.futacha.shared.state.checkedAppStateBoardsJson(next)
            if (next != current || (markUnchanged && !initialized)) {
                ClassicAppBoardRows.writeAppBoards(db, next, historyOnTable)
                ClassicAppBoardRows.markAppBoardsInitialized(db)
                appBoardsWritten = next != current
            }
            next
        }

    /**
     * Design §3-3: the side of the screen that runs the board passes now ([owner]: a new value per screen effect). A
     * null clears it only while [owner] still holds it (a new Activity can set its side before the old one is gone).
     * Setting a side runs its first pass when its list is not empty (today's `hasObservedBoards`).
     */
    override suspend fun setBoardSide(side: SharedBoardSide?, owner: Any): Unit = locked { opened, cleanups ->
        if (side == null) {
            if (boardSideOwner === owner) { boardSide = null; boardSideOwner = null }
            return@locked
        }
        boardSide = side
        boardSideOwner = owner
        if (!boardsOnTable) return@locked
        val sql = opened.writeSql()
        val listEmpty = if (side == SharedBoardSide.APP_STATE) ClassicAppBoardRows.readAppBoards(sql).isEmpty() else sql.readBoards().isEmpty()
        if (!listEmpty) runBoardPassLocked(opened, side, rethrow = false)?.let(cleanups::add)
    }

    /** Design §3-3: a mode switch's pass of the side being left (today `MainActivity` runs it). Fails to the caller. */
    override suspend fun runBoardPass(side: SharedBoardSide): Unit = locked { opened, cleanups ->
        if (boardsOnTable) runBoardPassLocked(opened, side, rethrow = true)?.let(cleanups::add)
    }

    /** Tests: [runBoardPass] at [nowMillis] (today's pass takes the time it is given too). */
    internal suspend fun runBoardPassForTest(side: SharedBoardSide, nowMillis: Long) = locked { opened, cleanups ->
        check(boardsOnTable)
        runBoardPassLocked(opened, side, rethrow = true, nowMillis = nowMillis)?.let(cleanups::add)
    }

    /** Design §3-1 (S6R-C2): no pass runs during a restore; the writes still commit. Counted. */
    override suspend fun beginRestoreHold(): Unit = locked { _, _ -> restoreHolds++ }

    /** The last end lets the held pass of the side in use run once (today's collector after the restore). */
    override suspend fun endRestoreHold(): Unit = locked { opened, cleanups ->
        restoreHolds = (restoreHolds - 1).coerceAtLeast(0)
        if (restoreHolds > 0) return@locked
        val side = boardSide
        val held = side != null && side in heldPassSides
        heldPassSides.clear()
        if (held && boardsOnTable) runBoardPassLocked(opened, checkNotNull(side), rethrow = false)?.let(cleanups::add)
    }

    /** Under [mutex]: one pass (held during a restore). A failure rolls it back, then is told or thrown. */
    private fun runBoardPassLocked(
        opened: CompatOpenedDatabase,
        side: SharedBoardSide,
        rethrow: Boolean,
        nowMillis: Long = currentTimeMillis(),
    ): AttachmentCleanupMutation<Unit>? {
        if (restoreHolds > 0) {
            heldPassSides += side
            return null
        }
        val db = compatSqlWrapperForTest(opened.writeSql())
        return try {
            val cleanup = db.boardPassLocked(side, nowMillis)
            refreshStates(db, BOARD_PASS_REFRESH)
            publishAppBoards(db)
            cleanup
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("AndroidCompatibilityStore", "The board pass ($side) failed", failure)
            if (rethrow) throw failure
            boardPassFailuresFlow.tryEmit(failure)
            null
        }
    }

    /**
     * Design §3-1 3-4 and §3-2: today's `reconcileSharedBoardsLocked` (the same plan, the same writes in the same
     * order) on the two lists of the table, in one transaction. The AppState write over the limits is skipped and told
     * ([appBoardWriteFailures]); the AppState list is then tied again (rows a deletion left without a board go).
     */
    private fun ClassicSql.boardPassLocked(side: SharedBoardSide, nowMillis: Long): AttachmentCleanupMutation<Unit> {
        val candidates = mutableSetOf<String>()
        beginTransaction()
        try {
            val appState = ClassicAppBoardRows.readAppBoards(this)
            rememberModernBoardAliasesLocked(appState)
            val compatList = readBoards()
            val record = decodeSharedBoardsRecord(metadataValue(SHARED_BOARDS_RECORD_KEY))
            val holds = holdsBundledTutorialBoard
            val plan = planSharedBoards(side, appState, compatList, record, holds, nowMillis)
            if (plan.eventsRecord != record) putMetadata(SHARED_BOARDS_RECORD_KEY, encodeSharedBoardsRecord(plan.eventsRecord))
            fun keyOf(board: BoardSummary) = sharedBoardKey(board.url, holds)
            val nextAppState: List<BoardSummary>? = when (side) {
                SharedBoardSide.APP_STATE -> {
                    val next = if (plan.removeFromAppState.isNotEmpty() || plan.addToAppState.isNotEmpty()) {
                        removeDuplicateBoardSummaries(
                            appState.filterNot { board -> keyOf(board) in plan.removeFromAppState } +
                                plan.addToAppState.filter { added -> appState.none { keyOf(it) == keyOf(added) } }
                        )
                    } else null
                    plan.compatDeletes.forEach { key -> candidates += deleteBoardLocked(key) }
                    if (plan.compatImports.isNotEmpty()) importModernBoardsLocked(plan.compatImports)
                    if (plan.compatDeletes.isNotEmpty() || plan.compatImports.isNotEmpty() ||
                        sharedBoardsUpsertsNeeded(compatList, plan.compatUpserts)) upsertBoardsLocked(plan.compatUpserts)
                    next
                }
                SharedBoardSide.COMPAT -> {
                    plan.compatDeletes.forEach { key -> candidates += deleteBoardLocked(key) }
                    if (plan.compatImports.isNotEmpty()) importModernBoardsLocked(plan.compatImports)
                    synchronizeModernBoardsFromCompatibility(
                        appState.filterNot { board -> keyOf(board) in plan.removeFromAppState }, plan.compatAfter, holds
                    )
                }
            }
            val accepted = nextAppState?.takeIf { it != appState }?.takeIf { next ->
                runCatching { com.valoser.futacha.shared.state.checkedAppStateBoardsJson(next) }
                    .onFailure { appBoardWriteFailuresFlow.tryEmit(it) }.isSuccess
            }
            ClassicAppBoardRows.writeAppBoards(this, accepted ?: appState, historyOnTable)
            if (accepted != null) ClassicAppBoardRows.markAppBoardsInitialized(this)
            if (plan.finalRecord != plan.eventsRecord) putMetadata(SHARED_BOARDS_RECORD_KEY, encodeSharedBoardsRecord(plan.finalRecord))
            setTransactionSuccessful()
        } finally {
            endTransaction()
        }
        return AttachmentCleanupMutation(Unit, candidates, readRetainedAttachmentLocators())
    }

    private class RefreshedStates(
        val boards: List<ClassicBoard>?,
        val tabs: List<ClassicTab>?,
        val history: List<ClassicHistoryEntry>?,
        val workspace: ClassicWorkspaceRecord?,
        val preferences: Map<String, String>?,
        val ngRules: List<ClassicNgRule>?,
        val tabViews: List<ClassicSharedTabView>?,
        val all: Boolean
    )

    private fun readStates(db: ClassicSql, refresh: Set<ClassicObservableState>) = RefreshedStates(
        boards = if (ClassicObservableState.BOARDS in refresh) db.readBoards() else null,
        tabs = if (ClassicObservableState.TABS in refresh) db.readTabs() else null,
        history = if (ClassicObservableState.HISTORY in refresh) db.readHistory() else null,
        workspace = if (ClassicObservableState.WORKSPACE in refresh) db.readWorkspace() else null,
        preferences = if (ClassicObservableState.PREFERENCES in refresh) db.readPreferences() else null,
        ngRules = if (ClassicObservableState.NG_RULES in refresh) db.readNgRules() else null,
        // Plan B6: the views follow the tabs (the foreign key's cascade and every tab write), so TABS reads them too.
        tabViews = if (ClassicObservableState.TAB_VIEWS in refresh || ClassicObservableState.TABS in refresh) db.readAllTabViews() else null,
        all = refresh.containsAll(CORE_COMPAT_OBSERVABLE_STATES)
    )

    private fun publishStates(states: RefreshedStates) {
        checkPublishing()
        states.boards?.let { boardsState.value = it }
        states.tabs?.let { tabsState.value = it }
        states.history?.let { historyState.value = it }
        states.workspace?.let { workspaceState.value = it }
        states.preferences?.let { preferencesState.value = it }
        states.ngRules?.let { ngRulesState.value = it }
        states.tabViews?.let { tabViewsState.value = it }
        if (states.all) {
            loadedState.value = true
            // Only a load that went through ends the failure: cleared as a retry began, the screen that offers it left with
            // the retry, and a second failure was never shown.
            loadFailedState.value = false
        }
    }

    private fun refreshStates(db: ClassicSql, refresh: Set<ClassicObservableState>) =
        publishStates(readStates(db, refresh))

    private suspend fun <T> cleanupAttachments(mutation: AttachmentCleanupMutation<T>) {
        val fileSystem = attachmentFileSystem
        if (fileSystem == null || mutation.candidates.isEmpty()) return
        cleanupCompatPostAttachmentLocators(
            fileSystem = fileSystem,
            candidateLocators = mutation.candidates,
            retainedLocators = mutation.retained
        ).onSuccess { removed ->
            Logger.d("AndroidCompatibilityStore", "Cleaned $removed compatibility post attachment payload(s)")
        }.onFailure { error ->
            Logger.e("AndroidCompatibilityStore", "Failed to clean compatibility post attachments", error)
        }
    }

    private fun validateThreadSnapshot(snapshot: ClassicThreadSnapshot) {
        require(snapshot.tabKey.isNotBlank()) { "Compatibility snapshot requires a tab key" }
        require(snapshot.revision >= 0L) { "Compatibility snapshot revision must be non-negative" }
        require(snapshot.posts.size <= MAX_COMPAT_THREAD_SNAPSHOT_POSTS) {
            "Compatibility snapshot exceeds $MAX_COMPAT_THREAD_SNAPSHOT_POSTS posts"
        }
        require(snapshot.posts.indices.all { index -> snapshot.posts[index].position == index }) {
            "Compatibility snapshot positions must be contiguous and zero-based"
        }
    }

    private fun ClassicSql.writeThreadSnapshot(
        snapshot: ClassicThreadSnapshot,
        replyCount: TabReplyCount,
        rejectStale: Boolean,
        allowMissingTab: Boolean = false
    ): ThreadSnapshotSave {
        val existingTab = readTab(snapshot.tabKey)
        require(allowMissingTab || existingTab != null) { "Unknown compatibility tab: ${snapshot.tabKey}" }
        val currentRevision = query(
            "compat_thread_snapshot",
            arrayOf("revision"),
            "tab_key=?",
            arrayOf(snapshot.tabKey),
            null,
            null,
            null,
            "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
        if (rejectStale && currentRevision != null && currentRevision >= snapshot.revision) {
            return ThreadSnapshotSave.Stale(currentRevision)
        }

        val postJsons = snapshot.posts.map { post -> json.encodeToString(ClassicPostSnapshot.serializer(), post) }
        val values = ContentValues().apply {
            put("tab_key", snapshot.tabKey)
            put("revision", snapshot.revision)
            put("fetched_at", snapshot.fetchedAtEpochMillis)
            put("board_title", snapshot.boardTitle)
            put("expires_label", snapshot.expiresAtLabel)
            put("deleted_notice", snapshot.deletedNotice)
            put("byte_count", threadSnapshotByteCount(snapshot, postJsons))
        }
        if (update("compat_thread_snapshot", values, "tab_key=?", arrayOf(snapshot.tabKey)) == 0) {
            insertOrThrow("compat_thread_snapshot", null, values)
        }
        delete("compat_post", "tab_key=?", arrayOf(snapshot.tabKey))
        snapshot.posts.forEachIndexed { index, post ->
            insertOrThrow("compat_post", null, ContentValues().apply {
                put("tab_key", snapshot.tabKey)
                put("revision", snapshot.revision)
                put("position", post.position)
                put("post_json", postJsons[index])
            })
        }
        if (existingTab != null) {
            check(update(
                "compat_tab",
                ContentValues().apply {
                    when (replyCount) {
                        is TabReplyCount.Counted -> put("reply_count", replyCount.replies)
                        TabReplyCount.Kept -> Unit
                    }
                    put("content_updated_at", snapshot.fetchedAtEpochMillis)
                    put("snapshot_revision", snapshot.revision)
                },
                "tab_key=?",
                arrayOf(snapshot.tabKey)
            ) == 1) { "Compatibility tab disappeared while saving its snapshot" }
        }
        putThreadSnapshotAccess(snapshot.tabKey, currentTimeMillis())
        return ThreadSnapshotSave.Saved(snapshot.revision)
    }

    private fun ClassicSql.hasHistoryTombstone(canonicalUrl: String): Boolean = if (historyOnTable) ClassicHistoryRows.hasTombstone(this, canonicalUrl) else query(
        "compat_history_tombstone",
        arrayOf("canonical_url"),
        "canonical_url=?",
        arrayOf(canonicalUrl),
        null,
        null,
        null,
        "1"
    ).use { it.moveToFirst() }

    private fun ClassicSql.historyTombstoneAt(canonicalUrl: String): Long? = if (historyOnTable) ClassicHistoryRows.tombstoneAt(this, canonicalUrl) else query(
        "compat_history_tombstone",
        arrayOf("deleted_at"),
        "canonical_url=?",
        arrayOf(canonicalUrl),
        null,
        null,
        null,
        "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }

    private fun ClassicSql.putHistoryTombstone(canonicalUrl: String) {
        if (canonicalUrl.isBlank()) return
        if (historyOnTable) return ClassicHistoryRows.putTombstone(this, canonicalUrl, currentTimeMillis())
        insertWithOnConflict(
            "compat_history_tombstone",
            null,
            ContentValues().apply {
                put("canonical_url", canonicalUrl)
                put("deleted_at", currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    /** Keeps the newest [MAX_HISTORY_TOMBSTONES] deletions, like the iOS and desktop stores. */
    private fun ClassicSql.trimHistoryTombstones() {
        if (historyOnTable) return ClassicHistoryRows.trimTombstones(this, MAX_HISTORY_TOMBSTONES)
        // The clear's own mark is never trimmed: the marks of each address may be (more than the limit at one clear).
        execSQL(
            "DELETE FROM compat_history_tombstone WHERE canonical_url IN (" +
                "SELECT canonical_url FROM compat_history_tombstone WHERE canonical_url != ? " +
                "ORDER BY deleted_at DESC, canonical_url DESC LIMIT -1 OFFSET ?)",
            arrayOf<Any>(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER, MAX_HISTORY_TOMBSTONES)
        )
    }

    /** [canonicalUrl]'s own deletion is forgotten, and the row is excepted from the clears made until now. */
    private fun ClassicSql.keepHistoryRowFromClear(canonicalUrl: String) {
        deleteHistoryTombstone(canonicalUrl)
        putHistoryTombstone(com.valoser.futacha.shared.classic.classicHistoryKeptKey(canonicalUrl))
    }

    private fun ClassicSql.deleteHistoryTombstonesStartingWith(prefix: String) {
        if (historyOnTable) return ClassicHistoryRows.deleteTombstonesStartingWith(this, prefix)
        delete("compat_history_tombstone", "substr(canonical_url, 1, ?) = ?", arrayOf(prefix.length.toString(), prefix))
    }

    private fun ClassicSql.deleteHistoryTombstone(canonicalUrl: String) {
        if (historyOnTable) return ClassicHistoryRows.deleteTombstone(this, canonicalUrl)
        delete("compat_history_tombstone", "canonical_url=?", arrayOf(canonicalUrl))
    }

    /** Reads without writing; [finishThreadSnapshotReads] applies the bookkeeping. */
    private fun ClassicSql.readThreadSnapshot(tabKey: String): ThreadSnapshotRead {
        val accessedAt = threadSnapshotAccess(tabKey)
        return query(
            "compat_thread_snapshot",
            arrayOf("revision", "fetched_at", "board_title", "expires_label", "deleted_notice"),
            "tab_key=?",
            arrayOf(tabKey),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                return@use ThreadSnapshotRead(tabKey, snapshot = null, accessedAt = accessedAt)
            }
            val revision = cursor.getLong(0)
            val corruptPositions = mutableListOf<Int>()
            val posts = query(
                "compat_post",
                arrayOf("position", "post_json"),
                "tab_key=? AND revision=? AND length(post_json)<=?",
                arrayOf(tabKey, revision.toString(), MAX_COMPAT_POST_JSON_CHARS.toString()),
                null,
                null,
                "position ASC",
                MAX_COMPAT_THREAD_SNAPSHOT_POSTS.toString()
            ).use { postCursor ->
                buildList {
                    while (postCursor.moveToNext()) {
                        val position = postCursor.getInt(0)
                        // Only a row that does not decode is damaged (a lack of memory says nothing about it).
                        val decoded = try {
                            json.decodeFromString(ClassicPostSnapshot.serializer(), postCursor.getString(1))
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                        if (decoded != null) {
                            // Numbered as read: a damaged row left out leaves no gap, which every change of the body refused.
                            add(if (decoded.position == size) decoded else decoded.copy(position = size))
                        } else {
                            corruptPositions += position
                            Logger.w(
                                "AndroidCompatibilityStore",
                                "Skipping one corrupt cached post for a compatibility thread"
                            )
                        }
                    }
                }
            }
            ThreadSnapshotRead(
                tabKey = tabKey,
                snapshot = ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = revision,
                    fetchedAtEpochMillis = cursor.getLong(1),
                    boardTitle = cursor.getNullableString(2),
                    expiresAtLabel = cursor.getNullableString(3),
                    deletedNotice = cursor.getNullableString(4),
                    posts = posts
                ),
                accessedAt = accessedAt,
                isMostRecentlyAccessed = accessedAt != null && !hasThreadSnapshotAccessedSince(tabKey, accessedAt),
                revision = revision,
                corruptPositions = corruptPositions
            )
        }
    }

    private fun ClassicSql.enforceThreadSnapshotQuota() {
        val quota = threadSnapshotQuotaOverrideBytes?.invoke()
            ?: if (threadSnapshotQuotaOverrideBytes == null) {
                threadCacheLimitBytes { readPreferenceValue(it) }
            } else {
                null
            }
        if (quota == null) return
        // One row per cached thread; the post bodies are not scanned.
        var totalBytes = threadSnapshotCacheTotalBytes()
        if (totalBytes <= quota) return
        val rows = readThreadSnapshotCacheRows()
        val activeTabKey = readWorkspace().activeTabKey
        val protected = readTabs().filter { it.favorite }.mapTo(mutableSetOf()) { it.key }
        activeTabKey?.let(protected::add)
        rows.asSequence()
            .filterNot { it.tabKey in protected }
            .sortedWith(compareBy<ThreadSnapshotCacheRow> { it.lastAccessedAt }.thenBy { it.tabKey })
            .forEach { row ->
                if (totalBytes <= quota) return@forEach
                deleteThreadSnapshotBody(row.tabKey)
                totalBytes -= row.byteCount
            }
    }

    /** The archive reports' switch as stored now, with its generation; null when it is not "ON". */
    private fun ClassicSql.currentArchiveReportTicket(): ArchiveReportTicket? =
        if (readPreferenceValue(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY) == "ON") ArchiveReportTicket(archiveReportGeneration()) else null

    private fun ClassicSql.archiveReportGeneration(): Long = query(
        "compat_metadata", arrayOf("value"), "key=?", arrayOf(ARCHIVE_REPORT_GENERATION_KEY), null, null, null, "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).toLongOrNull() ?: 0L else 0L }

    private fun ClassicSql.bumpArchiveReportGeneration() =
        putMetadata(ARCHIVE_REPORT_GENERATION_KEY, (archiveReportGeneration() + 1).toString())

    private fun ClassicSql.readPreferenceValue(key: String): String? {
        watchSlotOnTable(key)?.let { slot -> return ClassicWatchResultRows.read(unrecorded(), slot, MAX_COMPAT_PREFERENCE_VALUE_CHARS) }
        return query(
            "compat_preference",
            arrayOf("value_json"),
            "key=? AND length(value_json)<=?",
            arrayOf(key, MAX_COMPAT_PREFERENCE_VALUE_CHARS.toString()),
            null,
            null,
            null,
            "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }

    /** Must be called inside a [mutate] block so the order matches the DB. */
    private fun nextClosedBatchObservation(): Long = ++closedBatchObservationSequence

    private fun scheduleClosedBatchExpiry(batch: ClosedTabBatch?, observation: Long) =
        synchronized(closedBatchExpiryLock) {
            if (!shouldApplyClosedBatchObservation(observation, appliedClosedBatchObservation)) {
                return@synchronized
            }
            appliedClosedBatchObservation = observation
            closedBatchExpiryJob?.cancel()
            closedBatchExpiryJob = null
            if (batch == null) return@synchronized
            closedBatchExpiryJob = launchClosedBatchExpiry(batch)
        }

    /** Tests: the job waiting for the pending batch's notice to end, if any. */
    internal val closedBatchExpiryJobForTest: Job? get() = synchronized(closedBatchExpiryLock) { closedBatchExpiryJob }

    /**
     * Test seam: added to the expiry job's context. A test that records statements puts an ended job here, so that the
     * expiry, which runs at a moment of its own, never starts. Empty in production.
     */
    internal var closedBatchExpiryContextForTest: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext

    private fun launchClosedBatchExpiry(batch: ClosedTabBatch): Job =
        lifecycleScope.launch(closedBatchExpiryContextForTest) {
            // Until the notice ends (seconds), not the record's 24 h: the load there finds nothing pending and this
            // ends, instead of waking every second for a day (audit 2026-12-08 S04-02). A record past its 24 h goes at
            // the next start's initialize or the next load, as before.
            val deadline = batch.noticeDeadlineEpochMillis
            while (true) {
                val nowMillis = currentTimeMillis()
                val remaining = when {
                    deadline <= nowMillis -> 0L
                    deadline - nowMillis < 0L -> Long.MAX_VALUE
                    else -> deadline - nowMillis
                }
                if (remaining <= 0L) break
                delay(remaining.coerceIn(1L, CLOSED_BATCH_DEADLINE_RECHECK_MILLIS))
            }
            // The store owns the durable deadline. This still runs when the Compose tree
            // that displayed Undo has been replaced; process death is covered by initialize().
            try {
                // Read for its side effect: an expired batch is removed; nothing is shown from here.
                val _ = loadPendingClosedTabs(currentTimeMillis())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                // Expiry is best-effort maintenance. A transient close/rotation
                // race must not become an uncaught exception on the store scope.
                Logger.e(
                    "AndroidCompatibilityStore",
                    "Failed to expire closed compatibility tabs",
                    failure
                )
            }
        }

    /** Brings [batch] back and removes its record (plan B6). A tab open again meanwhile keeps its row. */
    /** Brings [batch] back and removes its record; returns the attachments of the tabs the limit then trimmed. */
    private fun ClassicSql.restoreClosedBatch(batch: ClosedTabBatch): Set<String> {
        val boardKeys = readBoards().mapTo(mutableSetOf()) { it.key }
        val restoredKeys = mutableSetOf<String>()
        batch.tabs.filter { it.tab.boardKey in boardKeys }.forEach { closed ->
            classicRestoredTab(closed, readTab(closed.tab.key), batch.closedBy)?.let { upsertTab(it) }
            // The draft comes back with its tab. A tab opened again meanwhile keeps the draft written there since.
            closed.draft?.let { draft -> if (readDraft(closed.tab.key) == null) upsertDraft(draft.copy(tabKey = closed.tab.key)) }
            restoredKeys += closed.tab.key
        }
        val views = classicRestoredViews(readAllTabViews(), batch, restoredKeys)
        val profiles = batch.tabs.filter { it.tab.key in restoredKeys }.flatMapTo(mutableSetOf()) { closed -> closed.views.map { it.profile } }
        if (profiles.isNotEmpty()) replaceAllTabViews(profiles, views)
        val current = readWorkspace()
        val selected = batch.selectedTabKey?.takeIf { readTab(it) != null } ?: current.activeTabKey
        updateWorkspace(current.copy(activeTabKey = selected, generation = current.generation + 1))
        delete("compat_closed_batch", "batch_id=?", arrayOf(batch.id))
        // What was just brought back stays, or the record would be spent on a tab trimmed at once (audit L4, as iOS and desktop).
        return trimTabs(extraExempt = restoredKeys)
    }

    private fun ClassicSql.readClosedBatches(
        predicate: (ClosedTabBatch) -> Boolean = { true }
    ): List<ClosedTabBatch> = query(
        "compat_closed_batch",
        arrayOf("rowid", "length(batch_json)"),
        "length(batch_json)<=?",
        arrayOf(MAX_COMPAT_CLOSED_BATCH_JSON_CHARS.toString()),
        null,
        null,
        "expires_at DESC",
        CLASSIC_CLOSED_BATCH_MAX.toString()
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getInt(1)) }
    }.mapNotNull { (row, chars) ->
        val text = readClosedBatchJson(row, chars)
        runCatching { json.decodeFromString(closedBatchSerializer, text) }.getOrNull()?.takeIf(predicate)
    }

    /**
     * One record's text, in pieces: a row over the cursor window's 2 MB cannot be read whole, and a close of very many
     * tabs (with their drafts) makes one. The read then failed, and with it every later close until the record expired.
     */
    private fun ClassicSql.readClosedBatchJson(row: Long, chars: Int): String = buildString(chars) {
        var from = 1
        while (from <= chars) {
            rawQuery(
                "SELECT substr(batch_json, ?, ?) FROM compat_closed_batch WHERE rowid=?",
                arrayOf(from.toString(), CLOSED_BATCH_PIECE_CHARS.toString(), row.toString())
            ).use { piece -> if (piece.moveToFirst()) append(piece.getString(0)) }
            from += CLOSED_BATCH_PIECE_CHARS
        }
    }

    private fun ClassicSql.insertClosedBatch(batch: ClosedTabBatch) {
        insertOrThrow(
            "compat_closed_batch",
            null,
            ContentValues().apply {
                put("batch_id", batch.id)
                put("expires_at", batch.expiresAtEpochMillis)
                put("batch_json", json.encodeToString(closedBatchSerializer, batch))
            }
        )
    }

    private fun ClassicSql.updateClosedBatch(batch: ClosedTabBatch) {
        update(
            "compat_closed_batch",
            ContentValues().apply {
                put("expires_at", batch.expiresAtEpochMillis)
                put("batch_json", json.encodeToString(closedBatchSerializer, batch))
            },
            "batch_id=?",
            arrayOf(batch.id)
        )
    }

    private fun ClassicSql.readRetainedAttachmentLocators(): Set<String> {
        val active = query(
            "compat_reply_draft",
            arrayOf("attachment_uri"),
            "attachment_uri IS NOT NULL",
            null,
            null,
            null,
            null
        ).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) cursor.getString(0)?.let(::add)
            }
        }
        val build = query(
            "compat_build_draft",
            arrayOf("attachment_uri"),
            "attachment_uri IS NOT NULL",
            null,
            null,
            null,
            null
        ).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) cursor.getString(0)?.let(::add)
            }
        }
        return active + build + readClosedBatches().attachmentLocators()
    }

    private fun validatedModernBoards(modernBoards: List<BoardSummary>): List<ClassicBoard> {
        val seen = mutableSetOf<String>()
        return modernBoards.mapIndexedNotNull { index, board ->
            // Official boards, and あいもげ boards while あいもげ is on (AM-B5).
            val canonical = com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(board.url)
                ?: return@mapIndexedNotNull null
            if (!seen.add(canonical)) return@mapIndexedNotNull null
            ClassicBoard(
                key = compatBoardKey(canonical),
                name = board.name.ifBlank { canonical.substringAfter("//").substringBefore('/') },
                canonicalUrl = canonical,
                originalUrl = board.url,
                sortOrder = index
            )
        }
    }

    /** 2chan boards saved with an http address (before L100) move to https once, at start. */
    private fun ClassicSql.upgradeOfficialHttpBoards() {
        readBoards().forEach { board ->
            val upgraded = board.withOfficialHttps()
            if (upgraded !== board) {
                update("compat_board", ContentValues().apply { put("original_url", upgraded.originalUrl) },
                    "board_key=?", arrayOf(board.key))
            }
        }
    }

    /**
     * Moves every board-keyed row to the corrected key before the old board
     * row is deleted; its ON DELETE CASCADE would otherwise drop the board's
     * new-thread draft and dropped-thread records. When the corrected board
     * already has a row with the same key, that row is kept (a newer
     * new-thread draft wins) and the duplicate goes with the old board.
     * Returns the attachment locators of the drafts discarded that way.
     */
    private fun ClassicSql.repairCanonicalBoards(): Set<String> {
        val repairs = readBoards().mapNotNull { board ->
            val canonical = canonicalizeBoardUrl(board.originalUrl) ?: return@mapNotNull null
            if (canonical == board.canonicalUrl) null else board to canonical
        }
        if (repairs.isEmpty()) return emptySet()
        execSQL("PRAGMA defer_foreign_keys=ON")
        val discardedAttachments = mutableSetOf<String>()
        repairs.forEach { (board, canonical) ->
            val repairedKey = compatBoardKey(canonical)
            insertWithOnConflict(
                "compat_board",
                null,
                board.copy(key = repairedKey, canonicalUrl = canonical).toValues(),
                SQLiteDatabase.CONFLICT_IGNORE
            )
            val sourceDraft = readBuildDraft(board.key)
            val targetDraft = readBuildDraft(repairedKey)
            if (sourceDraft != null && targetDraft != null) {
                val discarded = if (sourceDraft.updatedAtEpochMillis > targetDraft.updatedAtEpochMillis) {
                    delete("compat_build_draft", "board_key=?", arrayOf(repairedKey))
                    targetDraft
                } else sourceDraft
                discarded.attachmentUri?.let(discardedAttachments::add)
            }
            // A cached catalog revision the corrected board also has would
            // mix its items into that snapshot; the cache is refetched.
            execSQL(
                """DELETE FROM compat_catalog_snapshot WHERE board_key=? AND EXISTS (
                    SELECT 1 FROM compat_catalog_snapshot t WHERE t.board_key=?
                    AND t.mode=compat_catalog_snapshot.mode AND t.revision=compat_catalog_snapshot.revision)""".trimIndent(),
                arrayOf<Any>(board.key, repairedKey)
            )
            ClassicDatabaseSchema.boardKeyTables.forEach { table ->
                updateWithOnConflict(
                    table,
                    ContentValues().apply { put("board_key", repairedKey) },
                    "board_key=?",
                    arrayOf(board.key),
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
            update(
                "compat_workspace",
                ContentValues().apply { put("catalog_host_board_key", repairedKey) },
                "catalog_host_board_key=?",
                arrayOf(board.key)
            )
            update(
                "compat_ng_rule",
                ContentValues().apply { put("scope_key", repairedKey) },
                "scope_key=?",
                arrayOf(board.key)
            )
            moveBoardKeyedPreferences(board.key, repairedKey)
            if (boardsOnTable) ClassicAppBoardRows.carryAppBoard(this, board.key, repairedKey)
            if (historyOnTable) ClassicHistoryRows.moveBoardKey(this, board.key, repairedKey)
            delete("compat_board", "board_key=?", arrayOf(board.key))
        }
        return discardedAttachments
    }

    /**
     * Board keys stored inside settings (P4-2): board-scoped watch keywords in
     * the rules JSON (the compat_watch_rule table is unused) and the learned
     * default name/subject. Without this they silently stop applying.
     */
    private fun ClassicSql.moveBoardKeyedPreferences(fromKey: String, toKey: String) {
        // Not named "put": inside ContentValues().apply {} a local function named put wins over
        // ContentValues.put, and called itself until StackOverflowError (2026-10-13 全体検証 E).
        fun putPreference(key: String, value: String) {
            insertWithOnConflict(
                "compat_preference",
                null,
                ContentValues().apply { put("key", key); put("value_json", value) },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
        readPreferenceValue(com.valoser.futacha.shared.classic.CLASSIC_WATCH_RULES_KEY)?.let { encoded ->
            com.valoser.futacha.shared.classic.remapCompatWatchRulesBoardKey(encoded, fromKey, toKey)
                ?.let { putPreference(com.valoser.futacha.shared.classic.CLASSIC_WATCH_RULES_KEY, it) }
        }
        com.valoser.futacha.shared.classic.classicBoardScopedPreferenceKeys(fromKey)
            .zip(com.valoser.futacha.shared.classic.classicBoardScopedPreferenceKeys(toKey))
            .forEach { (from, to) ->
                val value = readPreferenceValue(from) ?: return@forEach
                // A value already learned for the corrected board is kept.
                if (readPreferenceValue(to) == null && com.valoser.futacha.shared.classic.isValidCompatPreference(to, value)) putPreference(to, value)
                delete("compat_preference", "key=?", arrayOf(from))
            }
    }

    private fun ClassicSql.upsertBoard(board: ClassicBoard) {
        val values = board.toValues()
        if (update("compat_board", values, "board_key=?", arrayOf(board.key)) == 0) {
            insertOrThrow("compat_board", null, values)
        }
    }

    /** 12-S6 (design §2-1, §2-2): once the boards are on the table, only the compatibility list's rows are its boards. */
    private val listedBoardsOnly: String? get() = if (boardsOnTable) "compat_listed = 1" else null

    private fun ClassicSql.requireBoardCapacity() {
        val count = simpleQueryForLong("SELECT COUNT(*) FROM compat_board" + (listedBoardsOnly?.let { " WHERE $it" } ?: ""))
        require(count <= MAX_COMPAT_BOARDS) { "登録できる板は${MAX_COMPAT_BOARDS}件までです" }
    }

    private fun ClassicSql.readBoards(): List<ClassicBoard> = query(
        "compat_board",
        arrayOf("board_key", "name", "canonical_url", "original_url", "sort_order"),
        listedBoardsOnly,
        null,
        null,
        null,
        "sort_order ASC, board_key ASC",
        (MAX_COMPAT_BOARDS + 1).toString()
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(ClassicBoard(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getInt(4)))
            }
        }.also { boards ->
            require(boards.size <= MAX_COMPAT_BOARDS) { "保存済みの板が上限を超えています" }
        }
    }

    /**
     * Settings are read before the per-thread/per-board markers
     * ([TRANSIENT_PREFERENCE_SQL]). Sharing one `key ASC` limit let
     * accumulated markers push real settings out of the result silently.
     * [totalLimit] keeps a backup within its 4096-entry import limit.
     */
    private fun ClassicSql.readPreferences(
        totalLimit: Int = MAX_COMPAT_PREFERENCES + MAX_COMPAT_TRANSIENT_PREFERENCES,
        watchOnTable: Boolean = watchResultsOnTable == true
    ): Map<String, String> {
        val settingsLimit = minOf(MAX_COMPAT_PREFERENCES, totalLimit)
        val settingsRows = readPreferenceRows(
            filter = "NOT $TRANSIENT_PREFERENCE_SQL",
            orderBy = "key ASC",
            limit = settingsLimit
        )
        // 12-S4 (design part 2, 5-2): the patrol results on their table count as the rows they were - in the key order
        // and the limit - so what the screens and the backup read (and the backup's room for the temporary rows) stays.
        val settings = if (watchOnTable) {
            ClassicWatchResultRows.merge(unrecorded(), settingsRows, settingsLimit, MAX_COMPAT_PREFERENCE_VALUE_CHARS)
        } else settingsRows
        if (settings.size >= MAX_COMPAT_PREFERENCES) {
            Logger.w("AndroidCompatibilityStore", "More than $MAX_COMPAT_PREFERENCES compatibility settings; the rest are not read")
        }
        val transientLimit = minOf(MAX_COMPAT_TRANSIENT_PREFERENCES, totalLimit - settings.size)
        if (transientLimit <= 0) return settings
        // Newest first: a full budget leaves out the oldest markers.
        return settings + readPreferenceRows(
            filter = TRANSIENT_PREFERENCE_SQL,
            orderBy = "rowid DESC",
            limit = transientLimit
        )
    }

    private fun ClassicSql.upsertTab(tab: ClassicTab) {
        val values = ContentValues().apply {
            put("tab_key", tab.key)
            put("canonical_url", tab.canonicalUrl)
            put("original_url", tab.originalUrl)
            put("board_key", tab.boardKey)
            put("board_name", tab.boardName)
            put("thread_no", tab.threadNo)
            put("title", tab.title)
            put("thumbnail_url", tab.thumbnailUrl)
            put("reply_count", tab.replyCount)
            put("checked_reply_count", tab.checkedReplyCount)
            put("is_dead", tab.isDead.asInt())
            put("is_isolated", tab.isIsolated.asInt())
            put("is_exploded", tab.isExploded.asInt())
            put("is_old", tab.isOld.asInt())
            put("favorite", tab.favorite.asInt())
            put("inserted_at", tab.insertedAtEpochMillis)
            put("content_updated_at", tab.contentUpdatedAtEpochMillis)
            put("scroll_anchor_json", json.encodeToString(anchorSerializer, tab.scrollAnchor))
            put("snapshot_revision", tab.snapshotRevision)
            put("is_deleted", tab.isDeleted.asInt())
            put("refresh_on_activation", tab.refreshOnActivation.asInt())
        }
        if (update("compat_tab", values, "tab_key=?", arrayOf(tab.key)) == 0) {
            insertOrThrow("compat_tab", null, values)
        }
    }

    private fun ClassicSql.readTabs(limit: Int = MAX_COMPAT_TAB_READ_ROWS): List<ClassicTab> = query(
        "compat_tab",
        TAB_COLUMNS,
        null,
        null,
        null,
        null,
        "inserted_at DESC, tab_key ASC",
        limit.toString()
    ).use { cursor ->
        // compat_tab.tab_key is a primary key in current schemas, but keep
        // the Flow contract defensive for databases created by an older
        // build or restored from a malformed backup. Compose selectors use
        // this key directly and must never receive duplicates.
        buildList { while (cursor.moveToNext()) add(cursor.toTab()) }
            .distinctBy(ClassicTab::key)
    }

    private fun ClassicSql.readTab(tabKey: String): ClassicTab? = query(
        "compat_tab", TAB_COLUMNS, "tab_key=?", arrayOf(tabKey), null, null, null, "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.toTab() else null }

    private fun Cursor.toTab(): ClassicTab = ClassicTab(
        key = getString(0),
        canonicalUrl = getString(1),
        originalUrl = getString(2),
        boardKey = getString(3),
        boardName = getString(4),
        threadNo = getString(5),
        title = getString(6),
        thumbnailUrl = getNullableString(7),
        replyCount = getInt(8),
        checkedReplyCount = getInt(9),
        isDead = getInt(10) != 0,
        isIsolated = getInt(11) != 0,
        isExploded = getInt(12) != 0,
        isOld = getInt(13) != 0,
        favorite = getInt(14) != 0,
        insertedAtEpochMillis = getLong(15),
        contentUpdatedAtEpochMillis = getLong(16),
        scrollAnchor = runCatching { json.decodeFromString(anchorSerializer, getString(17)) }.getOrDefault(ScrollAnchor()),
        snapshotRevision = getLong(18),
        isDeleted = getInt(19) != 0,
        refreshOnActivation = getInt(20) != 0
    )

    private fun ClassicSql.trimTabs(extraExempt: Set<String> = emptySet()): Set<String> {
        val trimmed = planTabTrim(extraExempt)
        if (trimmed.isEmpty()) return emptySet()
        val attachmentLocators = trimmed.mapNotNullTo(mutableSetOf()) { readDraft(it)?.attachmentUri }
        trimmed.forEach { deleteTabAndRetainSnapshot(it, TabDraftFate.NothingUnsent) }
        return attachmentLocators
    }

    /**
     * The tabs [trimTabs] takes now, decided over every row (not only the ones the screens read). The rule takes the
     * oldest first and counts the exempt and the rows over all the tabs, so it is never decided from part of them: the
     * rows are read newest first, and with more than [tabTrimReadRows] the oldest were never read, so a trim of the rows
     * read would take tabs the rule keeps while older ones stay. Then nothing is trimmed (CLAUDE.md, ownership 4: refuse
     * the whole when the whole cannot be checked); the screens read only the newest rows anyway.
     */
    private fun ClassicSql.planTabTrim(extraExempt: Set<String> = emptySet()): Set<String> {
        val tabs = readTabs(limit = tabTrimReadRows + 1)
        if (tabs.size > tabTrimReadRows) {
            Logger.w("AndroidCompatibilityStore", "More than $tabTrimReadRows tab rows: the tab trim waits (it cannot see them all)")
            return emptySet()
        }
        // The shared rule of the four modes (plan B4, same as iOS and desktop): stars, the active tab, the modes' own
        // rows and the tabs a screen holds stay, and only the others decide. The trimmed tabs are not a close: no
        // closed-tab record, and the reconciliation finds nothing of them in the modes' rows.
        val preferences = readPreferences()
        // A tab holding an unsent draft stays too: the trim is not the person's close and keeps no record to undo.
        val exempt = com.valoser.futacha.shared.classic.classicTabTrimExemptKeys(
            readWorkspace().activeTabKey, preferences, readBoards(), screenHeldTabs.keys() + extraExempt
        ) + readTabKeysHoldingUnsentDrafts()
        return com.valoser.futacha.shared.classic.planSharedTabTrim(
            tabs, exempt, com.valoser.futacha.shared.classic.classicSharedTabLimit(preferences), readAllTabViews())
    }

    private fun ClassicSql.upsertHistory(entry: ClassicHistoryEntry) {
        if (historyOnTable) return ClassicHistoryRows.upsert(this, entry, json.encodeToString(anchorSerializer, entry.scrollAnchor))
        val values = ContentValues().apply {
            put("canonical_url", entry.canonicalUrl)
            put("original_url", entry.originalUrl)
            put("board_key", entry.boardKey)
            put("board_name", entry.boardName)
            put("thread_no", entry.threadNo)
            put("title", entry.title)
            put("thumbnail_url", entry.thumbnailUrl)
            put("reply_count", entry.replyCount)
            put("content_updated_at", entry.contentUpdatedAtEpochMillis)
            put("last_visited_at", entry.lastVisitedEpochMillis)
            put("scroll_anchor_json", json.encodeToString(anchorSerializer, entry.scrollAnchor))
        }
        if (update("compat_history", values, "canonical_url=?", arrayOf(entry.canonicalUrl)) == 0) {
            insertOrThrow("compat_history", null, values)
        }
    }

    private fun ClassicSql.readHistory(limit: Int? = HISTORY_LIMIT_TRIGGER + 1): List<ClassicHistoryEntry> = if (historyOnTable) {
        ClassicHistoryRows.read(this, limit) { entry, payload ->
            entry.copy(scrollAnchor = payload?.let { runCatching { json.decodeFromString(anchorSerializer, it) }.getOrNull() } ?: ScrollAnchor())
        }
    } else query(
        "compat_history",
        arrayOf("canonical_url", "original_url", "board_key", "board_name", "thread_no", "title", "thumbnail_url", "reply_count", "content_updated_at", "scroll_anchor_json", "last_visited_at"),
        null,
        null,
        null,
        null,
        "last_visited_at DESC, canonical_url ASC",
        limit?.toString()
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    ClassicHistoryEntry(
                        canonicalUrl = cursor.getString(0),
                        originalUrl = cursor.getString(1),
                        boardKey = cursor.getString(2),
                        boardName = cursor.getString(3),
                        threadNo = cursor.getString(4),
                        title = cursor.getString(5),
                        thumbnailUrl = cursor.getNullableString(6),
                        replyCount = cursor.getInt(7),
                        contentUpdatedAtEpochMillis = cursor.getLong(8),
                        lastVisitedEpochMillis = cursor.getLong(10),
                        scrollAnchor = runCatching { json.decodeFromString(anchorSerializer, cursor.getString(9)) }.getOrDefault(ScrollAnchor())
                    )
                )
            }
        }
    }

    /** The rows [trimHistory] keeps: it deletes the oldest by (last_visited_at, canonical_url). */
    private fun retainedAfterHistoryTrim(entries: List<ClassicHistoryEntry>): List<ClassicHistoryEntry> =
        if (entries.size <= HISTORY_LIMIT_TRIGGER) entries else entries.sortedWith(
            compareByDescending<ClassicHistoryEntry> { it.lastVisitedEpochMillis }.thenByDescending { it.canonicalUrl }
        ).take(HISTORY_LIMIT_AFTER_TRIM)

    /** One URL's or several URLs' rows (`delete("compat_history", "canonical_url=?")`); on the table their values come off. */
    private fun ClassicSql.deleteHistoryRows(canonicalUrls: List<String>) {
        if (historyOnTable) {
            ClassicHistoryRows.release(this, canonicalUrls)
        } else {
            canonicalUrls.forEach { delete("compat_history", "canonical_url=?", arrayOf(it)) }
        }
    }

    private fun ClassicSql.deleteAllHistoryRows() {
        if (historyOnTable) ClassicHistoryRows.releaseAll(this) else delete("compat_history", null, null)
    }

    private fun ClassicSql.trimHistory() {
        if (historyOnTable) return ClassicHistoryRows.trim(this, HISTORY_LIMIT_TRIGGER, HISTORY_LIMIT_AFTER_TRIM)
        val count = longForQuery("SELECT COUNT(*) FROM compat_history").coerceAtLeast(0L)
        if (count <= HISTORY_LIMIT_TRIGGER.toLong()) return
        execSQL(
            "DELETE FROM compat_history WHERE canonical_url IN (SELECT canonical_url FROM compat_history ORDER BY last_visited_at ASC, canonical_url ASC LIMIT ?)",
            arrayOf((count - HISTORY_LIMIT_AFTER_TRIM.toLong()).coerceAtLeast(0L))
        )
    }

    private fun ClassicSql.updateWorkspace(record: ClassicWorkspaceRecord) {
        val values = ContentValues().apply {
            put("singleton_id", 1)
            put("active_tab_key", record.activeTabKey)
            put("catalog_host_board_key", record.catalogHostBoardKey)
            put("main_selector_open", record.mainSelectorOpen.asInt())
            put("catalog_selector_open", record.catalogSelectorOpen.asInt())
            put("thread_selector_open", record.threadSelectorOpen.asInt())
            put("selector_presentation", record.selectorPresentation.name)
            put("generation", record.generation)
        }
        if (update("compat_workspace", values, "singleton_id=1", null) == 0) {
            insertOrThrow("compat_workspace", null, values)
        }
    }
}

private data class AttachmentCleanupMutation<T>(
    val value: T,
    val candidates: Set<String> = emptySet(),
    val retained: Set<String> = emptySet()
)

private fun List<ClosedTabBatch>.attachmentLocators(): Set<String> =
    flatMapTo(mutableSetOf()) { batch ->
        batch.tabs.mapNotNull { closed -> closed.draft?.attachmentUri }
    }

/** compat_metadata rows `draft_mirror:<profile>:<tab key>`: what a mode last wrote into a shared draft (no backup carries them). */
private const val DRAFT_MIRROR_KEY_PREFIX = "draft_mirror:"

/** The generation of the archive reports' switch ([ArchiveReportTicket]), in compat_metadata: no backup carries it. */
private const val ARCHIVE_REPORT_GENERATION_KEY = "archive_report.switch_generation"
