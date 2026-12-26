package com.valoser.futacha.shared.ui

import androidx.lifecycle.flowWithLifecycle
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import coil3.compose.LocalPlatformContext
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommandId
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest
import com.valoser.futacha.shared.analytics.AnalyticsTracker
import com.valoser.futacha.shared.analytics.CrashReporter
import com.valoser.futacha.shared.analytics.PerformanceTracker
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateSeedDefaults
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.SettingsRecoveryNotices
import com.valoser.futacha.shared.ui.board.boards.mockBoardSummaries
import com.valoser.futacha.shared.ui.board.boards.mockThreadHistory
import com.valoser.futacha.shared.ui.board.HistoryViewSettings
import com.valoser.futacha.shared.ui.board.HistoryViewSettingsBinding
import com.valoser.futacha.shared.ui.board.LocalHistoryViewSettingsBinding
import com.valoser.futacha.shared.ui.board.PlatformBackgroundLifecycleEffect
import com.valoser.futacha.shared.ui.image.CATALOG_IMAGE_DISK_CACHE_DIR
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.rememberFutachaImageLoader
import com.valoser.futacha.shared.ui.image.ConfigureOriginalMediaCache
import com.valoser.futacha.shared.ui.image.LocalOriginalMediaSource
import com.valoser.futacha.shared.ui.image.splitImageDiskBudget
import com.valoser.futacha.shared.media.source.OriginalMediaSession
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.ui.image.LocalMediaFeatureSettings
import com.valoser.futacha.shared.ui.image.LocalMediaFeatureUpdater
import com.valoser.futacha.shared.media.prompt.PromptMediaSource
import com.valoser.futacha.shared.ui.image.LocalMediaFeatureGate
import com.valoser.futacha.shared.ui.theme.FutachaTheme
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.CLASSIC_IMAGE_CACHE_LOCATION_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.CLASSIC_IMAGE_CACHE_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.CLASSIC_CATALOG_IMAGE_CACHE_LOCATION_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.CLASSIC_CATALOG_IMAGE_CACHE_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.CLASSIC_IMAGE_PARALLEL_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.parseCompatCatalogImageCacheQuotaBytes
import com.valoser.futacha.shared.classic.parseCompatImageCacheQuotaBytes
import com.valoser.futacha.shared.classic.parseCompatImageParallelism
import com.valoser.futacha.shared.ui.image.parseCompatCacheLocation
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.detectDevicePerformanceProfile
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.DevicePerformanceProfile
import com.valoser.futacha.shared.version.VersionChecker
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource
import com.valoser.futacha.shared.util.StateRef

private const val TAG = "FutachaApp"
private const val AI_HANDLED_COMMAND_ID_MAX_COUNT = 128
private const val LIGHTWEIGHT_SHARED_IMAGE_CACHE_BYTES = 128L * 1024 * 1024

private data class FutachaStartupTheme(
    val mode: ThemeMode,
    val palette: ThemePalette
)

