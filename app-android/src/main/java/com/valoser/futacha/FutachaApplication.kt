package com.valoser.futacha

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import androidx.core.content.edit
import androidx.core.net.toUri
import android.app.Application
import com.valoser.futacha.di.ApplicationScope
import com.valoser.futacha.di.AutoSaved
import com.valoser.futacha.di.NetworkServices
import javax.inject.Inject
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.StrictMode
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.compat.AndroidExperienceProfileStore
import com.valoser.futacha.compat.AndroidModeSwitchCoordinator
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchRecoveryException
import com.valoser.futacha.shared.classic.classicForegroundPolicyEnabled
import com.valoser.futacha.shared.analytics.AnalyticsTracker
import com.valoser.futacha.shared.analytics.CrashReporter
import com.valoser.futacha.shared.analytics.PerformanceTracker
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.ui.board.AndroidVideoPlaybackCache
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.util.finishInterruptedWrites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

private const val BACKGROUND_FLOW_MAX_RETRIES = 12L
private const val BACKGROUND_REFRESH_SCHEDULER_PREFS = "background_refresh_scheduler"
private const val LAST_IMMEDIATE_BACKGROUND_REFRESH_ENQUEUE_MILLIS =
    "last_immediate_background_refresh_enqueue_millis"
private const val STARTUP_TEMP_CLEANUP_DELAY_MILLIS = 15_000L
private const val STARTUP_ARCHIVE_REPORT_DELAY_MILLIS = 15_000L
/** 12-S1 (design part 2, 1-5): the daily backup waits this long after the gate opened (not in the first screen's start). */
internal const val STARTUP_DATABASE_BACKUP_DELAY_MILLIS = 20_000L
private const val STARTUP_STRICT_MODE_DELAY_MILLIS = 3_000L
// How long the Firebase start waits for a screen before it starts with none (a widget or a background job).
private const val FIREBASE_START_SCREEN_WAIT_MILLIS = 3_000L
private const val STRICT_MODE_FROM_START_FILE = "strict-mode-from-start"
private val STARTUP_PROFILE_RECOVERY_RETRY_DELAYS_MILLIS = longArrayOf(0L, 250L, 1_000L)
private const val PROFILE_ALIAS_SETTLE_DELAY_MILLIS = 1_500L

/**
 * Hilt builds its container in every process; nothing it holds is created until a
 * main-process path asks for it (Phase 10, 10-5).
 */
@dagger.hilt.android.HiltAndroidApp
class FutachaApplication : Application(), androidx.work.Configuration.Provider {
    // Taken lazily: Hilt injects in every process, and the :ai / test processes must
    // build none of these (they return before the first get()).
    @Inject internal lateinit var fileSystemProvider: dagger.Lazy<FileSystem>
    @Inject internal lateinit var appStateStoreProvider: dagger.Lazy<AppStateStore>
    @Inject internal lateinit var compatibilityStoreProvider: dagger.Lazy<AndroidCompatibilityStore>
    @Inject internal lateinit var experienceProfileStoreProvider: dagger.Lazy<AndroidExperienceProfileStore>
    @Inject internal lateinit var modeSwitchCoordinatorProvider: dagger.Lazy<AndroidModeSwitchCoordinator>
    @Inject internal lateinit var cookieStorageProvider: dagger.Lazy<PersistentCookieStorage>
    @Inject internal lateinit var cookieRepositoryProvider: dagger.Lazy<CookieRepository>
    @Inject @AutoSaved internal lateinit var autoSavedThreadRepositoryProvider: dagger.Lazy<SavedThreadRepository>
    @Inject @ApplicationScope internal lateinit var applicationScopeProvider: dagger.Lazy<CoroutineScope>
    @Inject internal lateinit var networkServicesProvider: dagger.Lazy<NetworkServices>
    @Inject internal lateinit var workerFactoryProvider: dagger.Lazy<androidx.hilt.work.HiltWorkerFactory>
    @Inject internal lateinit var platformContextInstallsProvider: dagger.Lazy<com.valoser.futacha.di.PlatformContextInstalls>

    /** WorkManager builds the workers through Hilt (10-11); it is initialized on the first getInstance(). */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder()
            .setWorkerFactory(workerFactoryProvider.get())
            .build()

    private val networkServices: NetworkServices
        get() = networkServicesProvider.get()

