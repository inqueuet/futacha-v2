package com.valoser.futacha

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import com.valoser.futacha.shared.util.contentProviderAuthority
import androidx.core.content.edit
import android.annotation.SuppressLint
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.setContent
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import androidx.fragment.app.FragmentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ExperienceProfileSessionToken
import com.valoser.futacha.shared.mode.ExperienceProfileUiController
import com.valoser.futacha.shared.mode.ModeVolumeKey
import com.valoser.futacha.shared.mode.VolumeKeyBus
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.state.shareddata.bridgeProfileBoardsAndHistory
import com.valoser.futacha.shared.classic.shared.SharedBoardSide
import com.valoser.futacha.shared.state.shareddata.reconcileSharedBoards
import com.valoser.futacha.shared.classic.mergeCompatibilityHistory
import com.valoser.futacha.shared.mode.isExperienceProfileSessionCurrent
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ui.FutachaApp
import com.valoser.futacha.shared.version.createVersionChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.util.launchAlwaysCleaning

// FragmentActivity (a ComponentActivity) because BiometricPrompt needs one.
// Hilt hands in the app-wide objects FutachaApplication already built (Phase 10, 10-11); they are the same
// @Singleton instances the Application holds.
@dagger.hilt.android.AndroidEntryPoint
class MainActivity : FragmentActivity(), com.valoser.futacha.shared.mode.ModeInputHost {
    // Phase 14 11-D8: this Activity's volume-key and Back-gesture buses (process-wide objects before).
    override val modeVolumeKeys = com.valoser.futacha.shared.mode.VolumeKeyBus()
    override val modeBackGestures = com.valoser.futacha.shared.mode.BackGestureBus()
    @javax.inject.Inject internal lateinit var injectedFileSystem: com.valoser.futacha.shared.util.FileSystem
    @javax.inject.Inject internal lateinit var injectedAppStateStore: com.valoser.futacha.shared.state.AppStateStore
    @javax.inject.Inject internal lateinit var injectedCookieRepository: CookieRepository
    @javax.inject.Inject @com.valoser.futacha.di.AutoSaved
    internal lateinit var injectedAutoSavedThreadRepository: SavedThreadRepository
    @javax.inject.Inject internal lateinit var networkServices: com.valoser.futacha.di.NetworkServices
    private var pendingDeepLinks by mutableStateOf(PendingPlatformDeepLinks())
    private var pendingThreadBoardRegistrationApproved by mutableStateOf(false)

    /** The ask of a mode switch this screen shows (read with its number), acknowledged once its link is opened. */
    private var durableThreadRequest: com.valoser.futacha.compat.PendingThreadNavigation? = null
    private var isFlexibleUpdateDownloaded by mutableStateOf(false)
    private var didFlexibleUpdateCompletionFail by mutableStateOf(false)
    @androidx.annotation.VisibleForTesting
    internal var compatBackAnimationCallback: OnBackAnimationCallback? = null
        private set
    private lateinit var inAppUpdateController: AndroidInAppUpdateController
    /** Made through a launcher alias in another app's task, this one brought the app's own task forward and finished. */
    private var leftForTheOwnTask = false