@OptIn(ExperimentalTime::class)
@Composable
fun FutachaApp(
    stateStore: AppStateStore,
    boardList: List<BoardSummary> = mockBoardSummaries,
    history: List<ThreadHistoryEntry> = mockThreadHistory,
    versionChecker: VersionChecker? = null,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp? = null,
    imageTransport: com.valoser.futacha.shared.media.transport.FutachaImageTransport? = null,
    originalMediaSession: OriginalMediaSession? = imageTransport?.originalMediaSession,
    sharedRepository: BoardRepository? = null,
    sharedHistoryRefresher: HistoryRefresher? = null,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = null,
    cookieRepository: CookieRepository? = null,
    autoSavedThreadRepository: SavedThreadRepository? = null,
    /**
     * iOS owns its compatibility SQLite store in the native host.  Supplying
     * this optional handler lets only that host perform a manual compat-history
     * refresh without changing Android's existing ToshiakiApp behavior.
     */
    compatibilityHistoryRefresh: (suspend () -> Result<String>)? = null,
    platformAiDeepLink: String? = null,
    onPlatformAiDeepLinkConsumed: (String) -> Unit = {},
    /** iOS can own the single-consumer bridge and inject commands here. */
    platformAiCommand: FutachaAiCommand? = null,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    consumeAiCommandBridge: Boolean = true,
    platformThreadDeepLink: String? = null,
    platformThreadDeepLinkPreapprovedBoardRegistration: Boolean = false,
    /**
     * 12-8: the continue-reading shortcut's post for [platformThreadDeepLink]; only the ふたちゃ mode opens the thread
     * at it (plan chapter 3, 7 A). The frozen modes open the link as without it.
     */
    platformThreadDeepLinkReadAloudPostId: String? = null,
    onPlatformThreadDeepLinkConsumed: (String) -> Unit = {},
    platformBoardDeepLink: String? = null,
    onPlatformBoardDeepLinkConsumed: (String) -> Unit = {},
    /** A launcher shortcut link (`futacha://shortcut/...`, 10-14); consumed once it is handled or ignored. */
    platformShortcut: String? = null,
    onPlatformShortcutConsumed: (String) -> Unit = {},
    onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)? = null,
    onArchiveReportEnqueued: (Int) -> Unit = {},
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    /**
     * Keeps the currently visible modern-mode thread available to the Android
     * profile switch bridge.  The compatibility profile is hosted by a new
     * Activity after a mode switch, so a purely Compose-local navigation state
     * cannot carry the active thread across that boundary.
     */
    onCurrentThreadChanged: (String?) -> Unit = {},
    experienceProfile: ExperienceProfile = ExperienceProfile.FUTACHA,
    compatibilityStore: ClassicStore? = null,
    onExitApplication: () -> Unit = {},
    /**
     * Reports whether the app content is visible (lock state resolved and
     * unlocked). iOS uses it to keep its native saved-HTML sheet, which is
     * presented outside Compose, behind the app lock (H7).
     */
    onAppUnlockedChanged: (Boolean) -> Unit = {},
    /**
     * Called synchronously when the lock is engaged on leaving the app, outside composition (a host's own windows above
     * Compose, such as iOS's in-app browser, stop composition from running until they are gone).
     */
    onSessionLocked: () -> Unit = {},
    initialPerformanceProfile: DevicePerformanceProfile = DevicePerformanceProfile(false, false)
) {
    val platformContext = LocalPlatformContext.current
    LaunchedEffect(platformContext) {
        // Firebase initialization may synchronously touch SharedPreferences or
        // Remote Config.  Keep it off the Compose/Main dispatcher; rendering
        // the first screen must not depend on analytics being ready.
        withContext(AppDispatchers.io) {
            AnalyticsTracker.configure(platformContext)
            PerformanceTracker.configure(platformContext)
            CrashReporter.configure(platformContext)
        }
    }
    val devicePerformanceProfile by produceState(
        initialValue = initialPerformanceProfile,
        key1 = platformContext
    ) {
        value = withContext(AppDispatchers.io) {
            detectDevicePerformanceProfile(platformContext)
        }
    }
    // Resolve the persisted palette before drawing any app-owned surface.
    // Initializing collectAsState with Classic produced a visible classic/light
    // frame before a saved dark/custom palette arrived (#53).
    val startupTheme by produceState<FutachaStartupTheme?>(
        initialValue = null,
        key1 = stateStore
    ) {
        // A read that keeps failing starts on the default theme (the app lock still fails closed on its own): the
        // failure went up to no one, and the app ended at its start.
        value = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            combine(stateStore.themeMode, stateStore.themePalette) { mode, palette ->
                FutachaStartupTheme(mode, palette)
            }.first()
        }.getOrElse { failure ->
            com.valoser.futacha.shared.util.Logger.e("FutachaApp", "The theme could not be read; the default is used", failure)
            FutachaStartupTheme(
                com.valoser.futacha.shared.state.decodeThemeModeValue(null),
                com.valoser.futacha.shared.state.decodeThemePaletteValue(null),
            )
        }
    }
    // Read the app-lock state concurrently with the theme; reading it only after
    // the theme arrived added a frame (and a spinner) to every cold start.
    // A read failure fails closed with a retry button instead of leaving the
    // loading spinner on screen forever.
    // The app lock, the update check and the compatibility AI queue live in the Activity's ViewModel (11-4 (a)).
    val appLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val appViewModel: FutachaAppViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        key = FutachaAppViewModel.key(experienceProfile, stateStore)
    ) {
        // The application context: the runtime lives as long as this ViewModel, past a recreated Activity.
        val applicationContext = platformContext.applicationContext
        FutachaAppViewModel(
            stateStore,
            compatibilityStore,
            createSpeechRuntime = { com.valoser.futacha.shared.audio.SpeechRuntime(applicationContext) },
            createAnalysisModels = { gate ->
                com.valoser.futacha.shared.media.analysis.ModelStore(gate,
                    directory = { com.valoser.futacha.shared.media.analysis.modelStoreDirectory(applicationContext) },
                    downloader = { com.valoser.futacha.shared.media.analysis.HttpModelDownloader() })
            },
            lastingWork = appLastingWork,
        )
    }
    // Handed over as it changes: it is null until the Activity's network services are ready (audit A1).
    LaunchedEffect(appViewModel, versionChecker) { appViewModel.setVersionChecker(versionChecker) }
    val appLockLoadAttempt by appViewModel.appLockLoadAttempt.collectAsState()
    val startupAppLockHash by appViewModel.appLockHash.collectAsState()
    val appLockHolder = appViewModel.appLockHolder
    // A new composition starts locked (audit B5). The ViewModel's session is locked in an effect, which runs after
    // the first frame is composed; until it has run, this composition takes the session for locked, so nothing of
    // the app is drawn first. (Not done inside remember: composition must not have side effects.)
    var sessionLockedForThisComposition by remember(appViewModel) { mutableStateOf(false) }
    LaunchedEffect(appViewModel) {
        appViewModel.onAppContentEntersComposition()
        sessionLockedForThisComposition = true
    }
    // The same explicit retry must restart a failed native policy subscription;
    // restarting only the UI reader would leave protection latched on forever.
    PlatformAppLockSnapshotProtection(stateStore, appLockHolder, retryGeneration = appLockLoadAttempt)
    val sessionUnlocked by appLockHolder.sessionUnlocked.collectAsState()
    val isUnlockedForSession = sessionUnlocked && sessionLockedForThisComposition
    val appLockAttempts by appViewModel.appLockAttempts.collectAsState()
    val appLockAttemptsLoaded = appLockAttempts.loaded
    val appLockPersistedAttempts = appLockAttempts.state
    val onAppLockAttemptsChanged: (AppLockAttemptState) -> Unit = appViewModel::saveAppLockAttempts
    // Once the app tree has been shown it stays composed while relocked: tearing
    // it down on every ON_STOP (which Android also sends for the app's own image
    // and folder pickers) discarded drafts, attachments, picker results and the
    // open thread.  The lock is drawn as an opaque, input-blocking overlay.
    val appTreeShown = remember { mutableStateOf(false) }
    val appLockGate = resolveFutachaAppLockGate(
        storedHash = startupAppLockHash,
        isUnlockedForSession = isUnlockedForSession,
        loadingSentinel = APP_LOCK_HASH_LOADING,
        errorSentinel = APP_LOCK_HASH_ERROR
    )
    val currentOnAppUnlockedChanged by rememberUpdatedState(onAppUnlockedChanged)
    val currentOnSessionLocked by rememberUpdatedState(onSessionLocked)
    val isAppUnlocked = startupTheme != null && appLockGate == FutachaAppLockGate.Unlocked
    SideEffect { appLockHolder.setContentVisible(isAppUnlocked) }
    DisposableEffect(isAppUnlocked) {
        currentOnAppUnlockedChanged(isAppUnlocked)
        onDispose { if (isAppUnlocked) currentOnAppUnlockedChanged(false) }
    }
    if (startupTheme == null) return
    val resolvedStartupTheme = startupTheme ?: return
    if (compatibilityStore != null) {
        // Asked whether or not the tree was shown: without a lock it is shown before the first load ended, and a load that
        // failed after that left an endless wait with no 再試行.
        // A failed load keeps the shared data private (M7). Every mode, the lock screen's
        // attempt counter and the image settings wait for it, so offer a retry (M74).
        val compatibilityLoaded by compatibilityStore.isLoaded.collectAsState()
        val compatibilityLoadFailed by compatibilityStore.loadFailed.collectAsState()
        if (!compatibilityLoaded && compatibilityLoadFailed) {
            // On lasting work: the retry changes the very state this screen shows by.
            val retryWork = rememberLastingWork()
            FutachaTheme(
                themeMode = resolvedStartupTheme.mode,
                themePalette = resolvedStartupTheme.palette
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    FutachaStoreLoadErrorScreen(onRetry = { retryWork.launch { compatibilityStore.retryLoading() } })
                }
            }
            return
        }
    }
    if (!appTreeShown.value && appLockGate != FutachaAppLockGate.Unlocked) {
        // Compatibility owns a separate persisted palette. Painting the
        // modern loading surface before that palette is available produces a
        // clearly visible Futacha/classic flash during every cold start (#53).
        // Keep the preview window untouched until both the lock state and the
        // compatibility preferences can be resolved.
        if (appLockGate == FutachaAppLockGate.Loading &&
            experienceProfile == ExperienceProfile.TOSHIAKI_COMPAT
        ) return
        FutachaTheme(
            themeMode = resolvedStartupTheme.mode,
            themePalette = resolvedStartupTheme.palette
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                FutachaAppLockGateContent(
                    gate = appLockGate,
                    passwordHash = startupAppLockHash.orEmpty(),
                    onUnlocked = appLockHolder::unlockSession,
                    onRetry = appViewModel::retryAppLockLoad,
                    persistedAttempts = appLockPersistedAttempts,
                    onAttemptsChanged = onAppLockAttemptsChanged,
                    attemptsLoaded = appLockAttemptsLoaded,
                    onMigrateLegacyHash = { password, hash -> val _ = stateStore.migrateAppLockPasswordHash(password, hash) },
                    deviceCredentialStore = stateStore
                )
            }
        }
        return
    }
    if (!appTreeShown.value) {
        SideEffect { appTreeShown.value = true }
    }
    // LOADING/ERROR sentinels are non-null too, so this stays registered
    // while the lock state is being re-read.
    if (startupAppLockHash != null) {
        PlatformBackgroundLifecycleEffect {
            // Runs synchronously in ON_STOP / didEnterBackground, before any
            // command delivered in the background can read the lock state.
            appLockHolder.lockSession()
            currentOnSessionLocked()
        }
    }
    val isAppHidden = appLockGate != FutachaAppLockGate.Unlocked
    val postingInFlight = remember { PostingInFlight() }
    Box(modifier = Modifier.fillMaxSize()) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (isAppHidden) Modifier.clearAndSetSemantics { } else Modifier)
    ) {
        CompositionLocalProvider(
            LocalFutachaAppUnlocked provides !isAppHidden,
            LocalFutachaAppLockHolder provides appLockHolder,
            LocalAppLockStateStore provides stateStore,
            LocalPostingInFlight provides postingInFlight,
            com.valoser.futacha.shared.ui.board.LocalThreadSearchJumpState provides
                remember(experienceProfile) { com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpState() },
            com.valoser.futacha.shared.ui.board.LocalFutachaAppVersion provides
                versionChecker?.currentVersion.orEmpty()
        ) {
        FutachaAppContent(
            appViewModel = appViewModel,
            stateStore = stateStore,
            boardList = boardList,
            history = history,
            versionChecker = versionChecker,
            httpClient = httpClient,
            imageTransport = imageTransport,
            originalMediaSession = originalMediaSession,
            sharedRepository = sharedRepository,
            sharedHistoryRefresher = sharedHistoryRefresher,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            autoSavedThreadRepository = autoSavedThreadRepository,
            compatibilityHistoryRefresh = compatibilityHistoryRefresh,
            platformAiDeepLink = platformAiDeepLink,
            onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
            platformAiCommand = platformAiCommand,
            onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
            consumeAiCommandBridge = consumeAiCommandBridge,
            platformThreadDeepLinkFromHost = platformThreadDeepLink,
            platformThreadDeepLinkPreapprovedBoardRegistration = platformThreadDeepLinkPreapprovedBoardRegistration,
            platformThreadDeepLinkReadAloudPostId = platformThreadDeepLinkReadAloudPostId,
            onPlatformThreadDeepLinkConsumedFromHost = onPlatformThreadDeepLinkConsumed,
            platformBoardDeepLink = platformBoardDeepLink,
            onPlatformBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
            platformShortcut = platformShortcut,
            onPlatformShortcutConsumed = onPlatformShortcutConsumed,
            onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            onCurrentThreadChanged = onCurrentThreadChanged,
            experienceProfile = experienceProfile,
            compatibilityStore = compatibilityStore,
            onExitApplication = onExitApplication,
            platformContext = platformContext,
            devicePerformanceProfile = devicePerformanceProfile,
            resolvedStartupTheme = resolvedStartupTheme
        )
        // Reclaims ZIP staging files left by a save that was killed (E-5).
        fileSystem?.let { fs ->
            LaunchedEffect(fs) {
                com.valoser.futacha.shared.service.sweepStaleZipStagingFiles(fs)
                // And the media kept for a ZIP save that was cut off and never taken up again (audit B2).
                com.valoser.futacha.shared.service.sweepStaleZipResumeFolders(fs)
            }
        }
        }
    }
    if (isAppHidden) {
        FutachaTheme(
            themeMode = resolvedStartupTheme.mode,
            themePalette = resolvedStartupTheme.palette
        ) {
            FutachaAppLockOverlay {
                FutachaAppLockGateContent(
                    gate = appLockGate,
                    passwordHash = startupAppLockHash.orEmpty(),
                    onUnlocked = appLockHolder::unlockSession,
                    onRetry = appViewModel::retryAppLockLoad,
                    persistedAttempts = appLockPersistedAttempts,
                    onAttemptsChanged = onAppLockAttemptsChanged,
                    attemptsLoaded = appLockAttemptsLoaded,
                    onMigrateLegacyHash = { password, hash -> val _ = stateStore.migrateAppLockPasswordHash(password, hash) },
                    deviceCredentialStore = stateStore
                )
            }
        }
    }
    }
}

