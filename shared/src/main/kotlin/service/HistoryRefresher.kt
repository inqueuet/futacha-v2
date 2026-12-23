package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.network.BoardsOfRows
import com.valoser.futacha.shared.util.cleanUpBestEffort
import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.NetworkException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.state.historyEntryIdentity
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.ExperimentalTime
import kotlin.time.Clock
import com.valoser.futacha.shared.repo.SiteRefreshPause

private const val HISTORY_REFRESH_TAG = "HistoryRefresher"
private const val SKIP_THREAD_TTL_MILLIS = 12 * 60 * 60 * 1000L
// Deliberately shorter than one HTTP attempt (35 s): the background run has a
// fixed budget and one hung thread must not use it up. A fast failure still
// leaves time for a retry inside this budget.
private const val DEFAULT_THREAD_FETCH_TIMEOUT_MILLIS = 30_000L
private const val DEFAULT_MAX_AUTO_SAVES_PER_REFRESH = 5
private const val HISTORY_FLUSH_MAX_RETRIES = 5
private const val HISTORY_FLUSH_RETRY_DELAY_MILLIS = 250L
private const val HISTORY_FLUSH_RETRY_MAX_DELAY_MILLIS = 2_000L
private const val AUTO_SAVE_THREAD_TIMEOUT_MILLIS = 90_000L
private const val ERROR_STAGE_HISTORY_FLUSH = "history_flush"
private const val ERROR_STAGE_ARCHIVE_LOOKUP = "archive_lookup"
private const val ERROR_STAGE_THREAD_REFRESH = "thread_refresh"
private const val ERROR_STAGE_REFRESH_ABORT = "refresh_abort"
private const val ERROR_STAGE_REFRESH_FATAL = "refresh_fatal"
private const val AUTO_SAVE_DRAIN_TIMEOUT_MILLIS = 5_000L
private const val AUTO_SAVE_CANCEL_JOIN_TIMEOUT_MILLIS = 5_000L
private const val THREAD_REFRESH_EARLY_ABORT_MIN_ATTEMPTS = 25
private const val THREAD_REFRESH_EARLY_ABORT_MIN_FAILURES = 20
private const val THREAD_REFRESH_EARLY_ABORT_FAILURE_RATE = 0.8f
private const val ARCHIVE_LOOKUP_EARLY_ABORT_MIN_ATTEMPTS = 30
private const val ARCHIVE_LOOKUP_EARLY_ABORT_MIN_FAILURES = 20
private const val ARCHIVE_LOOKUP_EARLY_ABORT_FAILURE_RATE = 0.85f
private const val STATE_SNAPSHOT_READ_TIMEOUT_MILLIS = 10_000L
private const val ABORT_FLUSH_TIMEOUT_MILLIS = 5_000L
/**
 * Default time budget of a window-limited (background) run: the Android worker
 * gives the history refresh about 4 of its 6 minutes. Threads that could not
 * finish inside it are left for the next run instead of being cut off.
 */
private const val DEFAULT_WINDOWED_RUN_BUDGET_MILLIS = 4L * 60_000L
private const val HISTORY_REFRESH_CURSOR_PATH = "private/history_refresh_cursor.json"
private const val HISTORY_REFRESH_CURSOR_MAX_BYTES = 16L * 1024L

/** Where the next window-limited run starts; kept across process restarts. */
@Serializable
private data class PersistedHistoryRefreshCursor(
    val index: Int = 0,
    /** The entry at [index] when saved; found again if newer history moved it. */
    val identity: String? = null
)

/**
 * Headless use case to refresh history entries without tying to Compose/UI.
 * Marks threads that returned 404/410 as auto-refresh disabled to avoid repeated
 * fetches, but does not delete entries from history.
 */