    // ComponentActivity exposes this override through an androidx.core restricted
    // API marker even though overriding it is the supported Activity hook for
    // volume-key routing. Keep the hook because compatibility-mode TTS uses it.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val compatKey = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> ModeVolumeKey.UP
                KeyEvent.KEYCODE_VOLUME_DOWN -> ModeVolumeKey.DOWN
                else -> null
            }
            if (compatKey != null && modeVolumeKeys.dispatch(compatKey)) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * After "もう一度試す" opened the database: the process starts again (the launcher's task, then this process
     * ends), so the Application's startup work runs on the opened database as on any start.
     */
    private fun restartAfterDatabaseRetry() {
        startActivity(
            com.valoser.futacha.shared.util.appOpenIntent(this)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        // 11-8: this Activity sees :feature_ai once Play has fetched it.
        com.google.android.play.core.splitcompat.SplitCompat.installActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Splash Screen API (10-14): before super.onCreate so the launch theme becomes Theme.Futacha. The splash
        // stays only while an interrupted profile switch is being recovered, and never longer than
        // SPLASH_MAX_HOLD_MILLIS; the network services are not waited for (their screen has its own loading state).
        val splashStartedAt = android.os.SystemClock.uptimeMillis()
        val splashApp = application as? FutachaApplication
        // 12-S1 (design part 2, 1-4): a move to Room that is running keeps the splash for its first second, so a move
        // that finishes within it shows nothing and a longer one is followed by "準備中" instead of the first screen.
        val databaseProgress = CompatDatabases.migrationProgress(applicationContext)
        installSplashScreen().setKeepOnScreenCondition {
            val moving = databaseProgress.value?.let { !it.shouldShow(com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress.clockMillis()) } == true
            (splashApp != null && !splashApp.profileRecoveryComplete.value || moving) &&
                android.os.SystemClock.uptimeMillis() - splashStartedAt < SPLASH_MAX_HOLD_MILLIS
        }
        super.onCreate(savedInstanceState)
        // An intent through a launcher alias is a plain launch, and none makes a MainActivity in another app's task.
        when (aliasEntryOf(intent?.component?.className, MainActivity::class.java.name, isTaskRoot)) {
            AliasEntry.OwnDoor -> Unit
            AliasEntry.PlainLaunch -> intent?.let { setIntent(it.asPlainLaunch()) }
            AliasEntry.ToOwnTask -> {
                val _ = runCatching {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }.onFailure { error -> com.valoser.futacha.shared.util.Logger.w("MainActivity", "Bringing the app's own task forward failed: ${error.message}") }
                leftForTheOwnTask = true
                finish()
                return
            }
        }
        // The results waited for when the process ended are waited for again (each code once, kept if still known).
        savedInstanceState?.getIntArray(KEY_AWAITED_RESULT_CODES)?.forEach { code ->
            val _ = com.valoser.futacha.shared.util.noteActivityResultAwaited(code)
        }
        // A share or link delivered to the task's root replaces the task's own intent; opened again from Recents
        // after the app was left, that old share or link would be handled again (L151). It is a plain start.
        val incoming = intent?.takeIf { it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }
        // A share still waiting (for the unlock, for its app's answer) when the screen or the process went is read again.
        if (savedInstanceState == null) receiveSharedAttachment(incoming)
        else androidx.core.os.BundleCompat.getParcelable(savedInstanceState, KEY_WAITING_SHARE, android.net.Uri::class.java)?.let(::receiveSharedAttachment)
        lifecycleScope.launch {
            // Told only while the app is on screen; one not shown yet waits for it.
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                injectedAppStateStore.failureToTell.collect { message ->
                    if (message == null) return@collect
                    android.widget.Toast.makeText(this@MainActivity, message, android.widget.Toast.LENGTH_LONG).show()
                    injectedAppStateStore.failureWasTold(message)
                }
            }
        }
        val app = application as? FutachaApplication
        inAppUpdateController = AndroidInAppUpdateController.forActivity(
            activity = this,
            onFlexibleUpdateDownloaded = {
                // After "後で" the dialog stays away until the app process restarts or the snooze ends;
                // every resume re-checks the downloaded update and showed it again.
                if (!UpdateDialogSnooze.isSnoozed(android.os.SystemClock.elapsedRealtime())) {
                    didFlexibleUpdateCompletionFail = false
                    isFlexibleUpdateDownloaded = true
                }
            },
            onFlexibleUpdateCompletionFailed = {
                didFlexibleUpdateCompletionFail = true
                isFlexibleUpdateDownloaded = true
            }
        )
        inAppUpdateController.register()
        // 11-8 (N-5): a while after the first screen, someone with an AI editor turned on gets the runtime early.
        if (savedInstanceState == null) lifecycleScope.launch {
            kotlinx.coroutines.delay(AI_FEATURE_PREFETCH_DELAY_MILLIS)
            val installer = com.valoser.futacha.shared.media.analysis.AiFeatureInstallers.current ?: return@launch
            // Settings that cannot be read now fetch nothing early; the editor fetches it when it is opened.
            val settings = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { injectedAppStateStore.mediaFeatureSettings.first() }
                .onFailure { com.valoser.futacha.shared.util.Logger.e("MainActivity", "The editors' settings could not be read", it) }.getOrNull() ?: return@launch
            if (!settings.imageEditorEnabled && !settings.videoEditorEnabled) return@launch
            val models = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.valoser.futacha.shared.media.analysis.hasAnalysisModelFiles(applicationContext)
            }
            installer.prefetch(models)
        }
        lifecycleScope.launch {
            // Not read now: only an update that must be made is offered this time. The failure ended the app at its start.
            val updateCheckEnabled = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { injectedAppStateStore.isUpdateCheckEnabled.first() }
                .onFailure { com.valoser.futacha.shared.util.Logger.e("MainActivity", "The update setting could not be read", it) }.getOrDefault(false)
            inAppUpdateController.checkForNewUpdate(
                allowOptionalUpdate = updateCheckEnabled
            )
        }
        val restoredDeepLinks = if (savedInstanceState?.getBoolean(KEY_HAS_PENDING_DEEP_LINK_SNAPSHOT) == true) {
            PendingPlatformDeepLinks(
                ai = savedInstanceState.getString(KEY_PENDING_AI_DEEP_LINK).boundedPlatformDeepLinkOrNull(),
                thread = savedInstanceState.getString(KEY_PENDING_THREAD_DEEP_LINK).boundedPlatformDeepLinkOrNull(),
                shortcut = savedInstanceState.getString(KEY_PENDING_SHORTCUT).platformShortcutLinkOrNull(),
                threadReadAloudPostId = com.valoser.futacha.shared.audio.readAloudContinuePostIdOrNull(
                    savedInstanceState.getString(KEY_PENDING_THREAD_READ_ALOUD_POST_ID)
                )
            )
        } else {
            PendingPlatformDeepLinks().withIncoming(
                ai = incoming?.futachaAiDeepLinkOrNull(),
                thread = incoming?.futabaThreadDeepLinkOrNull(),
                shortcut = incoming?.dataString.platformShortcutLinkOrNull(),
                threadReadAloudPostId = incoming?.let(::readAloudPostIdOf)
            )
        }
        if (app == null || app.profileRecoveryComplete.value) {
            applyDurableThreadDeepLink(app, restoredDeepLinks)
        } else {
            // The pending navigation is stored for the profile an interrupted switch
            // was heading to; read it once that switch has been recovered (M-3).
            pendingDeepLinks = restoredDeepLinks
            lifecycleScope.launch {
                app.profileRecoveryComplete.first { it }
                applyDurableThreadDeepLink(app, pendingDeepLinks)
            }
        }
        enableEdgeToEdge()
        // Android 15 can retain the decor's legacy inset fitting on recreation.
        // Keep layout flags explicit as well as WindowCompat's modern setting.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        setContent {
            // 12-S1 (design part 2, 1-4): when the app's data cannot be opened, the stop screen comes first, in place
            // of every mode's screens (nothing below is composed, so no mode reads a store).
            val databaseStatus = remember { CompatDatabases.status(applicationContext) }.collectAsStateWithLifecycle().value
            var databaseRetrying by remember { mutableStateOf(false) }
            // P12-20: a retry or restore that ended without opening (a passing failure, or still opening after the
            // wait) keeps the stop screen in this process; it left for the normal screens on a process that never
            // restarted. Once the database opens after all, the process restarts as after a successful retry.
            // Gemini 12-07 M-01: saved across a rotation, and the stop screen stays while the restart below runs - the
            // modes' screens were composed for one frame when the database opened after a failed retry.
            // Gemini 12-07 r2 Low: saved with the process it failed in; a process started again (the old one killed in
            // the background) opens normally and does not restart once more for it.
            var databaseRetryFailedIn by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
            val databaseRetryFailed = databaseRetryFailedIn == DATABASE_RETRY_PROCESS_TOKEN
            androidx.compose.runtime.LaunchedEffect(databaseRetryFailed, databaseStatus) {
                if (databaseRetryFailed && databaseStatus is CompatDatabases.Status.Open) restartAfterDatabaseRetry()
            }
            if (showsDatabaseStopScreen(databaseStatus, databaseRetrying, databaseRetryFailed)) {
                val stopped = databaseStatus as? CompatDatabases.Status.Stopped
                    ?: CompatDatabases.Status.Stopped(
                        if (databaseRetrying) "確かめています" else "まだ開けませんでした。もう一度試してください",
                        null,
                    )
                // What "控えから戻す" would restore from (design 1-5), looked up off the main thread for each stop.
                val restoreSource by androidx.compose.runtime.produceState<com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore.Source?>(
                    null, stopped, databaseRetrying,
                ) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { CompatDatabases.restoreCandidate(applicationContext) }.getOrNull()
                    }
                }
                // P12-15: with the app lock on, "控えから戻す" waits for it (the password is a preference, readable now).
                val lockStore = remember(app) { app?.appStateStore }
                var restoreAwaitingUnlock by remember {
                    mutableStateOf<Pair<com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore.Source, String>?>(null)
                }
                val retryOpening: suspend () -> Unit = {
                    CompatDatabases.retry(applicationContext)
                    if (CompatDatabases.awaitOpen(applicationContext, timeoutMillis = DATABASE_RETRY_WAIT_MILLIS)) {
                        // Every store and startup job begins again from a clean start on the opened database.
                        restartAfterDatabaseRetry()
                    } else {
                        databaseRetryFailedIn = DATABASE_RETRY_PROCESS_TOKEN
                        databaseRetrying = false
                    }
                }
                val runRestore: (com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore.Source) -> Unit = { source ->
                        databaseRetrying = true
                        // The mark goes however the restore ends (an opened database restarts the process first).
                        lifecycleScope.launchAlwaysCleaning(cleanUp = { databaseRetrying = false }) {
                            val restored = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { CompatDatabases.restore(applicationContext, source) }
                                    .onFailure { com.valoser.futacha.shared.util.Logger.e("MainActivity", "Restoring the backup failed", it) }
                                    .isSuccess
                            }
                            if (restored) retryOpening() else {
                                android.widget.Toast.makeText(this@MainActivity, "控えから戻せませんでした", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                }
                val awaiting = restoreAwaitingUnlock
                if (awaiting != null && lockStore != null) {
                    DatabaseStopLockFrame {
                    com.valoser.futacha.shared.ui.DatabaseStopLockScreen(
                        stateStore = lockStore,
                        passwordHash = awaiting.second,
                        onUnlocked = {
                            restoreAwaitingUnlock = null
                            runRestore(awaiting.first)
                        },
                        onCancel = { restoreAwaitingUnlock = null },
                    )
                    }
                    return@setContent
                }
                // Gemini 12-07 M-02: one press at a time - a second press while the first read the password started a
                // second restore or lock screen.
                var restoreChecking by remember { mutableStateOf(false) }
                DatabaseStopScreen(
                    stopped,
                    retrying = databaseRetrying,
                    onRetry = {
                        // Gemini 12-07 r2 R2-M11: not while 控えから戻す reads the lock (a retry and a restore raced).
                        if (!restoreChecking && !databaseRetrying) {
                            databaseRetrying = true
                            lifecycleScope.launchAlwaysCleaning(cleanUp = { databaseRetrying = false }) { retryOpening() }
                        }
                    },
                    restoreSource = restoreSource,
                    onRestore = { source ->
                        // Read at the press, waiting for the preference (never skipping the lock while it loads).
                        if (!restoreChecking && !databaseRetrying) {
                        restoreChecking = true
                        lifecycleScope.launchAlwaysCleaning(cleanUp = { restoreChecking = false }) {
                            // A store that cannot be read, or none at all, does not restore (it could be hiding a lock).
                            val hash = try {
                                checkNotNull(lockStore) { "no app state store" }.appLockPasswordHash.first()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                android.widget.Toast.makeText(this@MainActivity, "控えから戻せませんでした", android.widget.Toast.LENGTH_LONG).show()
                                return@launchAlwaysCleaning
                            }
                            if (!hash.isNullOrBlank()) restoreAwaitingUnlock = source to hash else runRestore(source)
                        }
                        }
                    },
                )
                return@setContent
            }
            // 12-S1 (design part 2, 1-4): a move to Room that has run longer than 1 s stands in for the first screen.
            val migrationProgress = remember { CompatDatabases.migrationProgress(applicationContext) }.collectAsStateWithLifecycle().value
            if (migrationProgress != null && databaseStatus is CompatDatabases.Status.Opening) {
                var preparingShown by remember(migrationProgress.startedAtUptimeMillis) { mutableStateOf(false) }
                androidx.compose.runtime.LaunchedEffect(migrationProgress.startedAtUptimeMillis) {
                    val elapsed = com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress.clockMillis() - migrationProgress.startedAtUptimeMillis
                    kotlinx.coroutines.delay((com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress.SHOW_AFTER_MILLIS - elapsed).coerceAtLeast(0L))
                    preparingShown = true
                }
                if (preparingShown && showsDatabasePreparing(
                        databaseStatus, migrationProgress, com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress.clockMillis(),
                    )
                ) {
                    DatabasePreparingScreen(migrationProgress)
                    return@setContent
                }
            }
            val profileStore = remember(app) { app?.experienceProfileStore }
            val activeProfile = if (profileStore != null) {
                profileStore.activeProfile.collectAsStateWithLifecycle().value
            } else {
                com.valoser.futacha.shared.mode.ExperienceProfile.FUTACHA
            }
            val profileGeneration = if (profileStore != null) {
                profileStore.generation.collectAsStateWithLifecycle().value
            } else {
                0L
            }
            val profileScope = rememberCoroutineScope()
            var profileSwitchInProgress by remember { mutableStateOf(false) }
            var profileSessionActive by remember { mutableStateOf(true) }
            var profileSwitchError by remember { mutableStateOf<String?>(null) }
            var profileSwitchFailureNotice by remember { mutableStateOf<String?>(null) }
            val profileRecoveryComplete = app?.profileRecoveryComplete?.collectAsStateWithLifecycle()?.value ?: true
            val profileRecoveryFailure = app?.profileRecoveryFailure?.collectAsStateWithLifecycle()?.value
            androidx.compose.runtime.LaunchedEffect(Unit) {
                // The last switch was saved but its screen could not be started: said once, now.
                // Read off the main thread; cleared only once the message has been shown and closed.
                val pending = app?.unshownModeNotice?.let { notice ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { notice.pending() }
                }
                if (pending != null && profileSwitchFailureNotice == null) profileSwitchFailureNotice = pending
            }
            androidx.compose.runtime.LaunchedEffect(profileRecoveryFailure) {
                // Startup could not finish an interrupted switch, so nothing was
                // rolled back and commits stay refused: advise a restart (M4-1).
                if (profileRecoveryFailure != null && app.experienceProfileStore.readJournal() != null) {
                    profileSwitchFailureNotice = profileSwitchFailureMessage(profileRecoveryFailure, rolledBack = false)
                }
            }
            var pendingWatchAlertPermissionSession by remember {
                mutableStateOf<ExperienceProfileSessionToken?>(null)
            }
            var watchAlertPermissionResultMessage by remember { mutableStateOf<String?>(null) }
            // These dialogs sit outside FutachaApp, so they would open above its
            // lock overlay; hide (not dismiss) them until the app is unlocked (C-2).
            var isFutachaAppUnlocked by remember { mutableStateOf(false) }
            val fileSystem = injectedFileSystem
            val stateStore = injectedAppStateStore
            val networkServicesReady = networkServices.ready.collectAsStateWithLifecycle(initialValue = false).value
            val networkServicesError = networkServices.error.collectAsStateWithLifecycle(initialValue = null).value
            val httpClient = remember(networkServicesReady) {
                if (networkServicesReady) networkServices.screenHttp else null
            }
            val cookieRepository = injectedCookieRepository
            val versionChecker = remember(networkServicesReady) {
                networkServices.futabaHttp?.takeIf { networkServicesReady }
                    ?.let { createVersionChecker(applicationContext, it, BuildConfig.VERSION_NAME) }
            }
            val autoSavedThreadRepository = injectedAutoSavedThreadRepository
            androidx.compose.runtime.LaunchedEffect(stateStore) {
                // The launcher icon follows the setting whatever shows, also when a restore changes it in the background.
                @Suppress("CollectWhileStopped")
                stateStore.appIconVariant.collect { variant ->
                    com.valoser.futacha.shared.util.applyAppIconVariant(this@MainActivity, variant)
                }
            }
            androidx.compose.runtime.LaunchedEffect(activeProfile, app, stateStore) {
                val compatStore = app?.compatibilityStore ?: return@LaunchedEffect
                if (activeProfile.usesAppStateData) return@LaunchedEffect
                // The history is copied by the bridge below in every mode (plan B3); only the boards' first copy is here.
                // The boards' first copy between the two stores: a change made meanwhile must not be missed.
                @Suppress("CollectWhileStopped")
                stateStore.observedBoards.collect { boards ->
                    try {
                        if (boards.isNotEmpty()) compatStore.bootstrapBoardsIfNeeded(boards)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Throwable) {
                        // Same as before the shared-flow change: log and keep the
                        // app running; the next emission retries the import.
                        com.valoser.futacha.shared.util.Logger.e("MainActivity", "Compatibility bootstrap failed", failure)
                    }
                }
            }
            androidx.compose.runtime.LaunchedEffect(app, stateStore, activeProfile) {
                // The two profiles use different UI stores, but their boards,
                // history, and shared thread snapshots are one user dataset.
                // Keep the compatibility -> modern bridge alive even when the
                // app starts directly in Futacha mode; restricting it to a
                // compatibility session left data invisible until the user
                // switched modes once (issue #11). A failed update does not
                // stop it (L96).
                val compatibilityApp = app ?: return@LaunchedEffect
                bridgeProfileBoardsAndHistory(
                    stateStore,
                    compatibilityApp.compatibilityStore,
                    activeProfile.usesAppStateData
                ) { operation, failure ->
                    com.valoser.futacha.shared.util.Logger.e(
                        "MainActivity",
                        "Compatibility $operation bridge update failed",
                        failure
                    )
                }
            }
            // Remembered: a new instance (fresh lambdas) on every recomposition of
            // this scope, e.g. each app-lock change, replaced the static local
            // and recomposed all of FutachaApp (M4-4).
            val profileUiController = remember(
                app, profileStore, activeProfile, profileGeneration, profileSessionActive,
                profileSwitchInProgress, profileSwitchError, stateStore, profileScope
            ) { ExperienceProfileUiController(
                    isAvailable = app != null,
                    activeProfile = activeProfile,
                    sessionGeneration = profileGeneration,
                    isSessionActive = profileSessionActive,
                    switchInProgress = profileSwitchInProgress,
                    lastError = profileSwitchError,
                    isSessionAuthoritativelyCurrent = profileStore?.let { store ->
                        { token ->
                            store.isGenerationCommitAllowed(token.profile, token.generation)
                        }
                    },
                    requestSwitch = switchRequest@{ target ->
                        val application = app ?: return@switchRequest
                        if (target == activeProfile || profileSwitchInProgress) return@switchRequest
                        profileSwitchInProgress = true
                        profileSessionActive = false
                        val switchThreadNavigation = profileSwitchThreadNavigation(application)
                        profileScope.launch {
                            // The link stored for the target profile is removed again if the switch fails (M-6).
                            try {
                                profileSwitchError = null
                                if ((!target.usesAppStateData || !activeProfile.usesAppStateData) &&
                                    !application.compatibilityStore.isLoaded.value
                                ) {
                                    // Retry a cold/failed load before waiting for authoritative data.
                                    // Failure uses the existing switch error path, without copying placeholders.
                                    application.compatibilityStore.ensureInitialized()
                                }
                            // Make the cross-profile dataset authoritative before
                            // the new Activity is launched.  The collectors below
                            // normally do this continuously, but a switch can
                            // race the first Flow emission on a cold start.
                            if (!target.usesAppStateData) {
                                val boards = stateStore.readBoards()
                                val history = stateStore.readHistory()
                                application.compatibilityStore.bootstrapBoardsIfNeeded(boards)
                                // The boards as one list, with the changes of the mode being left (D-B1).
                                reconcileSharedBoards(
                                    stateStore, application.compatibilityStore, SharedBoardSide.of(activeProfile.usesAppStateData)
                                )
                                application.compatibilityStore.importModernHistory(history)
                            } else if (!activeProfile.usesAppStateData) {
                                reconcileSharedBoards(stateStore, application.compatibilityStore, SharedBoardSide.COMPAT)
                                val compatHistory = application.compatibilityStore.history.first()
                                val mergedBoards = stateStore.readBoards()
                                stateStore.updateHistory { currentHistory ->
                                    mergeCompatibilityHistory(currentHistory, compatHistory, mergedBoards)
                                }
                            }
                            withContext(Dispatchers.IO) {
                                switchThreadNavigation.beforeSwitch(pendingDeepLinks.thread, target)
                            }
                            val aliasManager = com.valoser.futacha.compat.AndroidLauncherAliasManager(applicationContext)
                            val aliasesBefore = withContext(Dispatchers.IO) { aliasManager.enabledAliases() }
                            application.modeSwitchCoordinator.switchTo(
                                target = target,
                                // Read from the store now: the screen's copy is "Current" until loaded, and a switch made
                                // right after launch saved that over the chosen icon (audit L40).
                                preferredFutachaIcon = stateStore.appIconVariant.first(),
                                // H-09: the icon change stays held (applyAppIconVariant above) until the app is hidden.
                                reconcileAliases = false,
                                quiesceOldProfile = {
                                    if (activeProfile.usesAppStateData) {
                                        // One limit for both waits (they each had 5 s, one after the other). Off the
                                        // main thread: a slow stop delays the switch, it does not freeze the screen.
                                        // Work still running after it is logged; the old mode's writes are refused
                                        // by the switch's generation from here on.
                                        val unfinished = quiesceWithin(
                                            MODE_SWITCH_QUIESCE_MILLIS,
                                            listOf(
                                                "background refresh" to { left ->
                                                    HistoryRefreshWorker.cancelAndAwait(BackgroundWork.of(applicationContext), left)
                                                },
                                                "watch sync" to { left -> application.awaitWatchSyncManagerOrNull()?.stopAndAwait(left) ?: true },
                                            ),
                                        )
                                        if (unfinished.isNotEmpty()) {
                                            com.valoser.futacha.shared.util.Logger.w(
                                                "MainActivity",
                                                "Mode switch went on with work not stopped in time: ${unfinished.joinToString()}"
                                            )
                                        }
                                    }
                                }
                            ).onSuccess {
                                // A mode switch is a profile-root navigation.
                                // Do not reinterpret the other profile's
                                // active tab as a deep link; doing so opened
                                // the last compatibility thread even when
                                // the user was on the catalog (#44). Genuine
                                // incoming platform deep links remain valid.
                                // From here on the switch is saved: nothing below may report it as rolled back.
                                // An alias lookup that fails is read as "may have changed" (the relaunch that waits).
                                val aliasesAfter = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { withContext(Dispatchers.IO) { aliasManager.enabledAliases() } }
                                    .getOrNull()
                                val alive = !isFinishing && !isDestroyed
                                // H-09: only a started Activity may start the new root itself.
                                val started = alive && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                                val thread = pendingDeepLinks.thread
                                val newRoot = CommittedProfileRoot(
                                    relaunchFromFront = { link -> application.relaunchProfileRootFrom(this@MainActivity, link) },
                                    scheduleRelaunch = { link -> application.scheduleProfileRootRelaunch(threadDeepLink = link, expectedProfile = target) },
                                    finish = { finish() },
                                    onUnshown = { error ->
                                        com.valoser.futacha.shared.util.Logger.e("MainActivity", "The mode was switched; its screen could not be started", error)
                                        profileSwitchError = error.message ?: "モードを切り替えられませんでした"
                                        // Saved, not rolled back: starting the app again opens the new mode.
                                        profileSwitchFailureNotice = profileSwitchFailureMessage(error, rolledBack = false)
                                        profileSessionActive = true
                                    },
                                )
                                when {
                                    // B-3 (a): nothing for the launcher to settle; start from the front Activity.
                                    started && aliasesAfter != null && aliasesAfter == aliasesBefore -> newRoot.show(fromFront = true, thread)
                                    started -> newRoot.show(fromFront = false, thread)
                                    // Gemini 12-07 r2 R2-M08: the user left meanwhile. The new root starts when they come
                                    // back, never from the background (API 26-28 brought the app forward over them).
                                    alive -> lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                                        override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                                            owner.lifecycle.removeObserver(this)
                                            newRoot.show(fromFront = true, thread)
                                        }
                                    })
                                    // Going away: the next start opens the new mode.
                                    else -> Unit
                                }
                            }.onFailure { error ->
                                withContext(Dispatchers.IO) {
                                    // Kept when the rollback failed: the next launch completes the switch (M4-2).
                                    switchThreadNavigation.afterFailedSwitch(error)
                                }
                                profileSwitchError = error.message ?: "モードを切り替えられませんでした"
                                // The coordinator rolled the switch back unless that failed too,
                                // or recovering an earlier interrupted switch failed (M4-1).
                                profileSwitchFailureNotice = profileSwitchFailureMessage(
                                    error,
                                    rolledBack = error.suppressed.isEmpty()
                                )
                                profileSessionActive = true
                            }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                com.valoser.futacha.shared.util.Logger.e(
                                    "MainActivity",
                                    "Profile switch failed before commit",
                                    failure
                                )
                                withContext(Dispatchers.IO) {
                                    switchThreadNavigation.afterFailedSwitch()
                                }
                                profileSwitchError = failure.message ?: "モードを切り替えられませんでした"
                                profileSwitchFailureNotice = profileSwitchFailureMessage(failure, rolledBack = true)
                                profileSessionActive = true
                            } finally {
                                profileSwitchInProgress = false
                            }
                        }
                    }
                ) }
            // Without FutachaApp on screen there is no lock overlay to stay under.
            val isFutachaAppShown = profileSessionActive && profileRecoveryComplete &&
                networkServicesError == null
            val mayShowActivityDialogs = isFutachaAppUnlocked || !isFutachaAppShown
            CompositionLocalProvider(
                LocalExperienceProfileUiController provides profileUiController
            ) {
                if (profileSessionActive && profileRecoveryComplete) {
                    fun commitWatchAlertSettingIfCurrent(
                        enabled: Boolean,
                        session: ExperienceProfileSessionToken
                    ) {
                        profileScope.launch {
                            try {
                                if (
                                    // Futaber shares the Futacha app state, so its switch commits here too.
                                    session.profile.usesAppStateData &&
                                    isExperienceProfileSessionCurrent(session, profileUiController)
                                ) {
                                    if (!stateStore.setWatchAlertEnabled(enabled)) {
                                        watchAlertPermissionResultMessage = WATCH_ALERT_NOT_SAVED
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                com.valoser.futacha.shared.util.Logger.e(
                                    "MainActivity",
                                    "Watch alert setting update failed",
                                    failure
                                )
                            }
                        }
                    }
                    val notificationPermissionLauncher =
                        rememberExperienceProfileActivityResultLauncher(
                            contract = ActivityResultContracts.RequestPermission()
                        ) { granted, session ->
                            pendingWatchAlertPermissionSession = null
                            if (granted) {
                                commitWatchAlertSettingIfCurrent(enabled = true, session = session)
                            } else {
                                watchAlertPermissionResultMessage =
                                    "通知権限が許可されなかったため、監視ワード自動アラートはOFFのままです。"
                            }
                        }
                    if (networkServicesError != null) {
                        // 再試行 builds the network services again (L125: iOS offers one;
                        // before, the only way out was restarting the app).
                        com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                            com.valoser.futacha.shared.ui.FutachaStartupErrorScreen(
                                message = "通信機能の初期化に失敗しました。再試行するか、アプリを再起動してください。",
                                onRetry = networkServices::retry
                            )
                        }
                    } else {
                        FutachaApp(
                            stateStore = stateStore,
                            versionChecker = versionChecker,
                            httpClient = httpClient,
                            imageTransport = if (networkServicesReady) networkServices.imageTransport else null,
                            sharedRepository = if (networkServicesReady) networkServices.boardRepository else null,
                            sharedHistoryRefresher = if (networkServicesReady) networkServices.historyRefresher else null,
                            fileSystem = fileSystem,
                            cookieRepository = cookieRepository,
                            autoSavedThreadRepository = autoSavedThreadRepository,
                            platformAiDeepLink = pendingDeepLinks.ai,
                            onPlatformAiDeepLinkConsumed = { consumed ->
                                consumeAiDeepLink(consumed)
                            },
                            platformThreadDeepLink = pendingDeepLinks.thread,
                            platformThreadDeepLinkPreapprovedBoardRegistration =
                                pendingThreadBoardRegistrationApproved,
                            platformThreadDeepLinkReadAloudPostId = pendingDeepLinks.threadReadAloudPostId,
                            onPlatformThreadDeepLinkConsumed = { consumed ->
                                consumeThreadDeepLink(consumed)
                            },
                            platformShortcut = pendingDeepLinks.shortcut,
                            onPlatformShortcutConsumed = { consumed -> consumeShortcut(consumed) },
                            onWatchAlertSettingChangeRequested = { enabled ->
                                val session = ExperienceProfileSessionToken(
                                    profile = activeProfile,
                                    generation = profileGeneration
                                )
                                when (
                                    resolveWatchAlertPermissionAction(
                                        requestedEnabled = enabled,
                                        runtimePermissionRequired =
                                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
                                        permissionGranted = ContextCompat.checkSelfPermission(
                                            this,
                                            Manifest.permission.POST_NOTIFICATIONS
                                        ) == PackageManager.PERMISSION_GRANTED
                                    )
                                ) {
                                    WatchAlertPermissionAction.DISABLE ->
                                        commitWatchAlertSettingIfCurrent(enabled = false, session = session)
                                    WatchAlertPermissionAction.ENABLE_IMMEDIATELY ->
                                        commitWatchAlertSettingIfCurrent(enabled = true, session = session)
                                    WatchAlertPermissionAction.EXPLAIN_AND_REQUEST_PERMISSION ->
                                        pendingWatchAlertPermissionSession = session
                                }
                            },
                            // Registered off the screen's thread; the outbox keeps the reports when WorkManager does not.
                            onArchiveReportEnqueued = { sendableCount ->
                                val _ = (app?.applicationScope ?: lifecycleScope).launch {
                                    ArchiveReportWorker.enqueueAfterView(BackgroundWork.of(applicationContext), sendableCount)
                                        .logIfNotStored("archive reports after a view")
                                }
                            },
                            // The stored switch is followed, in order (ArchiveReportWorker.followSwitch), not the value
                            // given here: an earlier change still on its way never undoes a later one.
                            onArchiveReportEnabledChanged = { _ ->
                                val store = app?.compatibilityStore
                                if (store != null) {
                                    val _ = (app?.applicationScope ?: lifecycleScope).launch {
                                        ArchiveReportWorker.followSwitch(BackgroundWork.of(applicationContext), store)
                                            .onSuccess { it.logIfNotStored("archive report switch") }
                                            .onFailure { com.valoser.futacha.shared.util.Logger.w("ArchiveReportWorker", "archive report switch not followed: $it") }
                                    }
                                }
                            },
                            onCurrentThreadChanged = {},
                            experienceProfile = activeProfile,
                            compatibilityStore = app?.compatibilityStore,
                            onExitApplication = { finish() },
                            onAppUnlockedChanged = { unlocked -> isFutachaAppUnlocked = unlocked }
                        )
                    }
                    pendingWatchAlertPermissionSession?.takeIf { isFutachaAppUnlocked }?.let { session ->
                        com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                            AlertDialog(
                                onDismissRequest = { pendingWatchAlertPermissionSession = null },
                                title = { Text("通知を許可") },
                                text = {
                                    Text(
                                        "監視ワードに一致した新着スレを通知するため、Androidの通知権限が必要です。続けるとシステムの確認画面が開きます。"
                                    )
                                },
                                confirmButton = {
                                    TextButton(
                                        onClick = {
                                            pendingWatchAlertPermissionSession = null
                                            if (isExperienceProfileSessionCurrent(session, profileUiController)) {
                                                runCatching {
                                                    notificationPermissionLauncher.launch(
                                                        Manifest.permission.POST_NOTIFICATIONS
                                                    )
                                                }.onFailure {
                                                    watchAlertPermissionResultMessage =
                                                        "通知権限の確認画面を開けませんでした。監視ワード自動アラートはOFFのままです。"
                                                }
                                            }
                                        }
                                    ) { Text("続ける") }
                                },
                                dismissButton = {
                                    TextButton(
                                        onClick = { pendingWatchAlertPermissionSession = null }
                                    ) { Text("キャンセル") }
                                }
                            )
                        }
                    }
                    watchAlertPermissionResultMessage?.takeIf { isFutachaAppUnlocked }?.let { message ->
                        com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                            AlertDialog(
                                onDismissRequest = { watchAlertPermissionResultMessage = null },
                                title = { Text(if (message == WATCH_ALERT_NOT_SAVED) "設定を保存できませんでした" else "通知は有効になっていません") },
                                text = { Text(message) },
                                confirmButton = {
                                    TextButton(
                                        onClick = { watchAlertPermissionResultMessage = null }
                                    ) { Text("OK") }
                                }
                            )
                        }
                    }
                    // An older watch app talked to this phone (Phase 9, 9-1): a banner, not a notification.
                    val outdatedWatchNode = OutdatedWatchNotice.observe().collectAsStateWithLifecycle().value
                    if (outdatedWatchNode != null && isFutachaAppUnlocked) {
                        com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                            OutdatedWatchBanner(onDismiss = { OutdatedWatchNotice.dismiss(applicationContext, outdatedWatchNode) })
                        }
                    }
                } else {
                    com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                        androidx.compose.material3.Surface(modifier = androidx.compose.ui.Modifier.fillMaxSize()) {
                            androidx.compose.foundation.layout.Box(
                                modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                                contentAlignment = androidx.compose.ui.Alignment.Center
                            ) {
                                androidx.compose.foundation.layout.Column(
                                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                                ) {
                                    androidx.compose.material3.CircularProgressIndicator()
                                    androidx.compose.material3.Text("モードを切り替えています…")
                                }
                            }
                        }
                    }
                }
            }
            profileSwitchFailureNotice?.takeIf { mayShowActivityDialogs }?.let { message ->
                val dismissProfileSwitchFailureNotice = {
                    profileSwitchFailureNotice = null
                    if (message == UNSHOWN_MODE_MESSAGE) app?.unshownModeNotice?.let { notice ->
                        profileScope.launch(kotlinx.coroutines.Dispatchers.IO) { notice.acknowledge() }
                    }
                    app?.acknowledgeProfileRecoveryFailure()
                    Unit
                }
                com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                    AlertDialog(
                        onDismissRequest = dismissProfileSwitchFailureNotice,
                        title = { Text("モードを切り替えられませんでした") },
                        text = { Text(message) },
                        confirmButton = {
                            TextButton(onClick = dismissProfileSwitchFailureNotice) { Text("OK") }
                        }
                    )
                }
            }
            if (isFlexibleUpdateDownloaded && mayShowActivityDialogs) {
                com.valoser.futacha.shared.ui.theme.FutachaActivityTheme(stateStore) {
                    AlertDialog(
                        onDismissRequest = {
                            isFlexibleUpdateDownloaded = false
                            didFlexibleUpdateCompletionFail = false
                            UpdateDialogSnooze.snooze(android.os.SystemClock.elapsedRealtime())
                        },
                        title = { Text("アップデートの準備ができました") },
                        text = {
                            Text(
                                if (didFlexibleUpdateCompletionFail) {
                                    "アップデートを適用できませんでした。もう一度お試しください。"
                                } else {
                                    "新しいバージョンをダウンロードしました。再起動して更新します。"
                                }
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    isFlexibleUpdateDownloaded = false
                                    didFlexibleUpdateCompletionFail = false
                                    inAppUpdateController.completeFlexibleUpdate()
                                }
                            ) { Text(if (didFlexibleUpdateCompletionFail) "再試行" else "再起動して更新") }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    isFlexibleUpdateDownloaded = false
                                    didFlexibleUpdateCompletionFail = false
                                    UpdateDialogSnooze.snooze(android.os.SystemClock.elapsedRealtime())
                                }
                            ) { Text("後で") }
                        }
                    )
                }
            }
        }
        // Register after Compose has installed its normal BackHandler so the
        // overlay callback remains the highest-priority predictive-back hook.
        window.decorView.post {
            // An activity finished at once (a recreation, a deep link that closes it) is gone before this runs: its
            // dispatcher gets no callback (it was registered there with nothing to unregister it).
            if (isDestroyed) return@post
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerCompatBackAnimationCallback()
            }
        }
    }

    private fun profileSwitchThreadNavigation(app: FutachaApplication) = ProfileSwitchThreadNavigation(
        ask = { url, target -> app.experienceProfileStore.askPendingThreadNavigation(url, target) },
        save = { request -> app.experienceProfileStore.savePendingThreadNavigation(request) },
        clear = { request ->
            // A failed cleanup must not fail (or mask the result of) the switch.
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                if (request == null) app.experienceProfileStore.clearAnyPendingThreadNavigation()
                else app.experienceProfileStore.clearPendingThreadNavigation(request)
            }
                .onFailure { error ->
                    com.valoser.futacha.shared.util.Logger.e(
                        "MainActivity",
                        "Failed to clear pending thread navigation",
                        error
                    )
                }
        }
    )

    private fun applyDurableThreadDeepLink(app: FutachaApplication?, base: PendingPlatformDeepLinks) {
        val request = app?.experienceProfileStore?.readPendingThreadNavigation(app.experienceProfileStore.readActiveProfile())
        val durableThreadDeepLink = request?.url?.boundedPlatformDeepLinkOrNull()
        pendingDeepLinks = if (base.thread != null) {
            base
        } else {
            base.copy(thread = durableThreadDeepLink, threadReadAloudPostId = null)
        }
        durableThreadRequest = request?.takeIf { durableThreadDeepLink != null && pendingDeepLinks.thread == durableThreadDeepLink }
        pendingThreadBoardRegistrationApproved = durableThreadRequest != null
        // An ask whose link can never be opened would be read at every start: it goes now.
        if (request != null && durableThreadDeepLink == null) acknowledgeThreadRequest(app, request)
    }

    /** Removes [request] (only that ask), off the screen; a failure is logged and the ask is read again at the next start. */
    private fun acknowledgeThreadRequest(app: FutachaApplication, request: com.valoser.futacha.compat.PendingThreadNavigation) {
        app.applicationScope.launch {
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                app.experienceProfileStore.clearPendingThreadNavigation(request)
            }.onFailure { error ->
                com.valoser.futacha.shared.util.Logger.e("MainActivity", "Failed to acknowledge pending thread navigation", error)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::inAppUpdateController.isInitialized) {
            inAppUpdateController.resumeUpdateIfNeeded()
        }
        recoverSupportPurchasesIfDue()
    }

    /** An approved pending purchase is consumed here too, not only when the support screen opens (P0-4). */
    private fun recoverSupportPurchasesIfDue() {
        val now = System.currentTimeMillis()
        // Process-wide: a MainActivity recreated (rotation) mid-run would otherwise start a second run.
        if (!supportRecoveryRunning.compareAndSet(false, true)) return
        lifecycleScope.launch {
            try {
                // Read off the main thread: on a resume its first read of the file used to hold the screen.
                val prefs = withContext(Dispatchers.IO) {
                    getSharedPreferences(SUPPORT_RECOVERY_PREFS, MODE_PRIVATE).also { it.getLong(KEY_SUPPORT_RECOVERY_AT, 0L) }
                }
                if (!com.valoser.futacha.shared.billing.isSupportPurchaseRecoveryDue(prefs.getLong(KEY_SUPPORT_RECOVERY_AT, 0L), now)) {
                    return@launch
                }
                // Recorded only after the owned purchases were read: a failed run (offline, cancelled
                // in the background) is tried again on the next resume instead of a day later.
                if (com.valoser.futacha.shared.billing.newSupportPurchaseRecoveryClient(this@MainActivity).recoverAndClose()) {
                    prefs.edit { putLong(KEY_SUPPORT_RECOVERY_AT, now) }
                }
            } finally {
                supportRecoveryRunning.set(false)
            }
        }
    }

    // Gemini 12-07 r2 R2-H5: a held icon change waits while a result is awaited (the Activity Result API starts every
    // launcher through these two). The codes are the process's (kept through a remaking of this Activity) and saved
    // with the instance state (restored after the process ended while the other app showed).

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        val counted = requestCode >= 0 && com.valoser.futacha.shared.util.noteActivityResultAwaited(requestCode)
        try {
            super.startActivityForResult(intent, requestCode, options)
        } catch (failure: RuntimeException) {
            if (counted) resultReturned(requestCode)
            throw failure
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startIntentSenderForResult(
        intent: android.content.IntentSender, requestCode: Int, fillInIntent: Intent?,
        flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?
    ) {
        val counted = requestCode >= 0 && com.valoser.futacha.shared.util.noteActivityResultAwaited(requestCode)
        try {
            super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
        } catch (failure: Exception) {
            if (counted) resultReturned(requestCode)
            throw failure
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        resultReturned(requestCode)
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun resultReturned(requestCode: Int) {
        com.valoser.futacha.shared.util.noteActivityResultReturned(requestCode)
    }

    override fun onStart() {
        super.onStart()
        // A recheck of a held icon change posted by an earlier stop no longer applies (2026-12-15).
        com.valoser.futacha.shared.util.noteLauncherActivityStarted()
    }

    override fun onStop() {
        super.onStop()
        // API 37 closes the visible task when a launcher alias changes, so an
        // icon selected in settings is applied once the app is off screen (G-12).
        com.valoser.futacha.shared.util.applyDeferredAppIconVariantOnStop(this)
    }

    override fun onDestroy() {
        // A result is still waited for by the Activity made again in its place; only a finished one never gets it.
        // Not when this one only passed the app's own task forward: the waits are the MainActivity's there.
        if (isFinishing && !leftForTheOwnTask) com.valoser.futacha.shared.util.forgetActivityResultsAwaited()
        if (::inAppUpdateController.isInitialized) {
            inAppUpdateController.unregister()
        }
        compatBackAnimationCallback?.let { callback ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
            }
        }
        compatBackAnimationCallback = null
        super.onDestroy()
    }

    /**
     * The other modes keep the callback for the Activity's whole life, as before. ふたちゃ (owner 2026-12-09: standard
     * components) hooks Back only while a thread is registered on [BackGestureBus] (shown, drawer closed, no
     * search): everywhere else Back goes straight to Compose's handlers, and the system's predictive back (the
     * back-to-home preview, the drawer's own back animation) works.
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerCompatBackAnimationCallback() {
        val profileStore = (application as? FutachaApplication)?.experienceProfileStore
        if (profileStore == null) {
            setCompatBackAnimationCallbackRegistered(true)
            return
        }
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                profileStore.activeProfile,
                modeBackGestures.registered
            ) { profile, threadRegistered ->
                isCompatBackAnimationCallbackWanted(profile, threadRegistered)
            }.collect(::setCompatBackAnimationCallbackRegistered)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun setCompatBackAnimationCallbackRegistered(wanted: Boolean) {
        val current = compatBackAnimationCallback
        if (wanted && current == null) {
            val callback = ThreadDrawerBackAnimationCallback(modeBackGestures) {
                onBackPressedDispatcher.onBackPressed()
            }
            compatBackAnimationCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                callback
            )
        } else if (!wanted && current != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(current)
            compatBackAnimationCallback = null
        }
    }

    private var incomingAttachmentJob: kotlinx.coroutines.Job? = null

    /** The file of the share [incomingAttachmentJob] has not finished with; saved with the screen. */
    private var waitingShare: android.net.Uri? = null

    private fun receiveSharedAttachment(incoming: Intent?) {
        when (val share = sharedAttachmentOf(incoming)) {
            SharedAttachment.None -> Unit
            // A share all the same: it takes the place of the earlier one, and says that it could not be read.
            SharedAttachment.Unreadable -> receiveSharedAttachment(null as android.net.Uri?)
            is SharedAttachment.File -> receiveSharedAttachment(share.uri)
        }
    }

    /** [uri]: null for a share without a file that can be read. */
    private fun receiveSharedAttachment(uri: android.net.Uri?) {
        incomingAttachmentJob?.cancel()
        waitingShare = uri
        incomingAttachmentJob = lifecycleScope.launch {
            // This app reads its own providers' files, which other apps cannot: a share pointing at one is read only
            // when it is a picture or a video the app would share itself (saved media shared back to a post), never a
            // never-shared one (kept attachments, drawings, the cookies' JSON) (receivedShareReadable).
            // Nothing is read, and the earlier share is not taken back, until the app is shown unlocked.
            // G18: then the earlier share is taken back at once, so it cannot be attached while this one loads.
            val message = com.valoser.futacha.shared.ui.board.IncomingSharedAttachment.receive(
                untilShownUnlocked = { com.valoser.futacha.shared.ui.AppShownUnlocked.awaitShownUnlocked() },
                allowed = {
                    uri == null || kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.valoser.futacha.shared.ui.toshiaki.receivedShareReadable(this@MainActivity, uri)
                    }
                },
                read = {
                    if (uri == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.valoser.futacha.shared.ui.picker.readImageDataFromUri(this@MainActivity, uri, 32_000_000L)
                    }
                }
            )
            if (waitingShare === uri) waitingShare = null
            android.widget.Toast.makeText(this@MainActivity, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(sent: Intent) {
        super.onNewIntent(sent)
        // Delivered to this MainActivity, which is in the app's own task: an intent through an alias is a plain launch.
        val intent = when (aliasEntryOf(sent.component?.className, MainActivity::class.java.name, isTaskRoot = true)) {
            AliasEntry.OwnDoor -> sent
            AliasEntry.PlainLaunch, AliasEntry.ToOwnTask -> sent.asPlainLaunch()
        }
        receiveSharedAttachment(intent)
        val ai = intent.futachaAiDeepLinkOrNull()
        val thread = intent.futabaThreadDeepLinkOrNull()
        val shortcut = intent.dataString.platformShortcutLinkOrNull()
        if (ai == null && thread == null && shortcut == null) return
        setIntent(intent)
        pendingDeepLinks = pendingDeepLinks.withIncoming(
            ai = ai, thread = thread, shortcut = shortcut, threadReadAloudPostId = readAloudPostIdOf(intent)
        )
        if (thread != null) pendingThreadBoardRegistrationApproved = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putIntArray(KEY_AWAITED_RESULT_CODES, com.valoser.futacha.shared.util.activityResultsAwaitedCodes())
        outState.putParcelable(KEY_WAITING_SHARE, waitingShare)
        outState.putBoolean(KEY_HAS_PENDING_DEEP_LINK_SNAPSHOT, true)
        outState.putString(KEY_PENDING_AI_DEEP_LINK, pendingDeepLinks.ai)
        outState.putString(KEY_PENDING_THREAD_DEEP_LINK, pendingDeepLinks.thread)
        outState.putString(KEY_PENDING_SHORTCUT, pendingDeepLinks.shortcut)
        outState.putString(KEY_PENDING_THREAD_READ_ALOUD_POST_ID, pendingDeepLinks.threadReadAloudPostId)
        super.onSaveInstanceState(outState)
    }

    private fun consumeAiDeepLink(consumed: String) {
        val updated = pendingDeepLinks.consumeAi(consumed)
        if (updated == pendingDeepLinks) return
        pendingDeepLinks = updated
        clearConsumedIntentData(consumed)
    }

    private fun consumeThreadDeepLink(consumed: String) {
        val updated = pendingDeepLinks.consumeThread(consumed)
        if (updated == pendingDeepLinks) return
        pendingDeepLinks = updated
        pendingThreadBoardRegistrationApproved = false
        // Only the ask this screen read and opened: a later ask of the same thread (another switch) stays for its screen.
        val opened = durableThreadRequest?.takeIf { threadRequestOpenedBy(it, consumed) }
        if (opened != null) {
            durableThreadRequest = null
            (application as? FutachaApplication)?.let { app -> acknowledgeThreadRequest(app, opened) }
        }
        clearConsumedIntentData(consumed)
    }

    private fun consumeShortcut(consumed: String) {
        val updated = pendingDeepLinks.consumeShortcut(consumed)
        if (updated == pendingDeepLinks) return
        pendingDeepLinks = updated
        clearConsumedIntentData(consumed)
    }

    private fun clearConsumedIntentData(consumed: String) {
        val current = intent ?: return
        if (current.dataString != consumed) return
        setIntent(Intent(current).apply { data = null })
    }

    internal fun pendingDeepLinksForTest(): PendingPlatformDeepLinks = pendingDeepLinks

    private fun Intent.futachaAiDeepLinkOrNull(): String? {
        val raw = dataString.boundedPlatformDeepLinkOrNull() ?: return null
        val uri = data ?: return null
        if (uri.scheme != "futacha" || uri.host != "ai") {
            return null
        }
        return raw
    }

    private fun Intent.futabaThreadDeepLinkOrNull(): String? {
        if (action == Intent.ACTION_SEND) return sharedThreadTextOrNull()
        val raw = dataString.boundedPlatformDeepLinkOrNull() ?: return null
        if (!incomingLinkNamesOnlyItsHost(raw)) return null
        val uri = data ?: return null
        if (uri.scheme !in setOf("http", "https")) return null
        // AM-B6: an あいもげ thread link (the main manifest's nijiurachan.net filter) opens while あいもげ is on; with it off the
        // app says so instead of opening a board it cannot read.
        when (com.valoser.futacha.shared.site.aimogeIncomingLinkOf(raw)) {
            com.valoser.futacha.shared.site.AimogeIncomingLink.OPEN -> return raw
            com.valoser.futacha.shared.site.AimogeIncomingLink.UNAVAILABLE -> {
                android.widget.Toast.makeText(
                    this@MainActivity, com.valoser.futacha.shared.site.AIMOGE_UNAVAILABLE_MESSAGE, android.widget.Toast.LENGTH_LONG
                ).show()
                return null
            }
            com.valoser.futacha.shared.site.AimogeIncomingLink.NOT_AIMOGE -> Unit
        }
        if (!isTrustedFutabaDeepLinkHost(uri.host)) return null
        if (!Regex("/.+/res/[0-9]+\\.htm/?", RegexOption.IGNORE_CASE).matches(uri.path.orEmpty())) return null
        return raw
    }

    /** A shared text (a browser's share) opens the first thread address in it; other text is refused (may 1449258130). */
    private fun Intent.sharedThreadTextOrNull(): String? {
        if (type?.startsWith("text/plain") != true) return null
        // Another app's extras: one that does not unparcel (a class this app does not have) reads as no text, not a crash.
        val text = runCatching { getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull().orEmpty()
        val url = com.valoser.futacha.shared.ui.InAppThreadLinks.firstIn(text)?.boundedPlatformDeepLinkOrNull()
            ?.takeIf(::incomingLinkNamesOnlyItsHost)
        if (url == null) {
            android.widget.Toast.makeText(this@MainActivity, SHARED_TEXT_NOT_A_THREAD, android.widget.Toast.LENGTH_LONG).show()
            return null
        }
        if (com.valoser.futacha.shared.site.aimogeIncomingLinkOf(url) ==
            com.valoser.futacha.shared.site.AimogeIncomingLink.UNAVAILABLE) {
            android.widget.Toast.makeText(
                this@MainActivity, com.valoser.futacha.shared.site.AIMOGE_UNAVAILABLE_MESSAGE, android.widget.Toast.LENGTH_LONG
            ).show()
            return null
        }
        return url
    }

    private companion object {
        val supportRecoveryRunning = java.util.concurrent.atomic.AtomicBoolean(false)
        const val SUPPORT_RECOVERY_PREFS = "support_purchase_recovery"
        const val KEY_SUPPORT_RECOVERY_AT = "last_run_at"
        const val SHARED_TEXT_NOT_A_THREAD = "共有された文字にスレッドのURLがありません"
        /** The old mode's background work is given this long, all together, to stop at a mode switch. */
        const val MODE_SWITCH_QUIESCE_MILLIS = 8_000L

        fun profileSwitchFailureMessage(error: Throwable, rolledBack: Boolean): String =
            com.valoser.futacha.shared.mode.modeSwitchFailureMessage(error, rolledBack)

        const val KEY_HAS_PENDING_DEEP_LINK_SNAPSHOT = "pending_deep_link_snapshot"
        const val KEY_PENDING_AI_DEEP_LINK = "pending_ai_deep_link"
        const val KEY_PENDING_THREAD_DEEP_LINK = "pending_thread_deep_link"
        const val KEY_PENDING_SHORTCUT = "pending_shortcut"
        const val KEY_AWAITED_RESULT_CODES = "awaited_result_codes"
        const val KEY_WAITING_SHARE = "waiting_share"
        const val KEY_PENDING_THREAD_READ_ALOUD_POST_ID = "pending_thread_read_aloud_post_id"
    }
}

@androidx.compose.runtime.Composable
private fun OutdatedWatchBanner(onDismiss: () -> Unit) {
    androidx.compose.material3.Surface(
        modifier = androidx.compose.ui.Modifier
            .fillMaxWidth()
            .statusBarsPadding(),
        color = androidx.compose.material3.MaterialTheme.colorScheme.tertiaryContainer,
        shadowElevation = 4.dp
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = androidx.compose.ui.Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Text(
                text = OUTDATED_WATCH_NOTICE,
                modifier = androidx.compose.ui.Modifier.weight(1f),
                color = androidx.compose.material3.MaterialTheme.colorScheme.onTertiaryContainer
            )
            TextButton(onClick = onDismiss) { Text("閉じる") }
        }
    }
}

/** Upper bound for holding the launch splash while a profile switch is recovered (10-14). */
internal const val SPLASH_MAX_HOLD_MILLIS = 1_000L

/** 11-8: how long after the first screen the AI runtime is asked for early (start-up work comes first). */
internal const val AI_FEATURE_PREFETCH_DELAY_MILLIS = 10_000L

/** How long "もう一度試す" waits for the database's new opening before the stop screen offers it again. */
internal const val DATABASE_RETRY_WAIT_MILLIS = 120_000L

/** This process, as saved with a failed retry: a saved failure counts only in the process it happened in. */
internal val DATABASE_RETRY_PROCESS_TOKEN: String = java.util.UUID.randomUUID().toString()

/** The change of the watch-word alert was not stored: the switch shows the old value again. */
private const val WATCH_ALERT_NOT_SAVED = "監視ワード自動アラートの設定を変更できませんでした。もう一度お試しください。"