@OptIn(ExperimentalTime::class)
@Composable
private fun FutachaAppContent(
    appViewModel: FutachaAppViewModel,
    stateStore: AppStateStore,
    boardList: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    versionChecker: VersionChecker?,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp?,
    imageTransport: com.valoser.futacha.shared.media.transport.FutachaImageTransport?,
    originalMediaSession: OriginalMediaSession?,
    sharedRepository: BoardRepository?,
    sharedHistoryRefresher: HistoryRefresher?,
    fileSystem: com.valoser.futacha.shared.util.FileSystem?,
    cookieRepository: CookieRepository?,
    autoSavedThreadRepository: SavedThreadRepository?,
    compatibilityHistoryRefresh: (suspend () -> Result<String>)?,
    platformAiDeepLink: String?,
    onPlatformAiDeepLinkConsumed: (String) -> Unit,
    platformAiCommand: FutachaAiCommand?,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit,
    consumeAiCommandBridge: Boolean,
    platformThreadDeepLinkFromHost: String?,
    platformThreadDeepLinkPreapprovedBoardRegistration: Boolean,
    platformThreadDeepLinkReadAloudPostId: String?,
    onPlatformThreadDeepLinkConsumedFromHost: (String) -> Unit,
    platformBoardDeepLink: String?,
    onPlatformBoardDeepLinkConsumed: (String) -> Unit,
    platformShortcut: String?,
    onPlatformShortcutConsumed: (String) -> Unit,
    onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)?,
    onArchiveReportEnqueued: (Int) -> Unit,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    onCurrentThreadChanged: (String?) -> Unit,
    experienceProfile: ExperienceProfile,
    compatibilityStore: ClassicStore?,
    onExitApplication: () -> Unit,
    platformContext: coil3.PlatformContext,
    devicePerformanceProfile: DevicePerformanceProfile,
    resolvedStartupTheme: FutachaStartupTheme
) {
    val isAppUnlocked = LocalFutachaAppUnlocked.current
    // may 1447453911: a thread URL typed in the app goes the way of a link handed in by the OS.
    val inAppThreadLink by InAppThreadLinks.pending.collectAsState()
    val platformThreadDeepLink = platformThreadDeepLinkFromHost ?: inAppThreadLink
    val onPlatformThreadDeepLinkConsumed: (String) -> Unit = { consumed ->
        if (platformThreadDeepLinkFromHost == null && consumed == inAppThreadLink) InAppThreadLinks.consume(consumed)
        else onPlatformThreadDeepLinkConsumedFromHost(consumed)
    }
    val appLock = LocalFutachaAppLockHolder.current ?: remember {
        FutachaAppLockHolder().apply {
            openSessionWithoutLock()
            setContentVisible(true)
        }
    }
    // Launcher shortcuts (10-14) are taken here in every mode, after the unlock, so a shortcut left pending is
    // never replayed by a later mode switch. Only ふたちゃ mode has the screens; the others stay on their first
    // screen (decision S-2).
    var futachaShortcutRequest by remember { mutableStateOf<PlatformShortcut?>(null) }
    val latestOnPlatformShortcutConsumed by rememberUpdatedState(onPlatformShortcutConsumed)
    LaunchedEffect(platformShortcut) {
        val raw = platformShortcut?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        appLock.awaitUnlocked()
        val shortcut = PlatformShortcut.parse(raw)
        latestOnPlatformShortcutConsumed(raw)
        if (shortcut != null && experienceProfile == ExperienceProfile.FUTACHA) futachaShortcutRequest = shortcut
    }
    // Keep the update check above the profile split so compatibility-mode
    // users receive the same notification as modern-mode users.
    // The check runs in the Activity's ViewModel: once, and again only when the setting changes (11-4 (a)).
    LaunchedEffect(appViewModel) { appViewModel.startUpdateCheck() }
    val updateInfo by appViewModel.updateInfo.collectAsState()
    updateInfo?.takeIf { isAppUnlocked }?.let { info ->
        LaunchedEffect(info, versionChecker) { versionChecker?.onUpdateShown(info) }
        UpdateNotificationDialog(
            updateInfo = info,
            onDismiss = appViewModel::dismissUpdate
        )
    }

    val promptPrivacyEnabled by stateStore.isPrivacyFilterEnabled.collectAsState(true)
    val promptPrivacyEnabledRef = StateRef({ promptPrivacyEnabled })
    val storedMediaFeatureSettings by stateStore.mediaFeatureSettings.collectAsState(null)
    val mediaFeatureSettings by remember { derivedStateOf { storedMediaFeatureSettings ?: MediaFeatureSettings.Disabled } }
    val mediaFeatureSettingsRef = StateRef({ mediaFeatureSettings })
    // The gate and the model store are the Activity's ViewModel's (12-6); the gate is per state store as before.
    val mediaFeatureGate = appViewModel.mediaFeatureGate
    // Only settings that were read: the stand-in ended every permit when the screen was made again.
    SideEffect { storedMediaFeatureSettings?.let(mediaFeatureGate::update) }
    // The Activity's ViewModel owns the runtime (12-6); leaving composition stops the reading and the download.
    val speechRuntime = appViewModel.speechRuntime
    DisposableEffect(appViewModel) { onDispose { appViewModel.onAppContentLeavesComposition() } }
    LaunchedEffect(isAppUnlocked) { if (!isAppUnlocked) speechRuntime.stop() }
    com.valoser.futacha.shared.audio.SpeechNoticeHost(speechRuntime)
    val analysisModels = appViewModel.analysisModels
    val promptMediaSource = remember(originalMediaSession, mediaFeatureGate, platformContext) {
        originalMediaSession?.let { PromptMediaSource(it, mediaFeatureGate,
            readLocalMetadata = { url -> com.valoser.futacha.shared.media.prompt.readLocalGenerationMetadata(url, platformContext) }) }
    }
    DisposableEffect(promptMediaSource) { onDispose { promptMediaSource?.close() } }
    val updateMediaFeatures: suspend ((MediaFeatureSettings) -> MediaFeatureSettings) -> Unit = { change ->
        stateStore.updateMediaFeatureSettings(change)
        mediaFeatureGate.update(stateStore.mediaFeatureSettings.first())
    }
    // Leaving the composition is not turning a feature off: the gate stays, and a picture picked meanwhile is taken.

    if (experienceProfile == ExperienceProfile.TOSHIAKI_COMPAT && compatibilityStore != null) {
        ToshiakiModeRoot(
            appViewModel = appViewModel,
            appLock = appLock,
            autoSavedThreadRepository = autoSavedThreadRepository,
            compatibilityHistoryRefresh = compatibilityHistoryRefresh,
            compatibilityStore = compatibilityStore,
            consumeAiCommandBridge = consumeAiCommandBridge,
            cookieRepository = cookieRepository,
            devicePerformanceProfile = devicePerformanceProfile,
            fileSystem = fileSystem,
            httpClient = httpClient,
            imageTransport = imageTransport,
            isAppUnlocked = isAppUnlocked,
            mediaFeatureSettingsRef = mediaFeatureSettingsRef,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onExitApplication = onExitApplication,
            onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
            onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
            onPlatformBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
            onPlatformThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
            originalMediaSession = originalMediaSession,
            platformAiCommand = platformAiCommand,
            platformAiDeepLink = platformAiDeepLink,
            platformBoardDeepLink = platformBoardDeepLink,
            platformContext = platformContext,
            platformThreadDeepLink = platformThreadDeepLink,
            platformThreadDeepLinkPreapprovedBoardRegistration = platformThreadDeepLinkPreapprovedBoardRegistration,
            promptMediaSource = promptMediaSource,
            promptPrivacyEnabledRef = promptPrivacyEnabledRef,
            sharedHistoryRefresher = sharedHistoryRefresher,
            sharedRepository = sharedRepository,
            stateStore = stateStore,
            updateMediaFeatures = updateMediaFeatures,
            versionChecker = versionChecker,
        )
        return
    }
    if (experienceProfile == ExperienceProfile.FUTABER || experienceProfile == ExperienceProfile.FTUTTER) {
        FutaberFtutterModeRoot(
            appViewModel = appViewModel,
            appLock = appLock,
            autoSavedThreadRepository = autoSavedThreadRepository,
            boardList = boardList,
            compatibilityStore = compatibilityStore,
            consumeAiCommandBridge = consumeAiCommandBridge,
            cookieRepository = cookieRepository,
            devicePerformanceProfile = devicePerformanceProfile,
            experienceProfile = experienceProfile,
            fileSystem = fileSystem,
            history = history,
            httpClient = httpClient,
            imageTransport = imageTransport,
            isAppUnlocked = isAppUnlocked,
            mediaFeatureSettingsRef = mediaFeatureSettingsRef,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
            onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
            onPlatformBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
            onPlatformThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
            onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
            originalMediaSession = originalMediaSession,
            platformAiCommand = platformAiCommand,
            platformAiDeepLink = platformAiDeepLink,
            platformBoardDeepLink = platformBoardDeepLink,
            platformContext = platformContext,
            platformThreadDeepLink = platformThreadDeepLink,
            promptMediaSource = promptMediaSource,
            promptPrivacyEnabledRef = promptPrivacyEnabledRef,
            sharedHistoryRefresher = sharedHistoryRefresher,
            sharedRepository = sharedRepository,
            stateStore = stateStore,
            updateMediaFeatures = updateMediaFeatures,
            versionChecker = versionChecker,
        )
        return
    }
    // What the screen shows: each change is a move, after which a link, a shortcut or an open still waiting shows
    // nothing (ScreenMoves).
    val screenMoves = remember { ScreenMoves() }
    var navigationState by rememberSaveable(stateSaver = FutachaNavigationState.Saver) {
        mutableStateOf(FutachaNavigationState())
    }.rememberMovedBy(screenMoves)
    val navigationStateRef = StateRef({ navigationState }, { navigationState = it })
    var historyViewSettings by rememberSaveable(stateSaver = HistoryViewSettings.Saver) {
        mutableStateOf(HistoryViewSettings.Default)
    }
    val observedRuntimeState = rememberFutachaObservedRuntimeState(
        stateStore = stateStore,
        boardList = boardList,
        history = history,
        versionChecker = versionChecker,
        fileSystem = fileSystem,
        platformContext = platformContext,
        isThreadScreenVisible = navigationState.selectedThreadId != null,
        initialThemeMode = resolvedStartupTheme.mode,
        initialThemePalette = resolvedStartupTheme.palette
    )
    FutachaTheme(
        themeMode = observedRuntimeState.themeMode,
        themePalette = observedRuntimeState.themePalette
    ) {
        // Notices share the active screen's theme. A separate theme host also
        // paints system bars, even when the notice itself has nothing to show.
        SettingsRecoveryNoticeDialog()
        // After the recovery notice, which may explain why a list cannot be read (L87).
        if (SettingsRecoveryNotices.notice.collectAsState().value == null) UnreadableWordListsDialog(stateStore)
        val persistedLightweightMode by produceState<Boolean?>(
            initialValue = null,
            key1 = stateStore
        ) {
            // The app's root: the image loader and the workers read it whatever screen shows, in the background too.
            @Suppress("CollectWhileStopped")
            stateStore.isLightweightModeEnabled
                .catch { error ->
                    if (error is CancellationException) throw error
                    Logger.e(TAG, "Failed to load lightweight mode preference", error)
                    value = devicePerformanceProfile.isLowSpec
                }
                .collect { enabled ->
                    value = enabled
                }
        }
        // Wait for the stored image settings as well: loaders built from the
        // placeholder before the store has loaded were rebuilt right after.
        val imagePreferences = remember(compatibilityStore) {
            (compatibilityStore?.let { store ->
                kotlinx.coroutines.flow.flow {
                    store.isLoaded.first { it }
                    store.preferences.collect { emit(it) }
                }
            } ?: kotlinx.coroutines.flow.flowOf(emptyMap<String, String>()))
                .map { preferences -> preferences.filterKeys { it in setOf(
                    CLASSIC_IMAGE_CACHE_PREFERENCE_KEY, CLASSIC_IMAGE_CACHE_LOCATION_PREFERENCE_KEY,
                    CLASSIC_IMAGE_PARALLEL_PREFERENCE_KEY, CLASSIC_CATALOG_IMAGE_CACHE_PREFERENCE_KEY,
                    CLASSIC_CATALOG_IMAGE_CACHE_LOCATION_PREFERENCE_KEY
                ) } }.distinctUntilChanged()
        }
        val loadedSharedFeaturePreferences by imagePreferences.collectAsState<Map<String, String>, Map<String, String>?>(
            if (compatibilityStore == null) emptyMap() else null
        )
        val sharedFeaturePreferences = loadedSharedFeaturePreferences
        if (persistedLightweightMode == null || sharedFeaturePreferences == null) {
            Surface(modifier = Modifier.fillMaxSize()) {
                FutachaAppLockLoadingScreen()
            }
            return@FutachaTheme
        }
        val shouldUseLightweightMode = persistedLightweightMode == true || devicePerformanceProfile.isLowSpec
        // An explicit quota wins; otherwise Lightweight mode keeps its smaller budget.
        val sharedImageCacheBytes = sharedFeaturePreferences[CLASSIC_IMAGE_CACHE_PREFERENCE_KEY]
            ?.let(::parseCompatImageCacheQuotaBytes)
            ?: if (shouldUseLightweightMode) LIGHTWEIGHT_SHARED_IMAGE_CACHE_BYTES else parseCompatImageCacheQuotaBytes(null)
        val sharedCacheLocation = parseCompatCacheLocation(sharedFeaturePreferences[CLASSIC_IMAGE_CACHE_LOCATION_PREFERENCE_KEY])
        val sharedImageParallelism = parseCompatImageParallelism(sharedFeaturePreferences[CLASSIC_IMAGE_PARALLEL_PREFERENCE_KEY])
        val diskBudget = splitImageDiskBudget(sharedImageCacheBytes)
        ConfigureOriginalMediaCache(originalMediaSession, platformContext, diskBudget.originals, sharedCacheLocation)
        val imageLoader = rememberFutachaImageLoader(
            lightweightMode = shouldUseLightweightMode,
            performanceProfile = devicePerformanceProfile,
            httpClient = httpClient,
            imageTransport = imageTransport,
            originalMediaStore = promptMediaSource,
            diskCacheBytesOverride = if (originalMediaSession == null) sharedImageCacheBytes else diskBudget.images,
            cacheLocation = sharedCacheLocation,
            parallelismOverride = sharedImageParallelism
        )
        val catalogImageLoader = rememberFutachaImageLoader(
            lightweightMode = shouldUseLightweightMode, performanceProfile = devicePerformanceProfile,
            httpClient = httpClient, imageTransport = imageTransport, originalMediaStore = promptMediaSource,
            diskCacheBytesOverride = parseCompatCatalogImageCacheQuotaBytes(sharedFeaturePreferences[CLASSIC_CATALOG_IMAGE_CACHE_PREFERENCE_KEY]),
            cacheLocation = parseCompatCacheLocation(sharedFeaturePreferences[CLASSIC_CATALOG_IMAGE_CACHE_LOCATION_PREFERENCE_KEY]),
            parallelismOverride = sharedImageParallelism, diskCacheDirectoryName = CATALOG_IMAGE_DISK_CACHE_DIR
        )
        // Key only on the catalog loader: replacing the thread loader alone must
        // not shut down the catalog loader that is still in use.
        val latestImageLoader = androidx.compose.runtime.rememberUpdatedState(imageLoader)
        DisposableEffect(catalogImageLoader) {
            onDispose { if (catalogImageLoader !== latestImageLoader.value) catalogImageLoader.shutdown() }
        }
        DisposableEffect(imageLoader) {
            onDispose {
                runCatching {
                    imageLoader.shutdown()
                }.onFailure { e ->
                    Logger.e("FutachaApp", "Failed to shutdown ImageLoader", e)
                }
            }
        }
        val historyImageRepositories = com.valoser.futacha.shared.ui.image.rememberHistoryImageRepositories(
            fileSystem, autoSavedThreadRepository
        )
        val highQualityThumbnailMode = com.valoser.futacha.shared.ui.image.rememberHighQualityThumbnailMode(compatibilityStore)
        val thumbnailGifAnimation = com.valoser.futacha.shared.ui.image.rememberThumbnailGifAnimation(compatibilityStore)
        CompositionLocalProvider(
            com.valoser.futacha.shared.ui.image.LocalHistoryImageRepositories provides historyImageRepositories,
            LocalFutachaImageLoader provides imageLoader,
            com.valoser.futacha.shared.ui.image.LocalHighQualityThumbnailMode provides highQualityThumbnailMode,
            com.valoser.futacha.shared.ui.image.LocalThumbnailGifAnimation provides thumbnailGifAnimation,
            LocalOriginalMediaSource provides promptMediaSource,
            LocalMediaFeatureSettings provides mediaFeatureSettings,
            LocalMediaFeatureUpdater provides updateMediaFeatures,
            com.valoser.futacha.shared.ui.image.LocalPromptContentVisible provides !promptPrivacyEnabled,
            LocalMediaFeatureGate provides mediaFeatureGate,
            com.valoser.futacha.shared.ui.media.LocalAnalysisModelStore provides analysisModels,
            com.valoser.futacha.shared.audio.LocalSpeechRuntime provides speechRuntime,
            LocalHistoryViewSettingsBinding provides HistoryViewSettingsBinding(
                settings = historyViewSettings,
                onSettingsChanged = { historyViewSettings = it }
            )
        ) {
            com.valoser.futacha.shared.ui.media.DeviceImageEditingHost(fileSystem, stateStore) {
            com.valoser.futacha.shared.ui.board.ProvideFutachaSharedFeatures(
                store = compatibilityStore, httpClient = httpClient, repository = sharedRepository,
                fileSystem = fileSystem, cookieRepository = cookieRepository,
                appStateStore = stateStore,
                catalogImageLoader = catalogImageLoader,
                appVersion = versionChecker?.currentVersion ?: "1.0",
                onArchiveReportEnqueued = onArchiveReportEnqueued,
                onArchiveReportEnabledChanged = onArchiveReportEnabledChanged
            ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                val coroutineScope = rememberCoroutineScope()
                val saveableStateHolder = rememberSaveableStateHolder()
                val mixStateHolder = rememberSaveableStateHolder()
                val confirmMixMembers = com.valoser.futacha.shared.ui.board.mix.rememberMixR18Confirmation(compatibilityStore)

                LaunchedEffect(Unit) {
                    stateStore.setScrollDebounceScope(coroutineScope)
                }
                // Kept attachments and editing sessions no screen will name again (their saved state went with the task)
                // go after their days: at a start that brought no screen back, so none of them can still be named.
                var madeBefore by rememberSaveable { mutableStateOf(false) }
                val savedStateCameBack = remember { madeBefore }
                LaunchedEffect(fileSystem) {
                    madeBefore = true
                    val files = fileSystem ?: return@LaunchedEffect
                    val cutoff = kotlin.time.Clock.System.now().toEpochMilliseconds() -
                        com.valoser.futacha.shared.ui.board.KEPT_ATTACHMENT_DAYS * 86_400_000L
                    listOf(com.valoser.futacha.shared.ui.board.KEPT_ATTACHMENTS_DIRECTORY, com.valoser.futacha.shared.media.edit.EDIT_SESSIONS_DIRECTORY).forEach { root ->
                        com.valoser.futacha.shared.media.edit.EditSessionFiles.removeSessionsOlderThan(files, root, cutoff, savedStateCameBack)
                            .onFailure { Logger.e(TAG, "Old kept sessions stay until the next start", it) }
                    }
                    com.valoser.futacha.shared.repo.aimoge.AimogeKeptExtras.of(files).sweep(kotlin.time.Clock.System.now().toEpochMilliseconds())
                        .onFailure { Logger.e(TAG, "Old あいもげ pictures stay until the next start", it) }
                }

                val coreRuntimeState = rememberFutachaCoreRuntimeState(
                    stateStore = stateStore,
                    httpClient = httpClient,
                    sharedRepository = sharedRepository,
                    sharedHistoryRefresher = sharedHistoryRefresher,
                    fileSystem = fileSystem,
                    cookieRepository = cookieRepository,
                    autoSavedThreadRepository = autoSavedThreadRepository,
                    shouldUseLightweightMode = shouldUseLightweightMode,
                    onRepositoryCloseFailure = { error ->
                        Logger.e(TAG, "Failed to close repository", error)
                    },
                    onHistoryRefresherCloseFailure = { error ->
                        Logger.e(TAG, "Failed to close history refresher", error)
                    }
                )
                val repositoryHolder = coreRuntimeState.repositoryHolder
                val effectiveAutoSavedThreadRepository = coreRuntimeState.effectiveAutoSavedThreadRepository
                val historyRefresher = coreRuntimeState.historyRefresher

                LaunchedEffect(stateStore, boardList, history) {
                    stateStore.seedIfEmpty(
                        AppStateSeedDefaults(
                            boards = boardList,
                            history = history,
                            selfPostIdentifierMap = emptyMap(),
                            catalogModeMap = emptyMap(),
                            lastUsedDeleteKey = ""
                        )
                    )
                }

                val persistedBoards = observedRuntimeState.persistedBoards
                val persistedHistory = observedRuntimeState.persistedHistory
                val arePersistedListsLoaded = observedRuntimeState.arePersistedListsLoaded
                LaunchedEffect(
                    navigationState.selectedBoardId,
                    navigationState.selectedThreadId,
                    navigationState.selectedThreadUrl,
                    persistedBoards
                ) {
                    val currentUrl = navigationState.selectedThreadId
                        ?.let { threadId ->
                            navigationState.selectedThreadUrl
                                ?.takeIf(String::isNotBlank)
                                ?: persistedBoards.firstOrNull {
                                    it.id == navigationState.selectedBoardId
                                }?.url?.trimEnd('/')?.let { boardUrl ->
                                    "$boardUrl/res/$threadId.htm"
                                }
                        }
                    onCurrentThreadChanged(currentUrl)
                }
                var pendingCompatThreadDeepLink by remember { mutableStateOf<String?>(null) }
                val pendingCompatThreadDeepLinkRef = StateRef({ pendingCompatThreadDeepLink }, { pendingCompatThreadDeepLink = it })
                // Links, notifications and AI commands wait for a post being sent (L30).
                val postingInFlight = LocalPostingInFlight.current
                var mixOpenError by remember { mutableStateOf<String?>(null) }
                var threadDeepLinkError by remember { mutableStateOf<String?>(null) }
                val threadDeepLinkErrorRef = StateRef({ threadDeepLinkError }, { threadDeepLinkError = it })
                var unregisteredBoardRequest by remember { mutableStateOf<FutachaUnregisteredBoardRequest?>(null) }
                val unregisteredBoardRequestRef = StateRef({ unregisteredBoardRequest }, { unregisteredBoardRequest = it })
                var pendingOpenAfterBoardAdd by remember { mutableStateOf<Pair<ThreadHistoryEntry, ScreenMove>?>(null) }
                val pendingOpenAfterBoardAddRef = StateRef({ pendingOpenAfterBoardAdd }, { pendingOpenAfterBoardAdd = it })
                val profileController = LocalExperienceProfileUiController.current
                val searchJumpState = com.valoser.futacha.shared.ui.board.LocalThreadSearchJumpState.current
                // Resolve only against the stored boards: the seed defaults would report a
                // registered board as unregistered at startup.
                FutachaThreadDeepLinkEffect(
                    appLock = appLock,
                    arePersistedListsLoaded = arePersistedListsLoaded,
                    isAppUnlocked = isAppUnlocked,
                    navigationStateRef = navigationStateRef,
                    screenMoves = screenMoves,
                    onPlatformThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
                    pendingCompatThreadDeepLinkRef = pendingCompatThreadDeepLinkRef,
                    persistedBoards = persistedBoards,
                    persistedHistory = persistedHistory,
                    platformThreadDeepLink = platformThreadDeepLink,
                    platformThreadDeepLinkFromHost = platformThreadDeepLinkFromHost,
                    platformThreadDeepLinkReadAloudPostId = platformThreadDeepLinkReadAloudPostId,
                    postingInFlight = postingInFlight,
                    searchJumpState = searchJumpState,
                    threadDeepLinkErrorRef = threadDeepLinkErrorRef,
                )
                FutachaBoardDeepLinkEffect(
                    appLock = appLock,
                    arePersistedListsLoaded = arePersistedListsLoaded,
                    isAppUnlocked = isAppUnlocked,
                    navigationStateRef = navigationStateRef,
                    screenMoves = screenMoves,
                    onPlatformBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
                    persistedBoards = persistedBoards,
                    platformBoardDeepLink = platformBoardDeepLink,
                    postingInFlight = postingInFlight,
                    threadDeepLinkErrorRef = threadDeepLinkErrorRef,
                )
                FutachaCompatThreadDeepLinkHost(
                    isAppUnlocked = isAppUnlocked,
                    onPlatformThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
                    pendingCompatThreadDeepLinkRef = pendingCompatThreadDeepLinkRef,
                    profileController = profileController,
                )
                FutachaUnregisteredBoardHost(
                    coroutineScope = coroutineScope,
                    isAppUnlocked = isAppUnlocked,
                    pendingOpenAfterBoardAddRef = pendingOpenAfterBoardAddRef,
                    screenMoves = screenMoves,
                    stateStore = stateStore,
                    threadDeepLinkErrorRef = threadDeepLinkErrorRef,
                    unregisteredBoardRequestRef = unregisteredBoardRequestRef,
                )
                // Open once the added board is in the stored list (the same resolution as the history tap).
                // The move was asked for as 追加 was pressed: it opens only while no move was made since (ScreenMoves).
                LaunchedEffect(pendingOpenAfterBoardAdd, persistedBoards) {
                    val (entry, pendingOpenMove) = pendingOpenAfterBoardAdd ?: return@LaunchedEffect
                    val selection = resolveHistoryEntrySelection(entry, persistedBoards) ?: return@LaunchedEffect
                    pendingOpenAfterBoardAdd = null
                    screenMoves.showIfLatest(pendingOpenMove) { navigationState = applyFutachaThreadSelection(navigationState, selection) }
                }
                mixOpenError?.takeIf { isAppUnlocked }?.let { message ->
                    AlertDialog(onDismissRequest = { mixOpenError = null },
                        title = { Text("まとめカタログを開けませんでした") }, text = { Text(message) },
                        confirmButton = { TextButton(onClick = { mixOpenError = null }) { Text("OK") } })
                }
                threadDeepLinkError?.takeIf { isAppUnlocked }?.let { message ->
                    AlertDialog(
                        onDismissRequest = { threadDeepLinkError = null },
                        title = { Text("URLを開けませんでした") },
                        text = { Text(message) },
                        confirmButton = { TextButton(onClick = { threadDeepLinkError = null }) { Text("OK") } }
                    )
                }
                LaunchedEffect(navigationState.selectedBoardId) {
                    if (navigationState.selectedBoardId == null) {
                        navigationState = clearFutachaThreadSelection(
                            state = navigationState,
                            clearBoardSelection = true
                        )
                    }
                }
                val updateNavigationState: (FutachaNavigationState) -> Unit = { navigationState = it }
                val mixLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                val mixDefinitions by produceState<List<com.valoser.futacha.shared.mix.MixDefinition>?>(null, compatibilityStore) {
                    val store = compatibilityStore
                    if (store == null) { value = emptyList(); return@produceState }
                    kotlinx.coroutines.flow.combine(store.isLoaded, store.preferences) { loaded, prefs ->
                        if (!loaded) null else when (val r = com.valoser.futacha.shared.mix.decodeMixDefinitions(prefs[com.valoser.futacha.shared.mix.MIX_DEFINITIONS_KEY])) {
                            is com.valoser.futacha.shared.mix.MixLoadResult.Ok -> r.mixes
                            is com.valoser.futacha.shared.mix.MixLoadResult.ReadOnly -> r.mixes
                        }
                    }.flowWithLifecycle(mixLifecycle).collect { value = it } // shown only: read while started
                }
                LaunchedEffect(navigationState.selectedMixId, mixDefinitions, com.valoser.futacha.shared.site.MixAvailability.enabled) {
                    navigationState = reconcileFutachaMixSelection(navigationState, mixDefinitions)
                }
                val destination = remember(navigationState, persistedBoards, mixDefinitions, com.valoser.futacha.shared.site.MixAvailability.enabled) {
                    resolveFutachaDestination(navigationState, persistedBoards, mixDefinitions)
                }
                val bindingsRuntimeState = rememberFutachaBindingsRuntimeState(
                    coroutineScope = coroutineScope,
                    stateStore = stateStore,
                    persistedBoards = persistedBoards,
                    persistedHistory = persistedHistory,
                    observedRuntimeState = observedRuntimeState,
                    shouldUseLightweightMode = shouldUseLightweightMode,
                    historyRefresher = historyRefresher,
                    effectiveAutoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                    fileSystem = fileSystem,
                    compatibilityStore = compatibilityStore,
                    navigationState = navigationState,
                    updateNavigationState = updateNavigationState,
                    onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
                    onUnregisteredBoard = { request -> unregisteredBoardRequest = request }
                )
                val screenBindings = bindingsRuntimeState.screenBindings
                val aiImportedHistoryRepository = remember(fileSystem) {
                    buildImportedHistoryRepository(fileSystem)
                }
                val navigationRuntimeState = rememberFutachaNavigationRuntimeState(
                    navigationState = navigationState,
                    updateNavigationState = updateNavigationState,
                    destination = destination,
                    persistedBoards = persistedBoards,
                    activeSavedThreadsRepository = observedRuntimeState.activeSavedThreadsRepository,
                    screenBindings = screenBindings,
                    stateStore = stateStore,
                    sharedRepository = repositoryHolder.repository,
                    httpClient = httpClient,
                    fileSystem = fileSystem,
                    cookieRepository = cookieRepository,
                    autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                    compatibilityStore = compatibilityStore,
                    shouldUseLightweightMode = shouldUseLightweightMode,
                    coroutineScope = coroutineScope
                )
                val resolvedDestinationContent = navigationRuntimeState.resolvedDestinationContent
                var pendingAiConfirmation by remember { mutableStateOf<FutachaAiConfirmationRequest?>(null) }
                val pendingAiConfirmationRef = StateRef({ pendingAiConfirmation }, { pendingAiConfirmation = it })
                var pendingAiScreenCommands by remember { mutableStateOf<List<FutachaAiCommand>>(emptyList()) }
                val pendingAiScreenCommand = pendingAiScreenCommands.firstOrNull()
                var pendingAiScreenTargets by remember {
                    mutableStateOf<Map<AiCommandEffectKey, Pair<String?, String?>>>(emptyMap())
                }
                // When each command was forwarded, as a real monotonic mark (C4-1).
                val pendingAiScreenForwardedAt = remember {
                    HashMap<AiCommandEffectKey, TimeSource.Monotonic.ValueTimeMark>()
                }
                // The head the expiry effect has checked since the last unlock; the
                // screens receive only that one, so none runs a command that is
                // too old or held behind the lock before the check (C4-1/E4-1).
                var releasedAiScreenCommandKey by remember { mutableStateOf<AiCommandEffectKey?>(null) }
                val releasedAiScreenCommand = pendingAiScreenCommand?.takeIf {
                    isAppUnlocked && releasedAiScreenCommandKey == AiCommandEffectKey(it)
                }
                fun enqueueAiScreenCommand(command: FutachaAiCommand) {
                    pendingAiScreenCommands = enqueuePlatformAiCommand(pendingAiScreenCommands, command)
                    val retained = pendingAiScreenCommands.mapTo(HashSet()) { AiCommandEffectKey(it) }
                    pendingAiScreenTargets = (pendingAiScreenTargets +
                        (AiCommandEffectKey(command) to (navigationState.selectedBoardId to navigationState.selectedThreadId)))
                        .filterKeys { it in retained }
                    pendingAiScreenForwardedAt[AiCommandEffectKey(command)] = TimeSource.Monotonic.markNow()
                    pendingAiScreenForwardedAt.keys.retainAll(retained)
                }
                var aiResultMessage by remember { mutableStateOf<String?>(null) }
                val aiResultMessageRef = StateRef({ aiResultMessage }, { aiResultMessage = it })
                var isAiGlobalSettingsVisible by remember { mutableStateOf(false) }
                val isAiGlobalSettingsVisibleRef = StateRef({ isAiGlobalSettingsVisible }, { isAiGlobalSettingsVisible = it })
                var aiFileManagerPickerRequest by remember { mutableIntStateOf(0) }
                val aiFileManagerPickerRequestRef = StateRef({ aiFileManagerPickerRequest }, { aiFileManagerPickerRequest = it })
                LaunchedEffect(futachaShortcutRequest, arePersistedListsLoaded) {
                    val shortcut = futachaShortcutRequest ?: return@LaunchedEffect
                    if (!arePersistedListsLoaded) return@LaunchedEffect
                    // As a link: opened only while no move was made since, used up either way (ScreenMoves).
                    val move = screenMoves.sinceNow()
                    // NAV-06: as a link does, after the post being sent and over the AI settings. The request is
                    // cleared only then: clearing it restarts this effect, which would cancel the wait.
                    openFutachaShortcut(
                        shortcut,
                        postingInFlight,
                        closeAiSettings = {
                            isAiGlobalSettingsVisible = false
                            aiFileManagerPickerRequest = 0
                        }
                    ) { target ->
                        futachaShortcutRequest = null
                        screenMoves.showIfLatest(move) { navigationState = target }
                    }
                }
                var isAiHistoryRefreshCommandRunning by remember { mutableStateOf(false) }
                val isAiHistoryRefreshCommandRunningRef = StateRef({ isAiHistoryRefreshCommandRunning }, { isAiHistoryRefreshCommandRunning = it })
                val handledAiCommandIds = remember { LinkedHashSet<String>() }
                val onAiScreenCommandConsumed: (FutachaAiCommand) -> Unit = { consumedCommand ->
                    pendingAiScreenCommands = consumePlatformAiCommand(pendingAiScreenCommands, consumedCommand)
                }
                LaunchedEffect(navigationState.selectedBoardId, navigationState.selectedThreadId) {
                    val target = navigationState.selectedBoardId to navigationState.selectedThreadId
                    pendingAiScreenCommands = pendingAiScreenCommands.filter {
                        pendingAiScreenTargets[AiCommandEffectKey(it)] == target
                    }
                }
                // A command the screen never consumes must not block later ones,
                // but the wait covers a slow thread load (up to ~75 s), and the
                // user is told when one is dropped (C-5). The age counts from the
                // forwarding, also while stopped or locked, and a command that
                // waited behind the lock follows the 60 s rule (C4-1).
                LaunchedEffect(AiCommandEffectKey(pendingAiScreenCommand), isAppUnlocked) {
                    // Withdrawn on every restart (a relock restarts it), so after
                    // the unlock the screens wait for the check below.
                    releasedAiScreenCommandKey = null
                    val command = pendingAiScreenCommand ?: return@LaunchedEffect
                    val key = AiCommandEffectKey(command)
                    val decision = superviseAiScreenCommand(
                        forwardedAt = pendingAiScreenForwardedAt[key] ?: TimeSource.Monotonic.markNow(),
                        appLock = appLock,
                        onRelease = { releasedAiScreenCommandKey = key }
                    )
                    releasedAiScreenCommandKey = null
                    if (pendingAiScreenCommands.firstOrNull() !== command) return@LaunchedEffect
                    onAiScreenCommandConsumed(command)
                    aiResultMessage = buildAiScreenCommandDropMessage(command, decision)
                }

                suspend fun handleAiOutcome(
                    outcome: FutachaAiCommandOutcome,
                    suppressResultDialog: Boolean = false
                ) {
                    when (outcome) {
                        is FutachaAiCommandOutcome.Completed -> {
                            if (!suppressResultDialog) {
                                aiResultMessage = outcome.message
                            }
                        }
                        is FutachaAiCommandOutcome.Failed -> {
                            aiResultMessage = outcome.message
                        }
                        is FutachaAiCommandOutcome.NeedsConfirmation -> {
                            if (shouldReplacePendingAiConfirmation(pendingAiConfirmation, outcome)) {
                                pendingAiConfirmation = outcome.request
                            } else {
                                // Said, not dropped without a word (re-audit L45), as in the other modes.
                                aiResultMessage = buildAiConfirmationBusyMessage(outcome.request)
                            }
                        }
                        is FutachaAiCommandOutcome.NeedsForeground -> {
                            if (!suppressResultDialog) {
                                aiResultMessage = outcome.message
                            }
                        }
                    }
                }

                val currentAiRouterInputs by rememberUpdatedState(
                    FutachaAiRouterInputs(
                        stateStore = stateStore,
                        boards = persistedBoards,
                        history = persistedHistory,
                        navigationState = navigationState,
                        // Each command moves only through its own ticket (aiMover, where it runs): this one refuses.
                        updateNavigationState = { FutachaAiMove.Refused },
                        historyRefresher = historyRefresher,
                        savedThreadRepository = observedRuntimeState.activeSavedThreadsRepository,
                        autoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                        isCookieManagementAvailable = cookieRepository != null,
                        appVersion = observedRuntimeState.appVersion,
                        isAiCommandEnabled = observedRuntimeState.isAiCommandEnabled,
                        appLock = appLock,
                        compatibilityStore = compatibilityStore,
                        importedHistoryRepository = aiImportedHistoryRepository
                    )
                )
                val currentAiRouterInputsRef = StateRef({ currentAiRouterInputs })
                // C4-2: until the store emits, the boards/history are the seed
                // lists; a command resolved against them failed and was lost.
                val aiCommandInputsLoaded = rememberUpdatedState(arePersistedListsLoaded)
                suspend fun awaitAiCommandInputsLoaded() {
                    snapshotFlow { aiCommandInputsLoaded.value }.first { it }
                }
                // [arrivedAt]/[maxAgeMillis]: when the command reached the app and
                // how long its sender wants it to stay valid (watch taps).
                val aiLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
                val currentHandleAiCommand by rememberUpdatedState<
                    suspend (FutachaAiCommand, TimeSource.Monotonic.ValueTimeMark, Long?) -> Unit
                > { command, arrivedAt, maxAgeMillis ->
                    // The command moves the screen only while the person made no move since it arrived (ScreenMoves):
                    // it may wait for the unlock, the lists and a post being sent.
                    val move = screenMoves.sinceNow()
                    // Held, not executed, while locked; read outside composition (C-1).
                    appLock.awaitUnlocked()
                    awaitAiCommandInputsLoaded()
                    when (
                        resolveAiCommandHoldDecision(
                            ageMillis = arrivedAt.elapsedNow().inWholeMilliseconds,
                            maxAgeMillis = maxAgeMillis,
                            wasHeldByLock = appLock.wasHeldByLock(arrivedAt)
                        )
                    ) {
                        AiCommandHoldDecision.Run -> Unit
                        AiCommandHoldDecision.DropExpired -> {
                            Logger.w(TAG, "Dropped expired AI command: ${command.action.id} from ${command.source}")
                            return@rememberUpdatedState
                        }
                        AiCommandHoldDecision.DropHeldByLock -> {
                            aiResultMessage = buildAiCommandHeldByLockMessage(command)
                            return@rememberUpdatedState
                        }
                    }
                    // After the age check, so a command is not dropped for the time a post took (L30).
                    postingInFlight?.awaitIdle()
                    if (handledAiCommandIds.isDuplicateAiCommand(command)) {
                        return@rememberUpdatedState
                    }
                    val outcome = runAiCommandTold(TAG, command, failed = { message -> FutachaAiCommandOutcome.Failed(message) }) {
                        val inputs = currentAiRouterInputs
                        // The command's changes run on lasting work: a screen or a mode left meanwhile never stops them half way.
                        aiLastingWork.async {
                            executeFutachaAiCommand(
                                command = command,
                                inputs = inputs.copy(
                                    isAiCommandEnabled = readPersistedAiCommandEnabled(stateStore, inputs.isAiCommandEnabled),
                                    updateNavigationState = screenMoves.aiMover(move, updateNavigationState),
                                )
                            )
                        }.await()
                    }
                    if (shouldOpenAiGlobalSettings(command, outcome)) {
                        isAiGlobalSettingsVisible = true
                        if (shouldRequestAiFileManagerPicker(command, outcome)) {
                            aiFileManagerPickerRequest += 1
                        }
                    }
                    val shouldForward = shouldForwardAiCommandToScreen(command, outcome)
                    if (shouldForward) {
                        enqueueAiScreenCommand(command)
                    }
                    handleAiOutcome(outcome, suppressResultDialog = shouldForward)
                }
                val currentHandleAiCommandRef = StateRef({ currentHandleAiCommand })

                // Not keyed on the lock: the link stays unconsumed while the
                // effect waits for the unlock, and keeps its arrival time.
                FutachaAiDeepLinkEffect(
                    aiResultMessageRef = aiResultMessageRef,
                    appLock = appLock,
                    awaitAiCommandInputsLoaded = { awaitAiCommandInputsLoaded() },
                    coroutineScope = coroutineScope,
                    currentAiRouterInputsRef = currentAiRouterInputsRef,
                    currentHandleAiCommandRef = currentHandleAiCommandRef,
                    onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
                    platformAiDeepLink = platformAiDeepLink,
                    stateStore = stateStore,
                )

                FutachaPlatformAiCommandEffect(
                    appLock = appLock,
                    coroutineScope = coroutineScope,
                    currentHandleAiCommandRef = currentHandleAiCommandRef,
                    isAiHistoryRefreshCommandRunningRef = isAiHistoryRefreshCommandRunningRef,
                    onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
                    platformAiCommand = platformAiCommand,
                )

                FutachaAiCommandBridgeEffect(
                    appLock = appLock,
                    consumeAiCommandBridge = consumeAiCommandBridge,
                    currentHandleAiCommandRef = currentHandleAiCommandRef,
                    isAiHistoryRefreshCommandRunningRef = isAiHistoryRefreshCommandRunningRef,
                )

                // Until the store emits, persistedBoards/history are the mock seed lists;
                // rendering them would flash fixture boards and history for a frame.
                // The screen for the current destination. Built afresh each composition and read by the NavDisplay entry
                // through rememberUpdatedState: entries are made once per back stack, so a captured lambda would be stale.
                val futachaDestinationBody: @Composable () -> Unit = { when (val content = resolvedDestinationContent) {
                    is FutachaResolvedDestinationContent.SavedThreads -> {
                        FutachaSavedThreadsDestination(
                            props = content.props,
                            onUnavailable = content.onUnavailable
                        )
                    }

                    is FutachaResolvedDestinationContent.BoardManagement -> {
                        androidx.compose.runtime.CompositionLocalProvider(
                            com.valoser.futacha.shared.ui.board.mix.LocalHasExistingMix provides !mixDefinitions.isNullOrEmpty()
                        ) {
                            FutachaBoardManagementDestination(
                                props = content.props.copy(onMenuAction = { action ->
                                    if (action == com.valoser.futacha.shared.ui.board.boards.BoardManagementMenuAction.MIX) {
                                        val store = compatibilityStore
                                        // The mix is made whatever comes next; shown only while no later move was made.
                                        val move = screenMoves.ask()
                                        if (store != null) coroutineScope.launch {
                                            val id = com.valoser.futacha.shared.ui.board.mix.firstMixIdOrCreate(
                                                store, persistedBoards.map { it.url }, kotlin.time.Clock.System.now().toEpochMilliseconds(), confirmMixMembers).idOrReport { mixOpenError = it }
                                            if (id != null) screenMoves.showIfLatest(move) { navigationState = selectFutachaMix(navigationState, id) }
                                        }
                                    } else content.props.onMenuAction(action)
                                }),
                                aiCommand = releasedAiScreenCommand,
                                onAiCommandConsumed = onAiScreenCommandConsumed
                            )
                        }
                    }

                    is FutachaResolvedDestinationContent.MixCatalog -> {
                        val mixRepository = sharedRepository
                        if (mixRepository != null && compatibilityStore != null) {
                            val mixColumns by stateStore.catalogGridColumns.collectAsState(com.valoser.futacha.shared.ui.board.catalog.DEFAULT_CATALOG_GRID_COLUMNS)
                            mixStateHolder.SaveableStateProvider(content.mix.definition.id) {
                                com.valoser.futacha.shared.ui.board.mix.FutachaMixScreen(
                                    mix = content.mix,
                                    repository = mixRepository,
                                    store = compatibilityStore,
                                    registeredBoards = persistedBoards,
                                    gridColumns = com.valoser.futacha.shared.ui.board.mix.MixGridColumns(run {
                                        // The shared portrait/landscape column setting first, as the board catalogs (audit 2026-11-17 L11).
                                        val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
                                        com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures.current?.let { features -> with(com.valoser.futacha.shared.ui.board.FutachaSharedDisplayAccess) { features.columns(
                                            if (window.width > window.height) "catalogGridViewLandscapeClmNum" else "catalogGridViewPortraitClmNum") } } ?: mixColumns
                                    }),
                                    stateStore = stateStore,
                                    fileSystem = fileSystem,
                                    httpClient = httpClient,
                                    onSwitch = { id -> navigationState = selectFutachaMix(navigationState, id) },
                                    onBack = { navigationState = exitFutachaMix(navigationState) },
                                    onOpen = { entry ->
                                        navigationState = selectCatalogThread(
                                            navigationState,
                                            FutachaThreadSelection(
                                                boardId = entry.board.id, boardName = entry.board.name, threadId = entry.item.id,
                                                threadTitle = entry.item.title, threadReplies = entry.replyCountOrNull ?: 0,
                                                threadThumbnailUrl = entry.item.thumbnailUrl, threadUrl = entry.item.threadUrl
                                            )
                                        )
                                    }
                                )
                            }
                        } else Box(modifier = Modifier.fillMaxSize())
                    }
                    is FutachaResolvedDestinationContent.MissingMix -> Box(modifier = Modifier.fillMaxSize())
                    is FutachaResolvedDestinationContent.MissingBoard -> {
                        FutachaMissingBoardDestination(
                            missingBoardId = content.missingBoardId,
                            navigationState = content.navigationState,
                            boards = content.boards,
                            onRecovered = content.onRecovered
                        )
                    }

                    is FutachaResolvedDestinationContent.Catalog -> {
                        FutachaCatalogDestination(
                            props = content.props,
                            saveableStateHolder = saveableStateHolder,
                            aiCommand = releasedAiScreenCommand,
                            onAiCommandConsumed = onAiScreenCommandConsumed
                        )
                    }

                    is FutachaResolvedDestinationContent.Thread -> {
                        FutachaThreadDestination(
                            props = content.props,
                            aiCommand = releasedAiScreenCommand,
                            onAiCommandConsumed = onAiScreenCommandConsumed
                        )
                    }
                } }

                if (!arePersistedListsLoaded) {
                    Box(modifier = Modifier.fillMaxSize())
                } else {
                    FutachaNavDisplay(
                        backStack = remember(navigationState, destination) { futachaBackStack(navigationState, destination) },
                        body = futachaDestinationBody
                    )
                }

                FutachaAiConfirmationHost(
                    aiImportedHistoryRepository = aiImportedHistoryRepository,
                    aiResultMessageRef = aiResultMessageRef,
                    appLock = appLock,
                    compatibilityStore = compatibilityStore,
                    cookieRepository = cookieRepository,
                    coroutineScope = coroutineScope,
                    effectiveAutoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                    enqueueAiScreenCommand = { enqueueAiScreenCommand(it) },
                    handleAiOutcomeFn = { outcome, suppressResultDialog -> handleAiOutcome(outcome, suppressResultDialog) },
                    historyRefresher = historyRefresher,
                    isAppUnlocked = isAppUnlocked,
                    navigationStateRef = navigationStateRef,
                    screenMoves = screenMoves,
                    observedRuntimeState = observedRuntimeState,
                    pendingAiConfirmationRef = pendingAiConfirmationRef,
                    persistedBoards = persistedBoards,
                    persistedHistory = persistedHistory,
                    stateStore = stateStore,
                    updateNavigationState = updateNavigationState,
                )

                FutachaAiResultHost(
                    aiResultMessageRef = aiResultMessageRef,
                    isAppUnlocked = isAppUnlocked,
                )

                FutachaAiGlobalSettingsHost(
                    aiFileManagerPickerRequestRef = aiFileManagerPickerRequestRef,
                    effectiveAutoSavedThreadRepository = effectiveAutoSavedThreadRepository,
                    fileSystem = fileSystem,
                    isAiGlobalSettingsVisibleRef = isAiGlobalSettingsVisibleRef,
                    isAppUnlocked = isAppUnlocked,
                    persistedHistory = persistedHistory,
                    screenBindings = screenBindings,
                )
            }
            }
        }
    }
    }
}