    lateinit var experienceProfileStore: AndroidExperienceProfileStore
        private set
    lateinit var compatibilityStore: AndroidCompatibilityStore
        private set
    lateinit var modeSwitchCoordinator: AndroidModeSwitchCoordinator
        private set
    private var appStateStoreValue: AppStateStore? = null
    val appStateStore: AppStateStore
        get() = requireMainProcessValue("appStateStore", appStateStoreValue)

    // 10-11: the screens, workers and services take the network objects from NetworkServices (Hilt).
    // What is left here is what MainActivity's mode switch and the instrumented tests still read.

    /**
     * The history refresher once the network services are built, or null when they failed to start. Waited for, never
     * read at once: a getter that threw while they were still being built ended the caller (a lock's collector ended on
     * a cold start, and with it every later change of the lock).
     */
    suspend fun awaitHistoryRefresherOrNull(): HistoryRefresher? = networkServices.awaitHistoryRefresherOrNull()

    private var fileSystemValue: FileSystem? = null
    private val fileSystem: FileSystem
        get() = requireMainProcessValue("fileSystem", fileSystemValue)

    private var cookieRepositoryValue: CookieRepository? = null
    val cookieRepository: CookieRepository
        get() = requireMainProcessValue("cookieRepository", cookieRepositoryValue)

    /** The watch sync once the network services are built, or null when they failed to start (waited for, as above). */
    suspend fun awaitWatchSyncManagerOrNull(): WatchSyncManager? = networkServices.awaitWatchSyncManagerOrNull()

    /** Hilt's @ApplicationScope scope (AppScopeModule); same contents as before. */
    val applicationScope: CoroutineScope
        get() = applicationScopeProvider.get()

    // Alias changes are followed by a delayed root relaunch. Keep only the
    // newest request; an old delayed job must never bring a stale MainActivity
    // above a screen that was opened after the profile switch.
    @Volatile
    private var profileRootRelaunchJob: Job? = null

    private val networkServicesReady: StateFlow<Boolean>
        get() = networkServices.ready

    private val profileRecoveryCompleteValue = MutableStateFlow(true)

    /**
     * False while a mode switch interrupted by the previous process is being
     * completed. MainActivity waits for it, so the profile cannot change under
     * a screen the user is already using (M-3).
     */
    val profileRecoveryComplete: StateFlow<Boolean> = profileRecoveryCompleteValue.asStateFlow()

    private val profileRecoveryFailureValue = MutableStateFlow<ModeSwitchRecoveryException?>(null)

    /**
     * Set when that startup recovery failed even after retrying (M4-1). The
     * journal stays, so commits keep being refused; MainActivity tells the user
     * to restart, and the next launch or switch attempt recovers again.
     */
    val profileRecoveryFailure: StateFlow<ModeSwitchRecoveryException?> = profileRecoveryFailureValue.asStateFlow()

    fun acknowledgeProfileRecoveryFailure() {
        profileRecoveryFailureValue.value = null
    }

    /**
     * Recovery is idempotent (it re-reads the journal), so a transient
     * SharedPreferences commit failure is retried before the UI is shown.
     * Retrying later under a live UI could change the profile beneath it (M-3).
     */
    private suspend fun recoverInterruptedProfileSwitch(): ModeSwitchRecoveryException? {
        var lastFailure: Throwable? = null
        for (retryDelayMillis in STARTUP_PROFILE_RECOVERY_RETRY_DELAYS_MILLIS) {
            delay(retryDelayMillis)
            val failure = modeSwitchCoordinator.recoverIfNeeded().exceptionOrNull() ?: return null
            lastFailure = failure
            com.valoser.futacha.shared.util.Logger.e(
                "FutachaApplication",
                "Failed to reconcile experience profile",
                failure
            )
        }
        return ModeSwitchRecoveryException(requireNotNull(lastFailure))
    }

    private val startedMainActivitiesValue = MutableStateFlow(0)

