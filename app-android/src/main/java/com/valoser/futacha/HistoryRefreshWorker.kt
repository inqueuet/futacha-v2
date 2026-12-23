package com.valoser.futacha

import com.valoser.futacha.shared.util.cleanUpBestEffort
import com.valoser.futacha.shared.util.WorkQueue
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.ClassicForegroundNetworkPolicy
import com.valoser.futacha.shared.classic.PatrolCheck
import com.valoser.futacha.shared.classic.PatrolEnd
import com.valoser.futacha.shared.classic.patrolRetriesOf
import com.valoser.futacha.shared.classic.recordPatrolEnds
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.classic.parseCompatForegroundNetworkPolicy
import com.valoser.futacha.shared.classic.parseCompatWatchWords
import com.valoser.futacha.shared.classic.refreshCompatTabsInBackground
import com.valoser.futacha.shared.analytics.CrashReporter
import com.valoser.futacha.shared.analytics.analyticsFailureCategory
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.service.CatalogWatchAlertRefresher
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.service.HistoryRefreshCommitRejectedException
import com.valoser.futacha.shared.state.WatchAlertNotificationLedger
import com.valoser.futacha.shared.state.room.compat.WatchAlertLedgerChoice
import com.valoser.futacha.shared.state.room.rowset.WatchAlertLedgerStore
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