internal fun shouldForwardAiCommandToScreen(
    command: FutachaAiCommand,
    outcome: FutachaAiCommandOutcome
): Boolean {
    if (outcome is FutachaAiCommandOutcome.Failed ||
        outcome is FutachaAiCommandOutcome.NeedsConfirmation
    ) {
        return false
    }
    return when (command.action) {
        FutachaAiAction.RefreshCurrentBoard,
        FutachaAiAction.RefreshCatalog,
        FutachaAiAction.OpenHistoryDrawer,
        FutachaAiAction.RefreshCurrentThread,
        FutachaAiAction.ScrollThreadToTop,
        FutachaAiAction.ScrollThreadToBottom,
        FutachaAiAction.StartThreadReadAloud,
        FutachaAiAction.PauseThreadReadAloud,
        FutachaAiAction.StopThreadReadAloud,
        FutachaAiAction.NextThreadReadAloud,
        FutachaAiAction.PreviousThreadReadAloud,
        FutachaAiAction.ScrollCatalogToTop,
        FutachaAiAction.StartCatalogSearch,
        FutachaAiAction.SearchCatalog,
        FutachaAiAction.StartThreadSearch,
        FutachaAiAction.SearchThread,
        FutachaAiAction.NextSearchResult,
        FutachaAiAction.PreviousSearchResult,
        FutachaAiAction.OpenGallery,
        FutachaAiAction.OpenCatalogSettings,
        FutachaAiAction.OpenThreadSettings,
        FutachaAiAction.OpenCookieManagement,
        FutachaAiAction.OpenCatalogDisplaySettings,
        FutachaAiAction.OpenNgManagement,
        FutachaAiAction.OpenWatchWords,
        FutachaAiAction.OpenBoardExternally,
        FutachaAiAction.OpenThreadExternally,
        FutachaAiAction.SaveCurrentThread,
        FutachaAiAction.SaveThread,
        FutachaAiAction.DraftReply,
        FutachaAiAction.DraftThread -> true
        else -> false
    }
}