class HistoryRefresher(
    private val stateStore: AppStateStore,
    private val repository: BoardRepository,
    private val dispatcher: CoroutineDispatcher,
    private val autoSavedThreadRepository: SavedThreadRepository? = null,  // FIX: 自動保存チェック用
    private val httpClient: FutachaHttp? = null,
    private val fileSystem: FileSystem? = null,
    private val maxConcurrency: Int = 4,
    private val autoSaveMaxConcurrency: Int = 1,
    private val threadFetchTimeoutMillis: Long = DEFAULT_THREAD_FETCH_TIMEOUT_MILLIS,
    private val maxAutoSavesPerRefresh: Int = DEFAULT_MAX_AUTO_SAVES_PER_REFRESH,
    private val cursorNamespace: String? = null,
    /** True skips this run's auto-saves only (low free space); the history update itself still runs. */
    private val isStorageLowForAutoSave: () -> Boolean = AutoSaveStoragePolicy::isStorageLow
    // Caller owns repository lifecycle
) {
    class RefreshAlreadyRunningException :
        IllegalStateException("History refresh is already running")

    companion object {
        private val processRefreshMutex = Mutex()
    }

    private val refreshMutex = Mutex()
    private val skipThreadIds = MutableStateFlow<Map<HistoryRefreshKey, Long>>(emptyMap())
    private val archiveSearchJson = Json { ignoreUnknownKeys = true }
    private val effectiveThreadFetchTimeoutMillis = threadFetchTimeoutMillis.coerceAtLeast(1_000L)
    private var historyRefreshCursor = 0
    private val historyRefreshCursorPath = cursorNamespace?.let {
        require(it.matches(Regex("[a-zA-Z0-9_-]{1,40}")))
        "private/history_refresh_cursor_$it.json"
    } ?: HISTORY_REFRESH_CURSOR_PATH
    private var historyRefreshCursorLoaded = false
    private var persistedHistoryRefreshCursor: PersistedHistoryRefreshCursor? = null
    private val threadValidators = HistoryThreadValidatorCache()

    // FIX: エラー状態を公開
    private val _lastRefreshError = MutableStateFlow<RefreshError?>(null)
    val lastRefreshError: StateFlow<RefreshError?> = _lastRefreshError.asStateFlow()

    data class RefreshError(
        val errorCount: Int,
        val totalThreads: Int,
        val timestamp: Long,
        val errors: List<ErrorDetail>,
        val stageCounts: Map<String, Int> = emptyMap()
    )

    data class ErrorDetail(
        val threadId: String,
        val message: String,
        val stage: String = ERROR_STAGE_THREAD_REFRESH
    )

    /**
     * How a run that ended normally went: of the [totalThreads] it was to ask, [failedThreads] could not be read and
     * [notReached] got no answer (the time ran out before them, or あいもげ did not answer for them). The rows a run's
     * thread limit leaves to the next run are not in it.
     */
    data class RefreshResult(val totalThreads: Int, val failedThreads: Int, val notReached: Int)

    /**
     * Refreshes the history rows. Fails when no thread could be read; a run that read only some ends normally, and its
     * [RefreshResult] says how many are left as they were (it used to be found only in [lastRefreshError], and a run
     * with failures was told as if every thread had been refreshed).
     */
    @OptIn(ExperimentalTime::class)
    suspend fun refresh(
        boardsSnapshot: List<BoardSummary>? = null,
        historySnapshot: List<ThreadHistoryEntry>? = null,
        autoSaveBudgetMillis: Long? = null,
        maxThreadsPerRun: Int? = null,
        maxAutoSavesPerRun: Int? = null,
        threadFetchTimeoutMillisOverride: Long? = null,
        /**
         * No thread fetch starts once less than one fetch timeout of this budget
         * remains. Defaults to [DEFAULT_WINDOWED_RUN_BUDGET_MILLIS] for runs limited
         * by [maxThreadsPerRun]; unlimited otherwise.
         */
        runBudgetMillis: Long? = null,
        /** あいもげ `summary` requests of this run ([AIMOGE_SUMMARY_REQUESTS_LONG] / [AIMOGE_SUMMARY_REQUESTS_SHORT]). */
        aimogeSummaryRequestLimit: Int = AIMOGE_SUMMARY_REQUESTS_LONG,
        historyCommitGate: suspend (commit: suspend () -> Unit) -> Boolean = { commit ->
            commit()
            true
        },
        autoSaveCommitGate: suspend (commit: suspend () -> Unit) -> Boolean = { commit ->
            commit()
            true
        }
    ): RefreshResult = withContext(dispatcher) {
        val processLocked = processRefreshMutex.tryLock()
        if (!processLocked) {
            throw RefreshAlreadyRunningException()
        }
        val locked = refreshMutex.tryLock()
        if (!locked) {
            processRefreshMutex.unlock()
            Logger.w(HISTORY_REFRESH_TAG, "Refresh skipped: another refresh is already running")
            throw RefreshAlreadyRunningException()
        }
        var totalThreadsInRun = 0
        var publishedDetailedError = false
        var flushOnExit: (suspend (Boolean) -> Boolean)? = null
        var rewindCursorOnAbort: (suspend () -> Unit)? = null
        var autoSaveParentJob: Job? = null
        try {
            // When this run learned which rows exist: before the history is read. An auto-save is indexed only when no
            // deletion of its row (or clear) came after this, so a row deleted while its thread was fetched or saved
            // never comes back (the deletion records its time after the row is gone).
            val historyKnownSince = Clock.System.now().toEpochMilliseconds()
            val boards = boardsSnapshot ?: withTimeoutOrNull(STATE_SNAPSHOT_READ_TIMEOUT_MILLIS) {
                stateStore.readBoards()
            } ?: throw IllegalStateException("Timed out while reading board snapshot")
            val boardsOfRows = BoardsOfRows(boards)
            val readHistory: suspend () -> List<ThreadHistoryEntry> = {
                withTimeoutOrNull(STATE_SNAPSHOT_READ_TIMEOUT_MILLIS) { stateStore.readHistory() }
                    ?: throw IllegalStateException("Timed out while reading history snapshot")
            }
            val autoSavesAsked = autoSavedThreadRepository != null && autoSaveBudgetMillis != 0L &&
                (maxAutoSavesPerRun ?: maxAutoSavesPerRefresh) > 0
            val storedHistory = when {
                historySnapshot == null -> readHistory()
                // A list read earlier by the caller may hold rows deleted before this run: only those still there.
                autoSavesAsked -> historyRowsStillPresent(
                    requested = historySnapshot,
                    current = readHistory(),
                    boards = boardsOfRows,
                )
                else -> historySnapshot
            }
            val refreshStartedAt = Clock.System.now().toEpochMilliseconds()
            val autoSaveDeadline = autoSaveBudgetMillis?.let { refreshStartedAt + it }
            val effectiveMaxAutoSavesPerRefresh =
                maxAutoSavesPerRun ?: maxAutoSavesPerRefresh
            val runThreadFetchTimeoutMillis = threadFetchTimeoutMillisOverride
                ?.coerceAtLeast(1_000L)
                ?: effectiveThreadFetchTimeoutMillis
            if (storedHistory.isEmpty()) return@withContext RefreshResult(0, 0, 0)
            // Rows an earlier archive refresh pointed at the archive's board go back on their own
            // (L90), in the store and in this run's copy, whose updates would write it back.
            val fullHistory = storedHistory.map { repairArchiveRewrittenHistoryBoard(it, boardsOfRows) }
            if (fullHistory != storedHistory) {
                runSuspendCatchingPreservingCancellation {
                    historyCommitGate {
                        stateStore.updateHistory { rows ->
                            rows.map { repairArchiveRewrittenHistoryBoard(it, boardsOfRows) }
                        }
                    }
                }.onFailure { error ->
                    Logger.w(HISTORY_REFRESH_TAG, "Could not repair archive board addresses: ${error.message}")
                }
            }
            val activeHistoryKeys = fullHistory
                .mapTo(mutableSetOf()) { entry ->
                    buildHistoryRefreshKey(entry, boardsOfRows)
                }
            skipThreadIds.update { existing ->
                existing.filter { (key, skippedAtMillis) ->
                    key in activeHistoryKeys &&
                        (refreshStartedAt - skippedAtMillis) < SKIP_THREAD_TTL_MILLIS
                }
            }
            // あいもげ rows go on their own flow (summary); the Futaba window, its cursor and its order count the
            // Futaba rows only, exactly as without あいもげ rows.
            val aimogeTargets = aimogeHistoryTargets(fullHistory)
            val futabaHistory = if (aimogeTargets.isEmpty() && fullHistory.none { isAimogeHistoryRow(it) }) fullHistory
                else fullHistory.filterNot { isAimogeHistoryRow(it) }
            loadHistoryRefreshCursorIfNeeded(futabaHistory)
            val history = selectHistoryWindow(
                history = futabaHistory,
                maxThreadsPerRun = maxThreadsPerRun,
                boards = boardsOfRows,
                nowMillis = refreshStartedAt
            )
            totalThreadsInRun = history.size
            if (history.isEmpty() && aimogeTargets.isEmpty()) return@withContext RefreshResult(0, 0, 0)

            val effectiveMaxConcurrency = maxConcurrency.coerceAtLeast(1)
            val semaphore = Semaphore(effectiveMaxConcurrency)
            val autoSaveSemaphore = Semaphore(autoSaveMaxConcurrency.coerceAtLeast(1))
            val scopedAutoSaveJob = SupervisorJob(coroutineContext[Job])
            autoSaveParentJob = scopedAutoSaveJob
            val autoSaveScope = CoroutineScope(coroutineContext + scopedAutoSaveJob)
            val autoSaveService = if (
                httpClient != null &&
                fileSystem != null &&
                autoSavedThreadRepository != null &&
                !isStorageLowForAutoSave().also { low ->
                    if (low) Logger.w(HISTORY_REFRESH_TAG, "Free space is low; skipping auto-saves in this refresh")
                }
            ) {
                ThreadSaveService(httpClient, fileSystem)
            } else {
                null
            }
            val threadRefreshAbortThreshold = scaledHistoryRefreshAbortThreshold(
                label = "thread refresh",
                runSize = history.size,
                maxMinAttempts = THREAD_REFRESH_EARLY_ABORT_MIN_ATTEMPTS,
                maxMinFailures = THREAD_REFRESH_EARLY_ABORT_MIN_FAILURES,
                failureRateThreshold = THREAD_REFRESH_EARLY_ABORT_FAILURE_RATE
            )
            val archiveLookupAbortThreshold = scaledHistoryRefreshAbortThreshold(
                label = "archive lookup",
                runSize = history.size,
                maxMinAttempts = ARCHIVE_LOOKUP_EARLY_ABORT_MIN_ATTEMPTS,
                maxMinFailures = ARCHIVE_LOOKUP_EARLY_ABORT_MIN_FAILURES,
                failureRateThreshold = ARCHIVE_LOOKUP_EARLY_ABORT_FAILURE_RATE
            )
            val effectiveRunBudgetMillis = runBudgetMillis
                ?: DEFAULT_WINDOWED_RUN_BUDGET_MILLIS.takeIf { maxThreadsPerRun != null }
            val fetchStartDeadline = effectiveRunBudgetMillis?.let { budget ->
                refreshStartedAt + budget.coerceAtLeast(0L) - runThreadFetchTimeoutMillis
            }
            val deferredForBudget = mutableListOf<ThreadHistoryEntry>()
            val deferredMutex = Mutex()
            // The window cursor moved past the whole window before any fetch. A
            // run cut off (BGTask expiry, timeout) or aborted moves it back to the
            // first thread it did not finish, so those are not skipped for a cycle.
            val finishedIdentities = HashSet<String>()
            rewindCursorOnAbort = {
                val unfinished = deferredMutex.withLock {
                    val deferredIdentities = deferredForBudget.mapTo(HashSet()) { historyEntryIdentity(it) }
                    history.filter { entry ->
                        val identity = historyEntryIdentity(entry)
                        identity !in finishedIdentities || identity in deferredIdentities
                    }
                }
                if (unfinished.isNotEmpty()) {
                    rewindHistoryRefreshCursor(futabaHistory, unfinished)
                }
            }
            val stats = HistoryRefreshRunStats()
            val errors = HistoryRefreshErrorTracker(
                maxErrorsToTrack = 100
            )
            val updates = HistoryRefreshUpdateBuffer(
                tag = HISTORY_REFRESH_TAG,
                maxUpdatesToAccumulate = 1000,
                maxFlushRetries = HISTORY_FLUSH_MAX_RETRIES,
                flushRetryDelayMillis = HISTORY_FLUSH_RETRY_DELAY_MILLIS,
                flushRetryMaxDelayMillis = HISTORY_FLUSH_RETRY_MAX_DELAY_MILLIS,
                commitHistoryEntries = { entries ->
                    historyCommitGate { stateStore.mergeHistoryEntries(entries) }
                },
                recordError = errors::record,
                onFlushFailure = stats::recordHardFailure
            )

            // FIX: Process in batches to avoid creating thousands of coroutines at once
            // This prevents memory spikes when history size is large.
            // Keep it close to effective concurrency to reduce queued coroutine buildup.
            val batchSize = (effectiveMaxConcurrency * 2).coerceIn(1, 10)
            flushOnExit = { force -> updates.flush(force, ERROR_STAGE_HISTORY_FLUSH) }
            val runProcessor = HistoryRefreshRunProcessor(
                stateStore = stateStore,
                repository = repository,
                httpClient = httpClient,
                archiveSearchJson = archiveSearchJson,
                fetchSemaphore = semaphore,
                autoSaveSemaphore = autoSaveSemaphore,
                autoSaveScope = autoSaveScope,
                autoSaveService = autoSaveService,
                autoSavedThreadRepository = autoSavedThreadRepository,
                autoSaveFileSystem = fileSystem,
                autoSaveCommitGate = autoSaveCommitGate,
                skipThreadIds = skipThreadIds,
                refreshStartedAt = refreshStartedAt,
                historyKnownSince = historyKnownSince,
                skipThreadTtlMillis = SKIP_THREAD_TTL_MILLIS,
                fetchTimeoutMillis = runThreadFetchTimeoutMillis,
                autoSaveThreadTimeoutMillis = AUTO_SAVE_THREAD_TIMEOUT_MILLIS,
                autoSaveDeadline = autoSaveDeadline,
                maxAutoSavesPerRefresh = effectiveMaxAutoSavesPerRefresh,
                threadRefreshAbortThreshold = threadRefreshAbortThreshold,
                archiveLookupAbortThreshold = archiveLookupAbortThreshold,
                stats = stats,
                errors = errors,
                updates = updates,
                threadRefreshStage = ERROR_STAGE_THREAD_REFRESH,
                archiveLookupStage = ERROR_STAGE_ARCHIVE_LOOKUP,
                refreshAbortStage = ERROR_STAGE_REFRESH_ABORT,
                tag = HISTORY_REFRESH_TAG,
                threadValidators = threadValidators,
                fetchStartDeadline = fetchStartDeadline,
                onDeferredForBudget = { entry -> deferredMutex.withLock { deferredForBudget += entry } }
            )

            val aimogeNotReached = supervisorScope {
                // Started with the stage, outside the Futaba semaphore: the first あいもげ summary goes out however
                // many Futaba rows there are.
                val aimogeJob = if (aimogeTargets.isEmpty()) null else async {
                    refreshAimogeRows(
                        targets = aimogeTargets,
                        requestLimit = aimogeSummaryRequestLimit,
                        requestTimeoutMillis = runThreadFetchTimeoutMillis,
                        fetchStartDeadline = fetchStartDeadline,
                        historyCommitGate = historyCommitGate
                    )
                }
                var batchStart = 0
                while (batchStart < history.size) {
                    val batchEndExclusive = minOf(batchStart + batchSize, history.size)
                    val batch = history.subList(batchStart, batchEndExclusive)
                    val batchJobs = batch.map { entry ->
                        async {
                            runProcessor.processEntry(
                                entry = entry,
                                boards = boardsOfRows
                            )
                            deferredMutex.withLock { finishedIdentities += historyEntryIdentity(entry) }
                        }
                    }
                    try {
                        batchJobs.forEach { it.await() } // Wait for current batch to complete
                    } catch (error: Throwable) {
                        batchJobs.forEach { it.cancel() }
                        throw error
                    }

                    // 定期的にupdatesをフラッシュしてメモリ使用量を制限
                    val batchFlushSucceeded = updates.flush(
                        force = false,
                        failureStage = ERROR_STAGE_HISTORY_FLUSH
                    )
                    if (!batchFlushSucceeded) {
                        throw NetworkException("Failed to persist intermediate history updates")
                    }
                    batchStart = batchEndExclusive
                    yield()
                }
                aimogeJob?.await() ?: 0
            }

            val deferred = deferredMutex.withLock { deferredForBudget.toList() }
            if (deferred.isNotEmpty()) {
                Logger.w(
                    HISTORY_REFRESH_TAG,
                    "Run budget reached; leaving ${deferred.size} thread(s) for the next refresh"
                )
                rewindHistoryRefreshCursor(futabaHistory, deferred)
            }

            val autoSaveChildren = scopedAutoSaveJob.children.toList()
            if (autoSaveChildren.isNotEmpty()) {
                val drainTimeoutMillis = autoSaveDeadline
                    ?.let { deadline -> deadline - Clock.System.now().toEpochMilliseconds() }
                    ?.coerceAtLeast(0L)
                    ?: AUTO_SAVE_DRAIN_TIMEOUT_MILLIS
                val drained = if (drainTimeoutMillis > 0L) {
                    withTimeoutOrNull(drainTimeoutMillis) {
                        autoSaveChildren.joinAll()
                        true
                    } ?: false
                } else {
                    false
                }
                if (!drained) {
                    Logger.w(
                        HISTORY_REFRESH_TAG,
                        "Cancelling ${autoSaveChildren.size} unfinished auto-save job(s) after refresh drain timeout"
                    )
                    autoSaveChildren.forEach { it.cancel() }
                    // Cancellation is only a request. Wait for finally blocks
                    // (staging cleanup/index rollback) before refresh() returns,
                    // otherwise a history deletion can race an old auto-save.
                    withContext(NonCancellable) {
                        withTimeoutOrNull(AUTO_SAVE_CANCEL_JOIN_TIMEOUT_MILLIS) {
                            autoSaveChildren.joinAll()
                        }
                    }
                }
            }

            val finalFlushSucceeded = updates.flush(
                force = true,
                failureStage = ERROR_STAGE_HISTORY_FLUSH
            )
            if (!finalFlushSucceeded) {
                throw NetworkException("Failed to persist refreshed history updates")
            }

            // FIX: エラー情報をより詳細に記録
            val errorsSnapshot = errors.snapshot()
            if (errorsSnapshot.isNotEmpty()) {
                val errorRate = com.valoser.futacha.shared.util.wholePercent(errorsSnapshot.size.toDouble() / history.size)
                val refreshError = buildHistoryRefreshError(
                    totalThreads = history.size,
                    details = errorsSnapshot
                )
                _lastRefreshError.update { refreshError }
                publishedDetailedError = true

                // FIX: エラー率が高い場合は警告レベルを上げる
                if (errorRate > 50) {
                    Logger.e(
                        HISTORY_REFRESH_TAG,
                        "History refresh completed with HIGH error rate: ${errorsSnapshot.size}/${history.size} ($errorRate%), stages=${refreshError.stageCounts}"
                    )
                } else {
                    Logger.w(
                        HISTORY_REFRESH_TAG,
                        "History refresh completed with ${errorsSnapshot.size}/${history.size} errors ($errorRate%), stages=${refreshError.stageCounts}"
                    )
                }
            } else {
                _lastRefreshError.update { null }
                publishedDetailedError = false
                Logger.i(HISTORY_REFRESH_TAG, "History refresh completed successfully for ${history.size} threads")
            }

            val statsSnapshot = stats.snapshot()
            if (
                statsSnapshot.attemptedCount > 0 &&
                statsSnapshot.successfulCount == 0 &&
                statsSnapshot.hardFailureCount > 0
            ) {
                throw NetworkException(
                    "History refresh failed for all ${statsSnapshot.attemptedCount} attempted threads"
                )
            }
            RefreshResult(
                totalThreads = history.size + aimogeTargets.size,
                failedThreads = errorsSnapshot.size,
                notReached = deferred.size + aimogeNotReached
            )
        } catch (e: CancellationException) {
            cleanUpAfter(e) {
                rewindCursorOnAbort?.invoke()
                bestEffortHistoryRefreshFlushOnAbort(
                    flush = flushOnExit,
                    reason = "cancelled",
                    abortFlushTimeoutMillis = ABORT_FLUSH_TIMEOUT_MILLIS,
                    tag = HISTORY_REFRESH_TAG
                )
            }
            throw e
        } catch (error: Throwable) {
            cleanUpAfter(error) { rewindCursorOnAbort?.invoke() }
            cleanUpAfter(error) { bestEffortHistoryRefreshFlushOnAbort(
                flush = flushOnExit,
                reason = "failed: ${error.message.orEmpty()}",
                abortFlushTimeoutMillis = ABORT_FLUSH_TIMEOUT_MILLIS,
                tag = HISTORY_REFRESH_TAG
            ) }
            if (!publishedDetailedError) {
                _lastRefreshError.update {
                    buildHistoryRefreshError(
                    totalThreads = totalThreadsInRun,
                    details = listOf(
                        ErrorDetail(
                            threadId = "refresh-fatal",
                            message = error.message ?: "History refresh failed",
                            stage = ERROR_STAGE_REFRESH_FATAL
                        )
                    )
                )
                }
            }
            Logger.e(HISTORY_REFRESH_TAG, "History refresh aborted by fatal error", error)
            throw error
        } finally {
            cleanUpBestEffort("the refresh cursor") { persistHistoryRefreshCursorIfChanged() }
            autoSaveParentJob?.let { job ->
                job.cancel()
                // Also cover refresh cancellation/fatal-error paths that exit
                // before the normal auto-save drain above.
                withContext(NonCancellable) {
                    withTimeoutOrNull(AUTO_SAVE_CANCEL_JOIN_TIMEOUT_MILLIS) {
                        job.join()
                    }
                }
            }
            if (locked) {
                refreshMutex.unlock()
            }
            if (processLocked) {
                processRefreshMutex.unlock()
            }
        }
    }

    private fun isAimogeHistoryRow(entry: ThreadHistoryEntry): Boolean =
        com.valoser.futacha.shared.site.boardSiteOf(entry.boardUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE

    /**
     * The あいもげ rows of this run: `summary` per board ([SiteRefreshRouter]), starting at the saved あいもげ cursor.
     * Each batch's changes are written as it arrives; the cursor is written after them. Failures never fail the run:
     * the answer is how many of [targets] no request answered for.
     */
    private suspend fun refreshAimogeRows(
        targets: List<Pair<ThreadHistoryEntry, SiteRefreshTarget>>,
        requestLimit: Int,
        requestTimeoutMillis: Long,
        fetchStartDeadline: Long?,
        historyCommitGate: suspend (commit: suspend () -> Unit) -> Boolean
    ): Int {
        try {
            SiteRefreshPause.load(fileSystem)
            val cursor = AimogeRefreshCursor.read(fileSystem, aimogeCursorPath)
            val ordered = rotateFrom(targets, cursor) { it.second.threadId }
            val entryById = ordered.associate { it.second.threadId to it.first }
            var committed = true
            val outcome = SiteRefreshRouter(repository, requestLimit, requestTimeoutMillis, fetchStartDeadline).run(
                ordered.map { it.second }
            ) { answers ->
                val now = Clock.System.now().toEpochMilliseconds()
                val changed = answers.mapNotNull { answer -> entryById[answer.threadId]?.let { aimogeHistoryUpdate(it, answer, now) } }
                if (changed.isNotEmpty() && !historyCommitGate { stateStore.mergeHistoryEntries(changed) }) committed = false
            }
            // Written only after the generation took the changes (a switched profile keeps the old cursor).
            if (committed) AimogeRefreshCursor.write(fileSystem, aimogeCursorPath, outcome.notVisited.firstOrNull()?.threadId)
            SiteRefreshPause.persist(fileSystem)
            return outcome.unanswered
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(HISTORY_REFRESH_TAG, "あいもげ history refresh failed: ${e::class.simpleName}")
            return targets.size
        }
    }

    private val aimogeCursorPath = cursorNamespace?.let { "private/aimoge_refresh_cursor_$it.json" } ?: AIMOGE_REFRESH_CURSOR_PATH

    fun close() {
        // Auto-save jobs are scoped to refresh() and cancel with the caller.
    }

    fun clearSkippedThreads() {
        skipThreadIds.update { emptyMap() }
    }

    fun clearLastError() {
        _lastRefreshError.update { null }
    }

    private fun isThreadSkipped(key: HistoryRefreshKey, nowMillis: Long): Boolean =
        isHistoryThreadSkipped(skipThreadIds, key, nowMillis, SKIP_THREAD_TTL_MILLIS)

    private fun selectHistoryWindow(
        history: List<ThreadHistoryEntry>,
        maxThreadsPerRun: Int?,
        boards: BoardsOfRows,
        nowMillis: Long
    ): List<ThreadHistoryEntry> {
        val selection = selectHistoryRefreshWindow(
            history = history,
            maxThreadsPerRun = maxThreadsPerRun,
            cursor = historyRefreshCursor
        ) { entry ->
            // Rows an older version made for a saved thread without its board are kept but never fetched (L29).
            if (entry.isAutoRefreshDisabled || com.valoser.futacha.shared.model.isSavedThreadPlaceholderUrl(entry.boardUrl)) {
                false
            } else {
                val key = buildHistoryRefreshKey(entry, boards)
                !isThreadSkipped(key, nowMillis)
            }
        }
        historyRefreshCursor = selection.nextCursor
        return selection.entries
    }

    /** The next run starts at the first entry this run left for lack of time. */
    private fun rewindHistoryRefreshCursor(
        fullHistory: List<ThreadHistoryEntry>,
        deferred: List<ThreadHistoryEntry>
    ) {
        val deferredIdentities = deferred.mapTo(HashSet()) { historyEntryIdentity(it) }
        val window = fullHistory.indices.map { offset ->
            (historyRefreshCursorBeforeRun + offset) % fullHistory.size
        }
        window.firstOrNull { index -> historyEntryIdentity(fullHistory[index]) in deferredIdentities }
            ?.let { historyRefreshCursor = it }
    }

    private var historyRefreshCursorBeforeRun = 0

    private suspend fun loadHistoryRefreshCursorIfNeeded(fullHistory: List<ThreadHistoryEntry>) {
        if (!historyRefreshCursorLoaded) {
            val fs = fileSystem
            if (fs != null) {
                persistedHistoryRefreshCursor = runSuspendCatchingPreservingCancellation {
                    if (!fs.exists(historyRefreshCursorPath)) return@runSuspendCatchingPreservingCancellation null
                    archiveSearchJson.decodeFromString(
                        PersistedHistoryRefreshCursor.serializer(),
                        fs.readStringWithin(historyRefreshCursorPath, HISTORY_REFRESH_CURSOR_MAX_BYTES).getOrThrow()
                    )
                }.onFailure { error ->
                    Logger.w(HISTORY_REFRESH_TAG, "Ignoring unreadable history refresh cursor: ${error.message}")
                }.getOrNull()
                persistedHistoryRefreshCursor?.let { saved ->
                    val byIdentity = saved.identity?.takeIf { it.isNotBlank() }?.let { identity ->
                        fullHistory.indexOfFirst { historyEntryIdentity(it) == identity }.takeIf { it >= 0 }
                    }
                    historyRefreshCursor = byIdentity ?: saved.index.coerceAtLeast(0)
                }
            }
            // Only once read: a run stopped before or during the read has no cursor of its own to keep.
            historyRefreshCursorLoaded = true
        }
        historyRefreshCursorBeforeRun = if (fullHistory.isEmpty()) 0 else {
            ((historyRefreshCursor % fullHistory.size) + fullHistory.size) % fullHistory.size
        }
        lastRunHistory = fullHistory
    }

    private var lastRunHistory: List<ThreadHistoryEntry> = emptyList()

    private suspend fun persistHistoryRefreshCursorIfChanged() {
        val fs = fileSystem ?: return
        // Never read: what is stored is not known, and 0 would be written over it.
        if (!historyRefreshCursorLoaded) return
        val history = lastRunHistory
        val identity = history.getOrNull(
            if (history.isEmpty()) 0 else ((historyRefreshCursor % history.size) + history.size) % history.size
        )?.let(::historyEntryIdentity)
        val next = PersistedHistoryRefreshCursor(index = historyRefreshCursor, identity = identity)
        if (next == persistedHistoryRefreshCursor) return
        withContext(NonCancellable) {
            runSuspendCatchingPreservingCancellation {
                fs.createDirectory(historyRefreshCursorPath.substringBeforeLast('/')).getOrThrow()
                fs.writeString(
                    historyRefreshCursorPath,
                    archiveSearchJson.encodeToString(PersistedHistoryRefreshCursor.serializer(), next)
                ).getOrThrow()
                persistedHistoryRefreshCursor = next
            }.onFailure { error ->
                Logger.w(HISTORY_REFRESH_TAG, "Failed to persist history refresh cursor: ${error.message}")
            }
        }
    }

}

/** The rows of [requested] that [current] still holds (same board and thread), in the order asked. */
internal fun historyRowsStillPresent(
    requested: List<ThreadHistoryEntry>,
    current: List<ThreadHistoryEntry>,
    boards: BoardsOfRows,
): List<ThreadHistoryEntry> {
    val present = current.mapTo(HashSet()) { buildHistoryRefreshKey(it, boards) }
    return requested.filter { buildHistoryRefreshKey(it, boards) in present }
}