    /** Number of MainActivity instances between onStart and onStop. */
    internal val startedMainActivities: StateFlow<Int> = startedMainActivitiesValue.asStateFlow()

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        // 12-S2: the auto-save root's repositories choose their index through it (see AppStorageStart).
        AppStorageStart.beforeAnyRepository()
        // 11-8: the code and native libraries of :feature_ai once Play has fetched it (nothing when it is not there).
        com.google.android.play.core.splitcompat.SplitCompat.install(this)
    }

    override fun onCreate() {
        // Before anything can make a WebView: the saved-HTML process keeps a WebView data folder of its own (two
        // processes on one folder is refused by WebView, and another app's page gets none of the app's cookies).
        val processSuffix = savedHtmlWebViewSuffix(packageName, currentProcessName())
        if (processSuffix != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            android.webkit.WebView.setDataDirectorySuffix(processSuffix)
        }
        // The shared module's bundled files (licenses, tutorial image) are read from the assets through this.
        com.valoser.futacha.shared.util.SharedResourceFiles.install(this)
        com.valoser.futacha.shared.ui.initializeFutachaPointerDispatch()
        // Read once for every use below (audit 69: it was read twice, also in the light AI process).
        // The build's own constant: no PackageManager query on the main thread at every start.
        val versionName = BuildConfig.VERSION_NAME
        // あいもげ clients made by screens get no version; they send this one (they sent "futacha/unknown").
        com.valoser.futacha.shared.network.aimoge.AimogeAppVersion.value = versionName
        super.onCreate()
        loadBenchmarkLargeThreadPostCount(this)
        // Before any profile is read: unfinished (PREVIEW) modes exist only in debuggable builds, and the
        // mobile-only modes (ふたばー風) exist on every Android build.
        com.valoser.futacha.shared.mode.ExperienceProfileAvailability.previewModesEnabled =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        com.valoser.futacha.shared.mode.ExperienceProfileAvailability.mobileModesEnabled = true
        // あいもげ boards are offered on every Android build. User decisions (2026-11-11): attachments, new threads, del,
        // polls and reports are offered on the release build too.
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
    com.valoser.futacha.shared.site.MixAvailability.enabled = true
        com.valoser.futacha.shared.site.AimogeAvailability.unverifiedPostingEnabled = true
        com.valoser.futacha.shared.site.AimogeAvailability.unverifiedDelEnabled = true
        // The shared module's application-context holders, in every process (12-6: handed over by Hilt).
        platformContextInstallsProvider.get().installAll()
        if (processSuffix != null) {
            // The saved-HTML process opens no setting of the app's, not even the mode's (SavedHtmlProcessTest).
            configureDebugStrictMode()
            return
        }
        experienceProfileStore = experienceProfileStoreProvider.get()
        registerActivityLifecycleCallbacks(MainActivityStartTracker(startedMainActivitiesValue))
        if (isLightweightWorkerProcess()) {
            // The AI process is watched as the main one is (it returned before StrictMode; MonitoringArchitectureTest).
            configureDebugStrictMode()
            return
        }
        // The whole of a long draft saved with the screen's state (never cut): an app-private, no-backup folder. The path is
        // made without touching the disk (noBackupFilesDir would make the folder on the main thread at every start).
        com.valoser.futacha.shared.util.SavedTextFiles.install(java.io.File(applicationInfo.dataDir, "no_backup/saved-texts"))
        // 11-6 (S-3): the launcher's "読み上げの続き" shortcut follows the reader in every mode.
        ReadAloudContinueShortcuts.install(this)
        // 11-8: fetching the AI editors' runtime (:feature_ai) from Play when this build does not carry it.
        PlayAiFeatureInstaller(applicationContext).also { installer ->
            registerActivityLifecycleCallbacks(installer)
            com.valoser.futacha.shared.media.analysis.AiFeatureInstallers.current = installer
        }
        // あいもげ approval (AM-B8): secrets in the Keystore-encrypted file; the waiting approval survives a stopped process.
        // Not in the light AI process, which never posts (audit 69).
        com.valoser.futacha.shared.network.aimoge.installAndroidAimogeAuth(applicationContext, versionName)
        // StrictMode is useful while diagnosing main-thread I/O, but installing
        // it before the first Compose frame makes every startup read pay the
        // debug-policy bookkeeping cost.  Install the same diagnostics after
        // the startup window so it cannot turn a cold start into a frame stall.
        applicationScope.launch {
            val _ = runSuspendCatchingPreservingCancellation { com.valoser.futacha.shared.network.aimoge.AimogeAuthRegistry.auth?.discardExpired() }
        }
        if (strictModeFromStartRequested()) {
            // The device check of startup reads (tools/dev/strict-start.sh) asks for it from the very start.
            configureDebugStrictMode()
        } else {
            applicationScope.launch {
                delay(STARTUP_STRICT_MODE_DELAY_MILLIS)
                withContext(Dispatchers.Main.immediate) {
                    configureDebugStrictMode()
                }
            }
        }
        // SimpleCache scans and exclusively locks its index. Warm that process-wide
        // owner off-main so opening the first video keeps the existing interaction feel.
        applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            AndroidVideoPlaybackCache.initialize(applicationContext)
        }
        // 12-S1 (design part 2, 1-2): the compatibility database's opening sequence starts before any store reads it,
        // on a background thread; the stores, the screens and the background work wait for it.
        AppStorageStart.openDatabase(applicationContext)
        fileSystemValue = fileSystemProvider.get()
        // What a killed process was writing (see WriteJournal in shared): a cut file goes, a replaced file whose new
        // copy was whole takes its name. In the background; readers of a replaced file read the new copy meanwhile.
        applicationScope.launch(Dispatchers.IO) {
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { fileSystem.finishInterruptedWrites() }
                .onFailure { failure ->
                    // The records stay; the next start, or the next write of the same file, finishes them.
                    com.valoser.futacha.shared.util.Logger.e("FutachaApplication", "Finishing interrupted writes failed", failure)
                }
        }
        appStateStoreValue = appStateStoreProvider.get()
        // 12-S6 (design §4): where the board list is kept, chosen once the database opened (the import runs there).
        AppStorageStart.chooseBoardStore(appStateStore)
        // With the app lock on, no title goes outside the app: the continue-reading shortcut, the save's progress
        // notification, the read-aloud media controls (TitlesOutsideTheApp, which every one of them reads). Followed for
        // the process's life: a read that fails is tried again, never ending the following.
        applicationScope.launch {
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.followLockSetting(
                appStateStore.appLockPasswordHash.map { hash -> hash != null },
                onFailure = { failure ->
                    com.valoser.futacha.shared.util.Logger.w("FutachaApplication", "Reading the app lock setting failed; tried again: ${failure::class.simpleName}")
                },
            ) { lockSet ->
                ReadAloudContinueShortcuts.titlesChanged(this@FutachaApplication)
                // Watch-word alerts posted before the lock was set (or by a run before this start) lose their titles too.
                if (lockSet) launch(Dispatchers.IO) {
                    val done = WatchAlertNotifier(this@FutachaApplication, detailsHidden = {
                        com.valoser.futacha.shared.service.TitlesOutsideTheApp.hidden.value
                    }).hideShownDetails()
                    if (done.reposted > 0 || done.removed > 0) {
                        com.valoser.futacha.shared.util.Logger.i("FutachaApplication", "Watch alerts now without titles: ${done.reposted}, removed: ${done.removed}")
                    }
                    if (done.listUnreadable) {
                        com.valoser.futacha.shared.util.Logger.w("FutachaApplication", "The shown watch alerts could not be listed; earlier ones may keep their titles")
                    }
                }
                // The watch's own alerts too: it is told, and makes those it shows count-only. On its own coroutine, once the
                // network services are built: the lock is often set before they are on a cold start.
                if (lockSet) launch {
                    awaitWatchSyncManagerOrNull()
                        ?.tellWatchesTitlesHiddenInBackground { com.valoser.futacha.shared.service.TitlesOutsideTheApp.hidden.value }
                }
            }
        }
        compatibilityStore = compatibilityStoreProvider.get()
        modeSwitchCoordinator = modeSwitchCoordinatorProvider.get()
        // Already loaded by the store's constructor; no extra disk read here.
        if (experienceProfileStore.readJournal() != null) {
            profileRecoveryCompleteValue.value = false
            applicationScope.launch {
                try {
                    profileRecoveryFailureValue.value = recoverInterruptedProfileSwitch()
                } finally {
                    profileRecoveryCompleteValue.value = true
                }
            }
        }
        applicationScope.launch {
            // The shared data's migration stages (D-B1): once both stores are loaded. The screens read the legacy
            // places too until it ran.
            compatibilityStore.ensureInitialized()
            com.valoser.futacha.shared.state.shareddata.runSharedDataMigrations(appStateStore, compatibilityStore)
        }
        applicationScope.launch {
            compatibilityStore.ensureInitialized()
            compatibilityStore.recoverStaleArchiveReports(System.currentTimeMillis())
            // Archive reporting is optional telemetry and is not part of the
            // first interactive screen.  WorkManager startup plus the first
            // outbox scan can compete with Compose's initial measure/draw on
            // compact devices, so leave the UI a quiet startup window.
            delay(STARTUP_ARCHIVE_REPORT_DELAY_MILLIS)
            if (compatibilityStore.loadPreference(com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY) == "ON") {
                ArchiveReportWorker.enqueueStartup(BackgroundWork.of(applicationContext)).logIfNotStored("archive reports at start")
            }
        }

        // 12-S1 (design part 2, 1-5): the daily backup of the user's data, after the gate opened, in the background and
        // after the first screen's busy start. A stopped or failed opening makes none.
        applicationScope.launch {
            val databases = com.valoser.futacha.shared.state.room.compat.CompatDatabases
            // A-2 / P12-20: waits for Open, not for the first settled state. A stop or a failure answered by
            // 「もう一度試す」 or 「控えから戻す」 in this same process opens it later, and the work then still runs.
            databases.status(applicationContext).first {
                it is com.valoser.futacha.shared.state.room.compat.CompatDatabases.Status.Open
            }
            delay(STARTUP_DATABASE_BACKUP_DELAY_MILLIS)
            try {
                compatibilityStore.backUpUserDataIfDue(databases.backupDirectory(applicationContext))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                com.valoser.futacha.shared.util.Logger.e("FutachaApplication", "The daily backup failed; the next start tries again", failure)
            }
            // 12-S3 (design part 2, 1-3): after that backup, the start is counted and pre-room/ goes once every source
            // has been done for 30 days and 10 starts.
            try {
                databases.cleanUpPreRoomIfDue(applicationContext)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                com.valoser.futacha.shared.util.Logger.e("FutachaApplication", "Cleaning up pre-room failed; the next start tries again", failure)
            }
        }

        // 12-8: the continue-reading shortcut goes when its thread leaves every mode's history; read through the stores
        // once the gate opened and the compatibility store has loaded (its placeholder is not an emptied history).
        applicationScope.launch {
            // A-2 / P12-20: as the backup above, waits for Open.
            com.valoser.futacha.shared.state.room.compat.CompatDatabases.status(applicationContext).first {
                it is com.valoser.futacha.shared.state.room.compat.CompatDatabases.Status.Open
            }
            compatibilityStore.isLoaded.first { it }
            ReadAloudContinueShortcuts.followHistory(
                this@FutachaApplication,
                com.valoser.futacha.shared.state.ThreadHistoryPresence.of(appStateStore, compatibilityStore).threadUrls
            )
        }

        // Owner decision 2026-12-08: Crashlytics and Performance collect in every mode and Firebase's automatic
        // Analytics events are kept; there is no switch, so the SDKs start with the app (off the main thread).
        applicationScope.launch { configureTelemetry() }

        // FIX: 起動時ANR防止 - 一時ファイルクリーンアップはバックグラウンドで実行
        applicationScope.launch {
            delay(STARTUP_TEMP_CLEANUP_DELAY_MILLIS)
            (fileSystem as? com.valoser.futacha.shared.util.AndroidFileSystem)
                ?.cleanupTempFiles(includeExternalStorage = false)
                ?.onSuccess { count ->
                    if (count > 0) {
                        com.valoser.futacha.shared.util.Logger.i("FutachaApplication", "Cleaned up $count temp files")
                    }
                }
                // The next start cleans up again.
                ?.onFailure { com.valoser.futacha.shared.util.Logger.w("FutachaApplication", "temp files not cleaned up: ${it::class.simpleName}") }
            // A write to a document the person chose that a killed process left half way is settled (never by
            // writing the document; its earlier content is rescued). One that fails is tried again at the next start.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.valoser.futacha.shared.util.recoverChosenDocuments(this@FutachaApplication)
            }.onFailure { error ->
                com.valoser.futacha.shared.util.Logger.w("FutachaApplication", "Could not settle a chosen document yet: ${error.message}")
            }
        }

        // Built here, in this order, as before 10-11 (their users now take them from Hilt).
        autoSavedThreadRepositoryProvider.get()
        cookieStorageProvider.get()
        cookieRepositoryValue = cookieRepositoryProvider.get()
        // Building the network graph reads files and loads classes. Do it off the main thread; the Activity shows a short loading state
        // until this graph is ready instead of paying that cost during first frame.
        networkServices.start(startedMainActivities)

        applicationScope.launch {
            // Waits through a failure: a later 再試行 that succeeds starts it then (L125).
            networkServicesReady.first { it }
            // The generation is part of the key: a rolled-back switch keeps the
            // profile but must restart the sync it quiesced. The persisted pair is
            // read because the two flows update one after the other.
            // DB-GATE-WATCH: the database's state is part of the key too. While it is opening, stopped (the stop
            // screen) or failed, the sync does not run: it read the stores and retried every minute for nothing.
            combine(
                experienceProfileStore.activeProfile,
                experienceProfileStore.generation,
                com.valoser.futacha.shared.state.room.compat.CompatDatabases.status(this@FutachaApplication)
            ) { _, _, status ->
                Triple(
                    experienceProfileStore.readActiveProfile(),
                    experienceProfileStore.readGeneration(),
                    status is com.valoser.futacha.shared.state.room.compat.CompatDatabases.Status.Open
                )
            }.distinctUntilChanged().collect { (profile, _, databaseOpen) ->
                val watchSync = awaitWatchSyncManagerOrNull() ?: return@collect
                if (profile == ExperienceProfile.FUTACHA && databaseOpen) watchSync.start()
                else { val _ = watchSync.stopAndAwait() } // false: it logs the stop that did not end in time
            }
        }

        applicationScope.launch {
            // Waits through a failure: a later 再試行 that succeeds starts it then (L125).
            networkServicesReady.first { it }
            // Initialize WorkManager off the Application.onCreate() critical path.
            val work = BackgroundWork.of(applicationContext)
            when (val maintenance = StorageMaintenanceWorker.enqueuePeriodic(work)) {
                WorkRequestOutcome.Stored -> Unit
                // Registered again at the next start (KEEP): the clean-up waits one more start.
                is WorkRequestOutcome.Refused, WorkRequestOutcome.Unknown ->
                    com.valoser.futacha.shared.util.Logger.w("FutachaApplication", "Storage maintenance not scheduled: $maintenance")
            }
            val schedulerPrefs = applicationContext.getSharedPreferences(
                BACKGROUND_REFRESH_SCHEDULER_PREFS,
                Context.MODE_PRIVATE
            )
            val scheduler = BackgroundRefreshScheduler(
                work,
                lastImmediateEpochMillis = { schedulerPrefs.getLong(LAST_IMMEDIATE_BACKGROUND_REFRESH_ENQUEUE_MILLIS, 0L) },
                recordImmediate = { millis -> schedulerPrefs.edit { putLong(LAST_IMMEDIATE_BACKGROUND_REFRESH_ENQUEUE_MILLIS, millis) } },
                nowEpochMillis = System::currentTimeMillis,
            )
            // The compatibility preferences read before the store has loaded
            // are an empty placeholder: evaluating them disabled the refresh,
            // cancelled the running worker and then re-enqueued it with an
            // unthrottled immediate run. Decide from stored values only.
            compatibilityStore.isLoaded.first { it }
            try {
                combine(
                    appStateStore.isBackgroundRefreshEnabled,
                    appStateStore.isWatchAlertEnabled,
                    compatibilityStore.preferences,
                    experienceProfileStore.activeProfile,
                    // A rolled-back switch keeps the profile but cancelled this work;
                    // the new generation re-enqueues it.
                    experienceProfileStore.generation
                ) { backgroundEnabled, watchAlertEnabled, compatPreferences, _, _ ->
                    // The two profile flows update one after the other; the persisted
                    // pair avoids enqueuing twice for one switch.
                    val activeProfile = experienceProfileStore.readActiveProfile()
                    val generation = experienceProfileStore.readGeneration()
                    val enabled = when (activeProfile) {
                        ExperienceProfile.FUTACHA, ExperienceProfile.FUTABER, ExperienceProfile.FTUTTER -> backgroundEnabled || watchAlertEnabled ||
                            com.valoser.futacha.shared.classic.sharedFeatureRefreshEnabled(compatPreferences)
                        ExperienceProfile.TOSHIAKI_COMPAT -> {
                            val update = compatPreferences["compat.background.backgroundThreadUpdateCheck"]
                            val existence = compatPreferences["compat.background.backgroundThreadExistCheck"]
                            val watchWords = com.valoser.futacha.shared.classic.classicWatchEnabled(compatPreferences)
                            classicForegroundPolicyEnabled(update) ||
                                classicForegroundPolicyEnabled(existence) ||
                                watchWords
                        }
                    }
                    val unmeteredOnly = activeProfile == ExperienceProfile.TOSHIAKI_COMPAT &&
                        com.valoser.futacha.shared.classic.classicBackgroundNeedsOnlyUnmetered(compatPreferences)
                    BackgroundRefreshSchedule(activeProfile, generation, enabled, unmeteredOnly)
                }
                    .distinctUntilChanged()
                    .onEach { (_, _, enabled, unmeteredOnly) ->
                        scheduler.apply(enabled, experienceProfileStore.readGeneration(), unmeteredOnly)
                    }
                    .retryWhen { cause, attempt ->
                        if (cause is CancellationException) throw cause
                        val shouldRetry = attempt < BACKGROUND_FLOW_MAX_RETRIES
                        if (!shouldRetry) {
                            com.valoser.futacha.shared.util.Logger.e(
                                "FutachaApplication",
                                "Background refresh flow failed too many times; stopping collector",
                                cause
                            )
                            return@retryWhen false
                        }
                        val backoffMillis = (1_000L shl attempt.toInt().coerceAtMost(5)).coerceAtMost(30_000L)
                        com.valoser.futacha.shared.util.Logger.e(
                            "FutachaApplication",
                            "Background refresh flow failed; retrying in ${backoffMillis}ms (attempt=${attempt + 1})",
                            cause
                        )
                        delay(backoffMillis)
                        true
                    }
                    .collect()
                com.valoser.futacha.shared.util.Logger.w(
                    "FutachaApplication",
                    "Background refresh flow completed unexpectedly"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.valoser.futacha.shared.util.Logger.e(
                    "FutachaApplication",
                    "Background refresh flow collection terminated unexpectedly",
                    e
                )
            }
        }
    }

    /**
     * B-3 (a): the switch's new root started by the Activity still in front, before it finishes. Android 15 (API 35)
     * refuses a start from the Application after the Activity has gone (background activity launch), which left the
     * user on the home screen. Used when the switch changed no launcher alias; otherwise
     * [scheduleProfileRootRelaunch] waits for the alias to settle as before.
     */
    @Synchronized
    fun relaunchProfileRootFrom(activity: android.app.Activity, threadDeepLink: String?) {
        profileRootRelaunchJob?.cancel()
        profileRootRelaunchJob = null
        activity.startActivity(
            Intent(activity, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                threadDeepLink?.let { data = it.toUri() }
            }
        )
    }

    /** A saved switch whose new screen could not be started; said at the next start. */
    internal val unshownModeNotice: UnshownModeNotice by lazy { UnshownModeNotice.of(this) }

    @Synchronized
    fun scheduleProfileRootRelaunch(
        threadDeepLink: String?,
        expectedProfile: ExperienceProfile = experienceProfileStore.readActiveProfile()
    ) {
        profileRootRelaunchJob?.cancel()
        val expectedGeneration = experienceProfileStore.readGeneration()
        profileRootRelaunchJob = applicationScope.launch {
            // Launcher alias updates emit a package-changed event after the component call returns.
            // API 37 closes the current task at that point even with DONT_KILL_APP, so reopening
            // immediately is racy. Relaunch from the application scope after the alias settles.
            delay(PROFILE_ALIAS_SETTLE_DELAY_MILLIS)
            if (experienceProfileStore.readActiveProfile() != expectedProfile ||
                experienceProfileStore.readGeneration() != expectedGeneration
            ) {
                com.valoser.futacha.shared.util.Logger.d(
                    "FutachaApplication",
                    "Skipping stale profile root relaunch"
                )
                return@launch
            }
            withContext(Dispatchers.Main.immediate) {
                // A start the system refuses is not thrown into the app's scope: the mode is already saved, and the
                // next launch opens it (with the thread link the switch kept) and says that this one could not.
                unshownModeNotice.startOrKeep {
                    startActivity(
                        Intent(this@FutachaApplication, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                            threadDeepLink?.let { data = it.toUri() }
                        }
                    )
                }
            }
        }
    }

    private suspend fun configureTelemetry() {
        // Firebase starts on the main thread only (FirebaseStart says why: off it, Firebase's own locks froze or crashed
        // the app). It waits for the first frame of a started screen, so it does not hold that frame back; a start
        // with no screen (a widget or a background job) waits a little and then starts it too.
        withTimeoutOrNull(FIREBASE_START_SCREEN_WAIT_MILLIS) { startedMainActivities.first { it > 0 } }
        withContext(Dispatchers.Main) {
            kotlinx.coroutines.android.awaitFrame()
            kotlinx.coroutines.android.awaitFrame()
            com.valoser.futacha.shared.analytics.FirebaseStart.onMainThread(applicationContext)
        }
        withContext(Dispatchers.IO) {
            runCatching {
                AnalyticsTracker.configure(applicationContext)
                PerformanceTracker.configure(applicationContext)
                CrashReporter.configure(applicationContext)
                // Gemini 12-07 r2 R2-M11: the trackers keep their failures to themselves; a start that set nothing up is logged.
                check(AnalyticsTracker.isConfigured()) { "analytics did not start" }
            }.onFailure { error ->
                com.valoser.futacha.shared.util.Logger.w(
                    "FutachaApplication",
                    "Telemetry initialization skipped: ${error::class.simpleName.orEmpty()}"
                )
            }
        }
    }

    /**
     * A debug build with the file [STRICT_MODE_FROM_START_FILE] in its files folder installs StrictMode at the start
     * instead of after the startup window, so a check can count every main-thread disk read of a cold start.
     */
    private fun strictModeFromStartRequested(): Boolean =
        applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            java.io.File(applicationInfo.dataDir, "files/$STRICT_MODE_FROM_START_FILE").exists()

    private fun configureDebugStrictMode() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build()
        )
        // Leaks too (P0-8): only logged, so a debug run never stops on one.
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectActivityLeaks()
                .detectLeakedClosableObjects()
                .detectLeakedRegistrationObjects()
                .detectLeakedSqlLiteObjects()
                .penaltyLog()
                .build()
        )
    }

    override fun onTerminate() {
        // This is only called in emulators, but close resources defensively
        applicationScope.cancel()
        // httpClient will be closed automatically when scope is cancelled
        // Avoid runBlocking to prevent ANR
        if (!isLightweightWorkerProcess()) networkServices.close()
        super.onTerminate()
    }

    private fun <T : Any> requireMainProcessValue(name: String, value: T?): T {
        return value ?: error(
            "FutachaApplication.$name is not initialized. " +
                "A lightweight worker process skips app-wide initialization; its service must not access this value."
        )
    }

    private fun currentProcessName(): String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        getProcessName()
    } else {
        currentProcessNameCompat()
    }

    private fun isLightweightWorkerProcess(): Boolean = isLightweightWorkerProcessName(packageName, currentProcessName())

    @Suppress("DEPRECATION")
    private fun currentProcessNameCompat(): String? {
        val currentPid = android.os.Process.myPid()
        val activityManager = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return null
        return activityManager.runningAppProcesses
            ?.firstOrNull { it.pid == currentPid }
            ?.processName
    }
}