internal fun shouldOpenAiGlobalSettings(
    command: FutachaAiCommand,
    outcome: FutachaAiCommandOutcome
): Boolean {
    if (outcome is FutachaAiCommandOutcome.Failed ||
        outcome is FutachaAiCommandOutcome.NeedsConfirmation
    ) {
        return false
    }
    return when (command.action) {
        FutachaAiAction.OpenGlobalSettings,
        FutachaAiAction.OpenVersionInfo,
        FutachaAiAction.OpenFileManagerSettings -> true
        else -> false
    }
}

internal fun shouldRequestAiFileManagerPicker(
    command: FutachaAiCommand,
    outcome: FutachaAiCommandOutcome
): Boolean {
    return command.action == FutachaAiAction.OpenFileManagerSettings &&
        shouldOpenAiGlobalSettings(command, outcome)
}

internal fun shouldLaunchAiCommandFromBridge(command: FutachaAiCommand): Boolean {
    return command.action == FutachaAiAction.RefreshHistory
}

internal fun buildAiCommandUnexpectedFailureMessage(error: Throwable): String {
    val detail = error.message?.takeIf { it.isNotBlank() }
    return if (detail == null) {
        "AI操作に失敗しました"
    } else {
        "AI操作に失敗しました: $detail"
    }
}