@androidx.hilt.work.HiltWorker
class HistoryRefreshWorker @dagger.assisted.AssistedInject constructor(
    @dagger.assisted.Assisted appContext: Context,
    @dagger.assisted.Assisted params: WorkerParameters,
    private val experienceProfileStoreProvider: dagger.Lazy<com.valoser.futacha.compat.AndroidExperienceProfileStore>,
    private val appStateStoreProvider: dagger.Lazy<com.valoser.futacha.shared.state.AppStateStore>,
    private val compatibilityStoreProvider: dagger.Lazy<com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore>,
    private val networkServicesProvider: dagger.Lazy<com.valoser.futacha.di.NetworkServices>,
    private val fileSystemProvider: dagger.Lazy<com.valoser.futacha.shared.util.FileSystem>
) : CoroutineWorker(appContext, params) {
    // The same @Singleton objects FutachaApplication holds (10-11). The network ones throw, as the
    // Application's accessors did, when read before the network services are ready.
    private val experienceProfileStore get() = experienceProfileStoreProvider.get()
    private val appStateStore get() = appStateStoreProvider.get()
    private val compatibilityStore get() = compatibilityStoreProvider.get()
    private val networkServices get() = networkServicesProvider.get()
    private val boardRepository get() = requireNetworkValue("boardRepository", networkServices.boardRepository)
    private val historyRefresher get() = requireNetworkValue("historyRefresher", networkServices.historyRefresher)
    private val catalogWatchAlertRefresher
        get() = requireNetworkValue("catalogWatchAlertRefresher", networkServices.catalogWatchAlertRefresher)
    private val watchSyncManager get() = requireNetworkValue("watchSyncManager", networkServices.watchSyncManager)

    private fun <T : Any> requireNetworkValue(name: String, value: T?): T =
        value ?: error("NetworkServices.$name is not initialized.")

    // 12-S1 (design part 2, 1-4): nothing before the compatibility database opened; a stop or a slow open leaves
    // this run to the next one.
    override suspend fun doWork(): Result = BackgroundDatabaseGate.runWhenOpen(applicationContext, quiet = Result.success()) {
        doWorkWhenDatabaseOpen()
    }

    /**
     * 12-S4 (design part 2, 5-2): where this run reads and writes what was already notified - SharedPreferences, or
     * watch_alert_ledger once imported. Null when the choice failed: this run then notifies nothing (and marks
     * nothing), and the next run delivers the matches.
     */
    @Volatile private var watchAlertLedger: WatchAlertLedgerStore? = null

    private suspend fun doWorkWhenDatabaseOpen(): Result {
        watchAlertLedger = try {
            WatchAlertLedgerChoice.choose(applicationContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The notified ledger is not available this run; nothing is notified: ${e.message}")
            null
        }
        val expectedGeneration = inputData.getLong(INPUT_PROFILE_GENERATION, -1L)
        // The switch that enqueued this work may not have cleared its journal yet (M4-3).
        val journalCleared = awaitModeSwitchJournalCleared(
            expectedGeneration = expectedGeneration,
            readJournalGeneration = { experienceProfileStore.readJournal()?.generation },
            maxWaitMillis = MODE_SWITCH_JOURNAL_WAIT_MILLIS
        )
        if (!journalCleared) {
            Logger.w(TAG, "Mode switch journal still pending; retrying later")
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.success()
        }
        val coverage = BackgroundRunCoverage()
        return try {
            runGated(expectedGeneration, coverage)
        } finally {
            // The alert for the watch is a message sent from the sync manager's scope. Once this worker returns the
            // process may be frozen, and a message that was still waiting for the watch lookup was never sent, while
            // the ledger already counted its matches as notified (Phase 11 audit). Wait for it, for a bounded time.
            cleanUpBestEffort("the watch alert sends") { awaitJobsBounded(watchAlertSends.toList(), WATCH_ALERT_SEND_WAIT_MILLIS) }
        }
    }

    private val watchAlertSends = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Job>()

    private suspend fun runGated(expectedGeneration: Long, coverage: BackgroundRunCoverage): Result {
        val answer = historyRefreshRunGate.runExclusive(
            maxWaitMillis = RUN_GATE_MAX_WAIT_MILLIS,
            wanted = { readWork(expectedGeneration).getOrNull()?.takeIf { it.patrol != null } },
            doneWork = RunEnd::done
        ) {
            // Read before the run: a feature turned on while it works is not covered by it.
            val work = readWork(expectedGeneration).onFailure { Logger.e(TAG, "Failed to read the background settings", it) }
            // Every check of the run leaves a site that asked to wait alone, whichever process it told so.
            val result = com.valoser.futacha.shared.repo.withBackgroundSiteReads(fileSystemProvider.get()) {
                doExclusiveWork(expectedGeneration, work, coverage)
            }
            // Result.Success is restricted API; this worker only returns data-less successes, and Result.Success compares
            // by its output data.
            RunEnd(result, work.getOrNull()?.takeIf { it.patrol != null && result == Result.success() && coverage.isComplete })
        }
        return when (answer) {
            is GateAnswer.Ran -> answer.value.result
            GateAnswer.CoveredByAnother -> {
                Logger.d(TAG, "Another refresh run covered this work; skipping")
                Result.success()
            }
            GateAnswer.GaveUp -> {
                Logger.w(TAG, "Another refresh run took too long; retrying later")
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.success()
            }
        }
    }

    /** What one run is asked to do, from the settings as they are now; a failure is never read as "turned off". */
    private suspend fun readWork(expectedGeneration: Long): kotlin.Result<RefreshWork> = runSuspendCatchingPreservingCancellation {
        val profile = experienceProfileStore.readActiveProfile()
        RefreshWork(
            profile = profile,
            generation = expectedGeneration,
            modern = if (!profile.usesAppStateData) null else BackgroundWorkerEnabledState(
                isBackgroundRefreshEnabled = appStateStore.isBackgroundRefreshEnabled.first(),
                isWatchAlertEnabled = appStateStore.isWatchAlertEnabled.first()
            ),
            patrol = readPatrolSettings(),
        )
    }

    /** The patrol's settings, null when they cannot be read (logged). */
    private suspend fun readPatrolSettings(): Map<String, String>? = runSuspendCatchingPreservingCancellation {
        // The Application initializes the compatibility store asynchronously. On a cold WorkManager start its preferences
        // are still the empty placeholder, which would silently disable the shared patrol.
        compatibilityStore.ensureInitialized()
        com.valoser.futacha.shared.classic.patrolSettingsOf(compatibilityStore.preferences.first())
    }.onFailure { Logger.e(TAG, "Failed to read the shared feature settings", it) }.getOrNull()

    private suspend fun doExclusiveWork(
        expectedGeneration: Long,
        work: kotlin.Result<RefreshWork>,
        coverage: BackgroundRunCoverage
    ): Result {
        val activeProfile = experienceProfileStore.readActiveProfile()
        if (!activeProfile.usesAppStateData) {
            return doCompatibilityWork(expectedGeneration, coverage)
        }
        // ふたちゃ and ふたばー share the AppState data, so the commit gate follows the
        // profile that was active when this run started; a later switch refuses commits.
        fun isCurrentModernGeneration(): Boolean =
            expectedGeneration >= 0L &&
                experienceProfileStore.isGenerationCommitAllowed(
                    activeProfile,
                    expectedGeneration
                )
        if (!isCurrentModernGeneration()) {
            Logger.d(TAG, "Inactive or stale experience profile; skipping work")
            return Result.success()
        }

        // Not readable is not "off": the run tries again, and ends as failed after its tries.
        val settings = work.getOrElse {
            return if (shouldRetryBackgroundSettingRead(runAttemptCount, MAX_SETTING_READ_RETRIES)) {
                Result.retry()
            } else {
                Logger.e(TAG, "Aborting after repeated setting read failures (attempt=$runAttemptCount)")
                Result.failure()
            }
        }
        // The mode changed between the two readings: the work of the new mode has its own run.
        val enabledState = settings.modern ?: return Result.success()
        // The same for the patrol's settings, but after its tries the run does what it does know: a store that never opens
        // must not stop the history refresh too.
        if (settings.patrol == null && shouldRetryBackgroundSettingRead(runAttemptCount, MAX_SETTING_READ_RETRIES)) return Result.retry()
        val sharedFeaturesEnabled = settings.patrol?.let { com.valoser.futacha.shared.classic.sharedFeatureRefreshEnabled(it) } ?: false
        if (!enabledState.hasAnyEnabled && !sharedFeaturesEnabled) {
            Logger.d(TAG, "Background refresh disabled; skipping work")
            return Result.success()
        }
        awaitNetworkServicesOrResult()?.let { return it }

        return try {
            CrashReporter.log("background_refresh_started source=workmanager")
            withTimeout(REFRESH_TIMEOUT_MILLIS) {
                if (sharedFeaturesEnabled) {
                    val ends = com.valoser.futacha.shared.classic.refreshSharedFeatures(compatibilityStore,
                        boardRepository, isWifiConnected(), onNewMatches = { matches ->
                            deliverNewWatchAlertMatches(watchAlertLedger, matches.mapNotNull { it.toCatalogWatchAlertMatch() }) { fresh ->
                                postPatrolMatches(fresh, ::isCurrentModernGeneration)
                            }
                        }, commitGate = { commit ->
                            experienceProfileStore.runIfGenerationCurrent(activeProfile, expectedGeneration, commit)
                        }, budgetMillis = SHARED_FEATURES_BUDGET_MILLIS)
                    if (ends.values.any { it == PatrolEnd.CUT_SHORT || it == PatrolEnd.FAILED }) coverage.missed()
                }
                // A foreground history refresh may hold the refresher's lock. Skip
                // only this step: the watch alerts after it are independent (H4-4).
                if (enabledState.isBackgroundRefreshEnabled) {
                    val refreshed = coverage.runSkippingIfBusy(
                        isBusy = { it is HistoryRefresher.RefreshAlreadyRunningException }
                    ) {
                        historyRefresher.refresh(
                            autoSaveBudgetMillis = AUTO_SAVE_BUDGET_MILLIS,
                            maxThreadsPerRun = MAX_THREADS_PER_RUN,
                            maxAutoSavesPerRun = MAX_AUTO_SAVES_PER_RUN,
                            historyCommitGate = { commit ->
                                experienceProfileStore.runIfGenerationCurrent(
                                    activeProfile,
                                    expectedGeneration,
                                    commit
                                )
                            },
                            autoSaveCommitGate = { commit ->
                                experienceProfileStore.runIfGenerationCurrent(
                                    activeProfile,
                                    expectedGeneration,
                                    commit
                                )
                            }
                        )
                    }
                    if (refreshed == null) {
                        Logger.d(TAG, "History refresh already running; skipped only the history step")
                    }
                }
                if (!isCurrentModernGeneration()) return@withTimeout
                if (enabledState.isWatchAlertEnabled) {
                    val result = coverage.runSkippingIfBusy(
                        isBusy = { it is CatalogWatchAlertRefresher.RefreshAlreadyRunningException }
                    ) {
                        // Also called with the matches found so far when the run
                        // timeout cuts the check off, so they are not all dropped.
                        catalogWatchAlertRefresher.refresh(commitGate = { commit ->
                            // Its cursor and diagnostics are not written after a mode switch (re-audit L82).
                            experienceProfileStore.runIfGenerationCurrent(activeProfile, expectedGeneration, commit)
                        }, onMatchesFound = { matches ->
                            deliverCatalogWatchAlertMatches(matches, ::isCurrentModernGeneration) { commit ->
                                experienceProfileStore.runIfGenerationCurrent(activeProfile, expectedGeneration, commit)
                            }
                        })
                    }
                    if (result == null) {
                        Logger.d(TAG, "Catalog watch alert refresh already running; skipped that step")
                    } else if (result.failureCount > 0) {
                        coverage.missed()
                        Logger.w(TAG, "Catalog watch alert partial failures: ${result.failureCount}")
                    }
                }
                if (!isCurrentModernGeneration()) return@withTimeout
                // Whether the alerts are on or not: the matches found while they were on stay in the watch's list for their
                // 7 days, and with the alerts off nothing asked about them, so fallen threads stayed there as live.
                checkWatchWordMatchesForTheWatch(
                    compatibilityStore,
                    watchIsThere = watchSyncManager::hasReachableWatch,
                    probe = { boardRepository.probeThread(it.history.originalUrl) },
                ) { commit -> experienceProfileStore.runIfGenerationCurrent(activeProfile, expectedGeneration, commit) }
            }
            CrashReporter.setKey("last_background_refresh_result", "success")
            Result.success()
        } catch (e: HistoryRefreshCommitRejectedException) {
            Logger.d(TAG, "Experience generation changed during refresh; dropping buffered updates")
            Result.success()
        } catch (e: TimeoutCancellationException) {
            coverage.missed() // the success below only asks for no retry
            Logger.w(TAG, "Background refresh timed out after ${REFRESH_TIMEOUT_MILLIS}ms")
            CrashReporter.recordNonFatal(
                e,
                keys = mapOf(
                    "last_background_refresh_result" to "timeout",
                    "last_background_refresh_source" to "workmanager"
                )
            )
            // The whole budget was used. Retrying (30 s, then 60 s backoff)
            // spent up to three budgets of every 15-minute period on a bad
            // network; finish and let the next periodic run continue.
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            Logger.e(TAG, "Background history refresh failed", t)
            val category = analyticsFailureCategory(t)
            CrashReporter.recordNonFatal(
                t,
                keys = mapOf(
                    "last_background_refresh_result" to "failure",
                    "last_background_refresh_category" to category,
                    "last_background_refresh_source" to "workmanager"
                )
            )
            // Reading historyRefresher here would throw again when the failure came
            // from services that were never initialised.
            if (hasHistoryFlushFailure(networkServices.historyRefresher?.lastRefreshError?.value?.stageCounts.orEmpty())) {
                Logger.e(TAG, "History flush failed; skipping immediate retry to avoid retry churn")
                return Result.failure()
            }
            if (shouldRetryBackgroundRefreshFailure(t, runAttemptCount, MAX_RETRY_ATTEMPTS)) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    private suspend fun doCompatibilityWork(
        expectedGeneration: Long,
        coverage: BackgroundRunCoverage
    ): Result {
        fun isCurrentGeneration(): Boolean =
            expectedGeneration >= 0L &&
                experienceProfileStore.isGenerationCommitAllowed(
                    ExperienceProfile.TOSHIAKI_COMPAT,
                    expectedGeneration
                )
        if (!isCurrentGeneration()) return Result.success()

        return try {
            // The Application initializes this store asynchronously. Waiting here
            // makes a cold-start WorkManager run see the same tabs/preferences as UI.
            compatibilityStore.ensureInitialized()
            val preferences = compatibilityStore.preferences.first()
            val updatePolicy = parseCompatForegroundNetworkPolicy(
                preferences["compat.background.backgroundThreadUpdateCheck"]
            )
            val existencePolicy = parseCompatForegroundNetworkPolicy(
                preferences["compat.background.backgroundThreadExistCheck"]
            )
            val compatWatchWordsEnabled = com.valoser.futacha.shared.classic.classicWatchAllowed(preferences, isWifiConnected())
            val wifi = isWifiConnected()
            fun allowed(policy: ClassicForegroundNetworkPolicy): Boolean = when (policy) {
                ClassicForegroundNetworkPolicy.ALWAYS -> true
                ClassicForegroundNetworkPolicy.WIFI_ONLY -> wifi
                ClassicForegroundNetworkPolicy.NONE -> false
            }
            val updateAllowed = allowed(updatePolicy)
            val existenceAllowed = allowed(existencePolicy)
            val enabled = updateAllowed || existenceAllowed || compatWatchWordsEnabled
            if (!enabled) return Result.success()
            awaitNetworkServicesOrResult()?.let { return it }

            val commitGate: suspend (suspend () -> Unit) -> Boolean = { commit ->
                experienceProfileStore.runIfGenerationCurrent(
                    ExperienceProfile.TOSHIAKI_COMPAT,
                    expectedGeneration,
                    commit
                )
            }
            withTimeout(REFRESH_TIMEOUT_MILLIS) {
                val result = refreshCompatTabsInBackground(
                    store = compatibilityStore,
                    repository = boardRepository,
                    maxTabs = MAX_COMPAT_TABS_PER_RUN,
                    checkUpdates = updateAllowed,
                    checkExistence = existenceAllowed,
                    checkWatchWords = compatWatchWordsEnabled,
                    // Rejects writes once the user switched modes during the run.
                    commitGate = commitGate,
                    // Within the timeout, so the watch phase leaves time for the reply counts and the check times
                    // stored below (audit M23).
                    budgetMillis = com.valoser.futacha.shared.classic.classicRefreshBudgetWithin(REFRESH_TIMEOUT_MILLIS),
                    // Notify as soon as matches are recorded: a timeout in a later
                    // phase must not drop notifications for matches already marked seen.
                    onWatchMatchesRecorded = { recorded ->
                        deliverNewWatchAlertMatches(
                            watchAlertLedger,
                            recorded.mapNotNull { it.toCatalogWatchAlertMatch() }
                        ) { fresh -> postPatrolMatches(fresh, ::isCurrentGeneration) }
                    }
                )
                if (result.ends.values.any { it == PatrolEnd.CUT_SHORT || it == PatrolEnd.FAILED }) coverage.missed()
                // Only the checks that reached everything; the watch time is the foreground loop's (its own interval).
                recordPatrolEnds(compatibilityStore, patrolRetriesOf(compatibilityStore), result.ends - PatrolCheck.WATCH, System.currentTimeMillis()) { write ->
                    val _ = commitGate(write)
                }
            }
            Result.success()
        } catch (e: TimeoutCancellationException) {
            coverage.missed()
            Logger.w(TAG, "Compatibility background refresh timed out after ${REFRESH_TIMEOUT_MILLIS}ms")
            // Same as the modern run: the next periodic run continues.
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Compatibility background refresh failed", e)
            if (runAttemptCount < MAX_COMPAT_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    /** Posts what the patrol of the watch words found. */
    private suspend fun postPatrolMatches(fresh: List<CatalogWatchAlertMatch>, isCurrentGeneration: () -> Boolean): WatchAlertPosting {
        val notifier = WatchAlertNotifier(applicationContext)
        return notifier.postWhileWanted(isCurrentGeneration, {
            compatibilityStore.loadPreference(com.valoser.futacha.shared.classic.CLASSIC_WATCH_NOTIFY_KEY) != "OFF"
        }) { id -> notifier.notifyMatches(fresh, notificationId = id) }
    }

    private suspend fun deliverCatalogWatchAlertMatches(
        matches: List<CatalogWatchAlertMatch>,
        isCurrentGeneration: () -> Boolean,
        commitGate: suspend (suspend () -> Unit) -> Boolean,
    ) {
        keepWatchWordMatchesForTheWatch(compatibilityStore, matches, commitGate)
        deliverNewWatchAlertMatches(watchAlertLedger, matches) { newMatches ->
            val notifier = WatchAlertNotifier(applicationContext)
            // The id is kept before the watch's send, so that send is not made again next run when no id could be kept.
            notifier.postWhileWanted(isCurrentGeneration, { appStateStore.isWatchAlertEnabled.first() }) { notificationId ->
                // The watch's own alert first: only when it is sent does the phone's alert stay off the watch (H-07).
                // Owner 2026-12-07 (external review): under the app lock the watch gets the count only. Its own alert carries
                // the boards and titles, so it is not sent; the phone's alert (count only) is bridged to the watch instead.
                // The lock is read again right before the send to each watch (set while the watches are looked up: no titles).
                val watchSend = if (notifier.hidesDetails()) null else watchSyncManager.sendWatchAlert(newMatches) { !notifier.hidesDetails() }?.also(watchAlertSends::add)
                // r2 R2-M07: posted again untagged (same id) when that send turns out to have failed.
                val afterPost = { answer: com.valoser.futacha.shared.notification.NotificationPost, posted: android.app.Notification -> notifier.afterPost(notificationId, answer, posted) }
                notifyAlongsideWatchSend(watchSend, notifier.notifications, notificationId, isCurrentGeneration, afterPost) { watchShowsItsOwn ->
                    notifier.buildMatches(newMatches, watchShowsItsOwn = watchShowsItsOwn, notificationId = notificationId)
                }
            }
        }
    }

    private fun isWifiConnected(): Boolean {
        val connectivity = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        val network = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(network)
            ?.let { capabilities ->
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            } == true
    }

    /** Null when an id or a URL is over its limit: it is never cut (CatalogWatchAlertMatch.of). */
    private fun com.valoser.futacha.shared.classic.ClassicWatchMatch.toCatalogWatchAlertMatch(): CatalogWatchAlertMatch? {
        return CatalogWatchAlertMatch.of(
            threadId = history.threadNo,
            boardId = history.boardKey,
            boardName = history.boardName,
            boardUrl = com.valoser.futacha.shared.classic.watchMatchBoardUrlOf(history.originalUrl),
            title = history.title,
            titleImageUrl = history.thumbnailUrl.orEmpty(),
            replyCount = history.replyCount,
            detectedAtEpochMillis = history.contentUpdatedAtEpochMillis
        )
    }

    /** Returns the result to finish with when network services are not usable, or null to continue. */
    private suspend fun awaitNetworkServicesOrResult(): Result? {
        return when (
            awaitBackgroundNetworkServices(networkServices.ready, networkServices.error, NETWORK_SERVICES_WAIT_MILLIS)
        ) {
            NetworkServicesReadiness.READY -> null
            NetworkServicesReadiness.FAILED -> {
                // This process does not retry initialisation; a later run starts fresh.
                Logger.e(TAG, "Network services failed to initialise: ${networkServices.error.value}")
                Result.failure()
            }
            NetworkServicesReadiness.TIMED_OUT -> {
                Logger.w(TAG, "Network services not ready after ${NETWORK_SERVICES_WAIT_MILLIS}ms")
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
            }
        }
    }

    companion object {
        private val NETWORK_SERVICES_WAIT_MILLIS = TimeUnit.SECONDS.toMillis(30)
        // With the network wait and REFRESH_TIMEOUT_MILLIS, stays inside WorkManager's 10 minutes.
        private val RUN_GATE_MAX_WAIT_MILLIS = TimeUnit.MINUTES.toMillis(3)
        // A switch clears its journal right after updating the launcher alias;
        // this plus the waits above still fits WorkManager's 10 minutes.
        private val MODE_SWITCH_JOURNAL_WAIT_MILLIS = TimeUnit.SECONDS.toMillis(15)
        // About a third of REFRESH_TIMEOUT_MILLIS, so the history refresh after it keeps 4+ minutes.
        private val SHARED_FEATURES_BUDGET_MILLIS = TimeUnit.MINUTES.toMillis(2)
        private const val TAG = "HistoryRefreshWorker"
        private const val INPUT_PROFILE_GENERATION = "profile_generation"
        const val UNIQUE_WORK_NAME = "history_refresh_periodic"
        private const val UNIQUE_ONE_TIME_NAME = "history_refresh_once"
        private val REFRESH_TIMEOUT_MILLIS = TimeUnit.MINUTES.toMillis(6)
        private val AUTO_SAVE_BUDGET_MILLIS = TimeUnit.SECONDS.toMillis(90)
        private const val INTERVAL_MINUTES = 15L
        private const val MAX_THREADS_PER_RUN = 20
        private const val HISTORY_FLUSH_STAGE = "history_flush"
        // Keep full media auto-save enabled, but cap how many threads can download media per BG run.
        private const val MAX_AUTO_SAVES_PER_RUN = 2
        private const val MAX_COMPAT_TABS_PER_RUN = 20
        private const val MAX_COMPAT_RETRY_ATTEMPTS = 2
        private const val MAX_SETTING_READ_RETRIES = 3
        private const val MAX_RETRY_ATTEMPTS = 3

        /** [unmeteredOnly]: every enabled part is Wi-Fi only, so the run waits for an unmetered network. */
        internal fun constraintsFor(unmeteredOnly: Boolean): Constraints = Constraints.Builder()
            .setRequiredNetworkType(if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        suspend fun enqueuePeriodic(work: BackgroundWork, profileGeneration: Long, unmeteredOnly: Boolean = false): WorkRequestOutcome {
            val request: PeriodicWorkRequest = PeriodicWorkRequestBuilder<HistoryRefreshWorker>(
                INTERVAL_MINUTES,
                TimeUnit.MINUTES
            )
                .setConstraints(constraintsFor(unmeteredOnly))
                .setInputData(workDataOf(INPUT_PROFILE_GENERATION to profileGeneration))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .build()

            return work.enqueueUniquePeriodic(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        suspend fun enqueueImmediate(work: BackgroundWork, profileGeneration: Long, unmeteredOnly: Boolean = false): WorkRequestOutcome {
            val request: OneTimeWorkRequest = OneTimeWorkRequestBuilder<HistoryRefreshWorker>()
                .setConstraints(constraintsFor(unmeteredOnly))
                .setInputData(workDataOf(INPUT_PROFILE_GENERATION to profileGeneration))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    1,
                    TimeUnit.MINUTES
                )
                .build()

            return work.enqueueUnique(UNIQUE_ONE_TIME_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        suspend fun cancel(work: BackgroundWork): WorkRequestOutcome = work.cancelUnique(listOf(UNIQUE_WORK_NAME, UNIQUE_ONE_TIME_NAME))

        /**
         * Cancels both refreshes and waits until the cancellations are done, at most [timeoutMillis] for the two
         * together. False when they were not done in time.
         */
        suspend fun cancelAndAwait(
            work: BackgroundWork,
            timeoutMillis: Long = WORK_CANCEL_TIMEOUT_SECONDS * 1_000,
        ): Boolean = when (val outcome = work.cancelUnique(listOf(UNIQUE_WORK_NAME, UNIQUE_ONE_TIME_NAME), timeoutMillis)) {
            WorkRequestOutcome.Stored -> true
            is WorkRequestOutcome.Refused -> false.also { Logger.w(TAG, "Background refresh not cancelled: ${outcome.reason::class.simpleName}") }
            WorkRequestOutcome.Unknown -> false.also { Logger.w(TAG, "Timed out while quiescing background refresh") }
        }

        internal fun hasHistoryFlushFailure(stageCounts: Map<String, Int>): Boolean =
            stageCounts[HISTORY_FLUSH_STAGE]?.let { it > 0 } == true

        private const val WORK_CANCEL_TIMEOUT_SECONDS = 5L
    }
}

/** Process-wide: the periodic and one-time works are different WorkManager entries. */
private val historyRefreshRunGate = BackgroundRunGate<RefreshWork>()

/** The work of one run: two runs do the same work only when all of it is equal. */
private data class RefreshWork(
    val profile: ExperienceProfile,
    val generation: Long,
    /** The switches of ふたちゃ and ふたばー風; null in the other modes, which do not read them. */
    val modern: BackgroundWorkerEnabledState?,
    /** The settings that say what the patrol checks; null: not readable, and such a run covers no other. */
    val patrol: Map<String, String>?,
)

/** WorkManager's answer apart from what was done: [done] only when the run did all of its work. */
private class RunEnd(val result: androidx.work.ListenableWorker.Result, val done: RefreshWork?)

/**
 * Posts only matches not yet notified; the ledger is read and written under one lock. No [ledger] (its choice failed
 * this run): nothing is posted or marked, and the next run delivers them. True when none of [matches] waits for a next run.
 */
private suspend fun deliverNewWatchAlertMatches(
    ledger: WatchAlertLedgerStore?,
    matches: List<CatalogWatchAlertMatch>,
    deliver: suspend (List<CatalogWatchAlertMatch>) -> WatchAlertPosting
): Boolean {
    if (ledger == null) {
        if (matches.isNotEmpty()) Logger.w("HistoryRefreshWorker", "${matches.size} matches wait for the next run")
        return matches.isEmpty()
    }
    var posting = WatchAlertPosting.Posted
    val step = deliverNewMatchesOnce(
        queue = watchAlertDeliveries,
        matches = matches,
        filterNew = { filterNewWatchAlertMatches(ledger, it) },
        markDelivered = { markWatchAlertMatchesNotified(ledger, it) },
        deliver = { fresh -> deliver(fresh).also { posting = it } != WatchAlertPosting.NotPosted }
    ).onFailure { failure ->
        // Nothing was recorded: the next run delivers them.
        Logger.w("HistoryRefreshWorker", "${matches.size} matches wait for the next run: ${failure::class.simpleName}")
    }
    return step.isSuccess && posting != WatchAlertPosting.NotPosted
}

private fun filterNewWatchAlertMatches(
    ledger: WatchAlertLedgerStore,
    matches: List<CatalogWatchAlertMatch>
): List<CatalogWatchAlertMatch> {
    return WatchAlertNotificationLedger.filterNewMatches(
        serializedEntries = ledger.read(),
        legacyKeys = ledger.legacyKeys(),
        matches = matches
    )
}

private fun markWatchAlertMatchesNotified(
    ledger: WatchAlertLedgerStore,
    matches: List<CatalogWatchAlertMatch>
) {
    if (matches.isEmpty()) return
    // Only on watchAlertDeliveries, after filterNewWatchAlertMatches in the same step: no lock of its own.
    val serialized = WatchAlertNotificationLedger.markMatches(
        serializedEntries = ledger.read(),
        legacyKeys = ledger.legacyKeys(),
        matches = matches,
        nowMillis = System.currentTimeMillis()
    )
    ledger.write(serialized)
}

/** The process's one queue for watch-word deliveries: the ledger's reads and writes and the posts, one run at a time. */
private val watchAlertDeliveries = WorkQueue("watch-alert-deliveries", maxRequests = 64, dispatcher = Dispatchers.IO.limitedParallelism(1))

private data class BackgroundWorkerEnabledState(
    val isBackgroundRefreshEnabled: Boolean,
    val isWatchAlertEnabled: Boolean
) {
    val hasAnyEnabled: Boolean
        get() = isBackgroundRefreshEnabled || isWatchAlertEnabled
}


/** Longer than the watch lookup (10 s) the send may wait on, and short enough for a background run. */
internal const val WATCH_ALERT_SEND_WAIT_MILLIS = 15_000L

/** Waits for [jobs] to end, for at most [timeoutMillis] in all; a job that takes longer is left running. */
internal suspend fun awaitJobsBounded(jobs: List<kotlinx.coroutines.Job>, timeoutMillis: Long) {
    if (jobs.isEmpty()) return
    kotlinx.coroutines.withTimeoutOrNull(timeoutMillis) { jobs.forEach { it.join() } }
}

private const val WATCH_WORD_LIVENESS_BUDGET_MILLIS = 20_000L

/**
 * Asks whether the kept watch-word matches are still there, so the watch lists only the threads that are: the patrol
 * asks about its own results, and nothing asked about these. Only while a watch with the app is reachable (nothing else
 * reads them), and inside [commitGate] as they are kept. A failure is logged: the list stays as it was until the next run.
 */
internal suspend fun checkWatchWordMatchesForTheWatch(
    store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore,
    watchIsThere: suspend () -> Boolean,
    probe: suspend (com.valoser.futacha.shared.classic.ClassicWatchResult) -> com.valoser.futacha.shared.model.ThreadPresence,
    commitGate: suspend (suspend () -> Unit) -> Boolean,
) {
    try {
        if (!watchIsThere()) return
        store.ensureInitialized()
        var failures = 0
        val finished = com.valoser.futacha.shared.classic.checkWatchResultsAlive(
            watcher = com.valoser.futacha.shared.classic.watchWordMatches(store),
            nowEpochMillis = System.currentTimeMillis(),
            limits = com.valoser.futacha.shared.classic.WatchLivenessLimits(
                // As many as the watch shows: with no more kept, each run covers them all.
                maxProbes = com.valoser.futacha.shared.watch.WATCH_LIST_MAX_ITEMS,
                budgetMillis = WATCH_WORD_LIVENESS_BUDGET_MILLIS,
                probeTimeoutMillis = com.valoser.futacha.shared.classic.CLASSIC_EXISTENCE_PROBE_TIMEOUT_MILLIS,
                shown = com.valoser.futacha.shared.watch.WATCH_LIST_MAX_ITEMS,
            ),
            probe = probe,
            commitGate = commitGate,
            onFailure = { failures++ },
        )
        // Not a missed run: what was not answered is asked first next time.
        if (!finished || failures > 0) Logger.d("HistoryRefreshWorker", "Watch-word matches not all checked (failures: $failures)")
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // any storage failure: logged, the run goes on
        Logger.w("HistoryRefreshWorker", "Failed to check the watch-word matches: ${e::class.simpleName}")
    }
}

/**
 * Every match of this run is kept for the watch's list (a deleted one stays out, as the patrol keeps its results), in
 * ふたちゃ's generation only: the write runs inside [commitGate], the mode's commit gate, so a mode switched while the
 * store opened or the write waited writes nothing (before, the generation was checked once before both). A failure is
 * logged: the list then misses this run's new matches until the next run, and the alerts go on as before.
 */
internal suspend fun keepWatchWordMatchesForTheWatch(
    store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore,
    matches: List<CatalogWatchAlertMatch>,
    commitGate: suspend (suspend () -> Unit) -> Boolean,
) {
    val kept = matches.mapNotNull { com.valoser.futacha.shared.watch.watchWordMatchOf(it) }
    if (kept.isEmpty()) return
    try {
        store.ensureInitialized()
        val written = commitGate {
            val _ = com.valoser.futacha.shared.classic.watchWordMatches(store).recordAll(kept) // the new ones are not needed
        }
        if (!written) Logger.d("HistoryRefreshWorker", "The mode changed: this run's watch-word matches are not kept")
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // any storage failure: logged, the alerts go on
        Logger.w("HistoryRefreshWorker", "Failed to keep the watch-word matches for the watch: ${e::class.simpleName}")
    }
}