/**
 * The processes that skip the app-wide start: the AI worker, the saved-HTML viewer (another app's page) and the
 * debug-only fault injectors, which must not open the user's database (A-3: `:migration_kill_test`, 12-S0, uses only
 * throwaway files and MigrationRehearsal).
 */
internal fun isLightweightWorkerProcessName(packageName: String, processName: String?): Boolean =
    processName == "$packageName:ai" ||
        processName == "$packageName$SAVED_HTML_PROCESS" ||
        processName == "$packageName:compat_snapshot_crash_test" ||
        processName == "$packageName:profile_switch_crash_test" ||
        processName == "$packageName:migration_kill_test"

private class MainActivityStartTracker(
    private val startedCount: MutableStateFlow<Int>
) : Application.ActivityLifecycleCallbacks {
    override fun onActivityStarted(activity: android.app.Activity) {
        if (activity is MainActivity) startedCount.update { it + 1 }
    }

    override fun onActivityStopped(activity: android.app.Activity) {
        if (activity is MainActivity) startedCount.update { (it - 1).coerceAtLeast(0) }
    }

    override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
    override fun onActivityResumed(activity: android.app.Activity) = Unit
    override fun onActivityPaused(activity: android.app.Activity) = Unit
    override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
    override fun onActivityDestroyed(activity: android.app.Activity) = Unit
}

private data class BackgroundRefreshSchedule(
    val profile: ExperienceProfile,
    val generation: Long,
    val enabled: Boolean,
    val unmeteredOnly: Boolean
)

/** The saved-HTML viewer's process (its manifest entry). */
internal const val SAVED_HTML_PROCESS = ":saved_html"

/** The WebView data folder suffix of [processName], or null for the main process's own folder. */
internal fun savedHtmlWebViewSuffix(packageName: String, processName: String?): String? =
    if (processName == "$packageName$SAVED_HTML_PROCESS") "saved_html" else null