/** True when the command must not run: it came before, or its id cannot be remembered. */
private fun LinkedHashSet<String>.isDuplicateAiCommand(command: FutachaAiCommand): Boolean {
    val commandId = when (val id = command.id()) {
        FutachaAiCommandId.None -> return false
        FutachaAiCommandId.Unusable -> return true
        is FutachaAiCommandId.Id -> id.value
    }
    if (!add(commandId)) {
        return true
    }
    while (size > AI_HANDLED_COMMAND_ID_MAX_COUNT) {
        val oldestCommandId = firstOrNull() ?: break
        remove(oldestCommandId)
    }
    return false
}

/**
 * The futacha mode's NavDisplay (11-4 (b)): each destination is a Navigation 3 entry with its own saved state and
 * ViewModel store, kept while it is under the top of the back stack and cleared when it is popped. Only the top entry
 * draws [body]; the screens keep their Back handling ([FutachaScreensOwnBackSceneStrategy]) and switch at once, as
 * before.
 */
@Composable
private fun FutachaNavDisplay(backStack: List<FutachaNavKey>, body: @Composable () -> Unit) {
    val currentBody by rememberUpdatedState(body)
    val currentTop by rememberUpdatedState(backStack.last())
    val noTransition = androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
    // New each time this navigation enters composition: see LocalFutachaNavigationStay.
    val stay = remember { Any() }
    androidx.compose.runtime.CompositionLocalProvider(
        com.valoser.futacha.shared.ui.board.catalog.LocalFutachaNavigationStay provides stay
    ) {
    androidx.navigation3.ui.NavDisplay(
        backStack = backStack,
        onBack = {},
        entryDecorators = listOf(
            androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator(),
            androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator()
        ),
        sceneStrategies = remember { listOf(FutachaScreensOwnBackSceneStrategy()) },
        transitionSpec = { noTransition },
        popTransitionSpec = { noTransition },
        predictivePopTransitionSpec = { noTransition },
        entryProvider = { key ->
            androidx.navigation3.runtime.NavEntry(key) {
                if (key == currentTop) currentBody() else Box(modifier = Modifier.fillMaxSize())
            }
        }
    )
    }
}
