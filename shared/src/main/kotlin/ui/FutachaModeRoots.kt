package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ui.toshiaki.toshiakiManualSaveLocation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.SettingsRecoveryNotices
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
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.DevicePerformanceProfile
import com.valoser.futacha.shared.version.VersionChecker
import kotlinx.coroutines.flow.first
import android.content.Context
import com.valoser.futacha.shared.media.transport.FutachaImageTransport
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.StateRef

/** Same log tag as FutachaApp.kt: these roots were part of FutachaAppContent. */
private const val TAG = "FutachaApp"

@Composable
internal fun FutaberFtutterModeRoot(
    appViewModel: FutachaAppViewModel,
    appLock: FutachaAppLockHolder,
    autoSavedThreadRepository: SavedThreadRepository?,
    boardList: List<BoardSummary>,
    compatibilityStore: ClassicStore?,
    consumeAiCommandBridge: Boolean,
    cookieRepository: CookieRepository?,
    devicePerformanceProfile: DevicePerformanceProfile,
    experienceProfile: ExperienceProfile,
    fileSystem: FileSystem?,
    history: List<ThreadHistoryEntry>,
    httpClient: FutachaHttp?,
    imageTransport: FutachaImageTransport?,
    isAppUnlocked: Boolean,
    mediaFeatureSettingsRef: StateRef<MediaFeatureSettings>,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    onArchiveReportEnqueued: (Int) -> Unit,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit,
    onPlatformAiDeepLinkConsumed: (String) -> Unit,
    onPlatformBoardDeepLinkConsumed: (String) -> Unit,
    onPlatformThreadDeepLinkConsumed: (String) -> Unit,
    onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)?,
    originalMediaSession: OriginalMediaSession?,
    platformAiCommand: FutachaAiCommand?,
    platformAiDeepLink: String?,
    platformBoardDeepLink: String?,
    platformContext: Context,
    platformThreadDeepLink: String?,
    promptMediaSource: PromptMediaSource?,
    promptPrivacyEnabledRef: StateRef<Boolean>,
    sharedHistoryRefresher: HistoryRefresher?,
    sharedRepository: BoardRepository?,
    stateStore: AppStateStore,
    updateMediaFeatures: suspend ((MediaFeatureSettings) -> MediaFeatureSettings) -> Unit,
    versionChecker: VersionChecker?,
) {
    val analysisModels = appViewModel.analysisModels
    val mediaFeatureGate = appViewModel.mediaFeatureGate
    val mediaFeatureSettings by mediaFeatureSettingsRef
    val promptPrivacyEnabled by promptPrivacyEnabledRef
    val speechRuntime = appViewModel.speechRuntime
    // The recovery notice (a damaged settings file was restored, the app lock
    // was released, ...) must not be lost in this mode. The host owns the
    // theme and system bars, so a plain Material theme is used only while a
    // notice is showing.
    val futaberRecoveryNotice by SettingsRecoveryNotices.notice.collectAsState()
    // These modes edit the same NG / watch word lists, so an unreadable one is offered 「初期化する」 here too (L87).
    val futaberUnreadableWordLists by stateStore.unreadableWordLists.collectAsState(emptySet())
    if (futaberRecoveryNotice != null || futaberUnreadableWordLists.isNotEmpty()) {
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        androidx.compose.material3.MaterialTheme(
            colorScheme = if (dark) androidx.compose.material3.darkColorScheme()
            else androidx.compose.material3.lightColorScheme()
        ) {
            SettingsRecoveryNoticeDialog()
            if (futaberRecoveryNotice == null) UnreadableWordListsDialog(stateStore)
        }
    }
    // AI commands (Siri / Shortcuts / Wear OS / links) are taken off the queue here and handed to the mode's screen,
    // which runs the ones it supports and answers the others with a notice: left alone they piled up in the Android
    // bridge and replayed after a mode switch, and on iOS an unconsumed head blocked the queue.
    var futaberAiNotice by remember { mutableStateOf<String?>(null) }
    val futaberAiInbox = com.valoser.futacha.shared.ui.futaber.rememberFutaberAiCommandSink(
        appLock = appLock,
        platformAiDeepLink = platformAiDeepLink,
        onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
        platformAiCommand = platformAiCommand,
        onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
        consumeAiCommandBridge = consumeAiCommandBridge,
        onNotice = { futaberAiNotice = it }
    )
    // ふたばー風・ふたったー風は、AppStateStore の板と履歴をふたちゃと共有する。
    if (experienceProfile == ExperienceProfile.FTUTTER) {
        com.valoser.futacha.shared.ui.ftutter.FtutterRuntimeHost(
            stateStore = stateStore,
            boardList = boardList,
            history = history,
            httpClient = httpClient,
            imageTransport = imageTransport,
            originalMediaSession = originalMediaSession,
            sharedRepository = sharedRepository,
            sharedHistoryRefresher = sharedHistoryRefresher,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            autoSavedThreadRepository = autoSavedThreadRepository,
            compatibilityStore = compatibilityStore,
            promptMediaSource = promptMediaSource,
            mediaFeatureSettings = mediaFeatureSettings,
            mediaFeatureGate = mediaFeatureGate,
            promptPrivacyEnabled = promptPrivacyEnabled,
            devicePerformanceProfile = devicePerformanceProfile,
            platformContext = platformContext,
            appVersion = remember(versionChecker) { versionChecker?.getCurrentVersion() ?: "1.0" },
            // External links are opened here too (and consumed): a link left pending would be replayed by a later mode switch.
            initialThreadDeepLink = platformThreadDeepLink.takeIf { isAppUnlocked },
            onThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
            initialBoardDeepLink = platformBoardDeepLink.takeIf { isAppUnlocked },
            onBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
            onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
            updateMediaFeatures = updateMediaFeatures,
            analysisModels = analysisModels,
            speechRuntime = speechRuntime,
            externalNotice = futaberAiNotice,
            onExternalNoticeShown = { futaberAiNotice = null },
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            aiInbox = futaberAiInbox
        )
        return
    }
    // ふたばー shares the boards and history stored by AppStateStore with ふたちゃ.
    com.valoser.futacha.shared.ui.futaber.FutaberRuntimeHost(
        stateStore = stateStore,
        boardList = boardList,
        history = history,
        httpClient = httpClient,
        imageTransport = imageTransport,
        originalMediaSession = originalMediaSession,
        sharedRepository = sharedRepository,
        sharedHistoryRefresher = sharedHistoryRefresher,
        fileSystem = fileSystem,
        cookieRepository = cookieRepository,
        autoSavedThreadRepository = autoSavedThreadRepository,
        compatibilityStore = compatibilityStore,
        promptMediaSource = promptMediaSource,
        mediaFeatureSettings = mediaFeatureSettings,
        mediaFeatureGate = mediaFeatureGate,
        promptPrivacyEnabled = promptPrivacyEnabled,
        devicePerformanceProfile = devicePerformanceProfile,
        platformContext = platformContext,
        appVersion = remember(versionChecker) { versionChecker?.getCurrentVersion() ?: "1.0" },
        // External links are opened here too (and consumed): a link left pending would be replayed by a later mode switch.
        initialThreadDeepLink = platformThreadDeepLink.takeIf { isAppUnlocked },
        onThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
        initialBoardDeepLink = platformBoardDeepLink.takeIf { isAppUnlocked },
        onBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
        onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
        updateMediaFeatures = updateMediaFeatures,
        analysisModels = analysisModels,
            speechRuntime = speechRuntime,
        externalNotice = futaberAiNotice,
        onExternalNoticeShown = { futaberAiNotice = null },
        onArchiveReportEnqueued = onArchiveReportEnqueued,
        onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
        aiInbox = futaberAiInbox
    )
}

@Composable
internal fun ToshiakiModeRoot(
    appViewModel: FutachaAppViewModel,
    appLock: FutachaAppLockHolder,
    autoSavedThreadRepository: SavedThreadRepository?,
    compatibilityHistoryRefresh: (suspend () -> Result<String>)?,
    compatibilityStore: ClassicStore,
    consumeAiCommandBridge: Boolean,
    cookieRepository: CookieRepository?,
    devicePerformanceProfile: DevicePerformanceProfile,
    fileSystem: FileSystem?,
    httpClient: FutachaHttp?,
    imageTransport: FutachaImageTransport?,
    isAppUnlocked: Boolean,
    mediaFeatureSettingsRef: StateRef<MediaFeatureSettings>,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    onArchiveReportEnqueued: (Int) -> Unit,
    onExitApplication: () -> Unit,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit,
    onPlatformAiDeepLinkConsumed: (String) -> Unit,
    onPlatformBoardDeepLinkConsumed: (String) -> Unit,
    onPlatformThreadDeepLinkConsumed: (String) -> Unit,
    originalMediaSession: OriginalMediaSession?,
    platformAiCommand: FutachaAiCommand?,
    platformAiDeepLink: String?,
    platformBoardDeepLink: String?,
    platformContext: Context,
    platformThreadDeepLink: String?,
    platformThreadDeepLinkPreapprovedBoardRegistration: Boolean,
    promptMediaSource: PromptMediaSource?,
    promptPrivacyEnabledRef: StateRef<Boolean>,
    sharedHistoryRefresher: HistoryRefresher?,
    sharedRepository: BoardRepository?,
    stateStore: AppStateStore,
    updateMediaFeatures: suspend ((MediaFeatureSettings) -> MediaFeatureSettings) -> Unit,
    versionChecker: VersionChecker?,
) {
    val analysisModels = appViewModel.analysisModels
    val mediaFeatureGate = appViewModel.mediaFeatureGate
    val mediaFeatureSettings by mediaFeatureSettingsRef
    val promptPrivacyEnabled by promptPrivacyEnabledRef
    val speechRuntime = appViewModel.speechRuntime
    // The compatibility thread menu saves into the manual-save location,
    // so its saved-thread index must not point at the background auto-save
    // directory used by the modern history refresher.
    // Build the image loaders from the stored settings, not from the
    // placeholder shown before the store has loaded (they were rebuilt).
    val loadedCompatibilityPreferences by remember(compatibilityStore) {
        kotlinx.coroutines.flow.flow {
            compatibilityStore.isLoaded.first { it }
            compatibilityStore.preferences.collect { emit(it) }
        }
    }.collectAsState<Map<String, String>, Map<String, String>?>(null)
    val compatibilityPreferences = loadedCompatibilityPreferences ?: return
    val compatibilitySaveLocation = compatibilityPreferences.toshiakiManualSaveLocation()
    val compatibilitySavedThreadRepository = remember(fileSystem, compatibilitySaveLocation) {
        fileSystem?.let {
            com.valoser.futacha.shared.ui.toshiaki.createCompatSavedThreadRepository(it, compatibilitySaveLocation)
        }
    }
    val compatibilityImageCacheBytes = remember(
        compatibilityPreferences[CLASSIC_IMAGE_CACHE_PREFERENCE_KEY]
    ) {
        parseCompatImageCacheQuotaBytes(
            compatibilityPreferences[CLASSIC_IMAGE_CACHE_PREFERENCE_KEY]
        )
    }
    val compatibilityCatalogImageCacheBytes = remember(
        compatibilityPreferences[CLASSIC_CATALOG_IMAGE_CACHE_PREFERENCE_KEY]
    ) {
        parseCompatCatalogImageCacheQuotaBytes(
            compatibilityPreferences[CLASSIC_CATALOG_IMAGE_CACHE_PREFERENCE_KEY]
        )
    }
    val compatibilityImageParallelism = remember(
        compatibilityPreferences[CLASSIC_IMAGE_PARALLEL_PREFERENCE_KEY]
    ) {
        parseCompatImageParallelism(
            compatibilityPreferences[CLASSIC_IMAGE_PARALLEL_PREFERENCE_KEY]
        )
    }
    val compatibilityCacheLocation = remember(
        compatibilityPreferences[CLASSIC_IMAGE_CACHE_LOCATION_PREFERENCE_KEY]
    ) {
        parseCompatCacheLocation(
            compatibilityPreferences[CLASSIC_IMAGE_CACHE_LOCATION_PREFERENCE_KEY]
        )
    }
    val compatibilityCatalogCacheLocation = remember(
        compatibilityPreferences[CLASSIC_CATALOG_IMAGE_CACHE_LOCATION_PREFERENCE_KEY]
    ) {
        parseCompatCacheLocation(
            compatibilityPreferences[CLASSIC_CATALOG_IMAGE_CACHE_LOCATION_PREFERENCE_KEY]
        )
    }
    val diskBudget = splitImageDiskBudget(compatibilityImageCacheBytes)
    ConfigureOriginalMediaCache(originalMediaSession, platformContext, diskBudget.originals, compatibilityCacheLocation)
    val compatibilityImageLoader = rememberFutachaImageLoader(
        lightweightMode = devicePerformanceProfile.isLowSpec,
        performanceProfile = devicePerformanceProfile,
        httpClient = httpClient,
        imageTransport = imageTransport,
        diskCacheBytesOverride = if (originalMediaSession == null) compatibilityImageCacheBytes else diskBudget.images,
        originalMediaStore = promptMediaSource,
        cacheLocation = compatibilityCacheLocation,
        parallelismOverride = compatibilityImageParallelism
    )
    val compatibilityCatalogImageLoader = rememberFutachaImageLoader(
        lightweightMode = devicePerformanceProfile.isLowSpec,
        performanceProfile = devicePerformanceProfile,
        httpClient = httpClient,
        imageTransport = imageTransport,
        originalMediaStore = promptMediaSource,
        diskCacheBytesOverride = compatibilityCatalogImageCacheBytes,
        cacheLocation = compatibilityCatalogCacheLocation,
        parallelismOverride = compatibilityImageParallelism,
        diskCacheDirectoryName = CATALOG_IMAGE_DISK_CACHE_DIR
    )
    DisposableEffect(compatibilityImageLoader) {
        onDispose {
            runCatching { compatibilityImageLoader.shutdown() }
                .onFailure { error -> Logger.e(TAG, "Failed to shutdown compatibility ImageLoader", error) }
        }
    }
    DisposableEffect(compatibilityCatalogImageLoader) {
        onDispose {
            runCatching { compatibilityCatalogImageLoader.shutdown() }
                .onFailure { error -> Logger.e(TAG, "Failed to shutdown catalog ImageLoader", error) }
        }
    }
    val highQualityThumbnailMode = com.valoser.futacha.shared.ui.image.rememberHighQualityThumbnailMode(compatibilityStore)
    val thumbnailGifAnimation = com.valoser.futacha.shared.ui.image.rememberThumbnailGifAnimation(compatibilityStore)
    // C-3: on Android nothing else consumes the AI bridge in this mode, so
    // watch/AppFunctions commands piled up and replayed after a switch. This
    // branch returns before the modern collector, so only one is active.
    // Received only while unlocked; each keeps its arrival time so one that
    // waited behind a relock is dropped like in the modern branch (C-1).
    // The queue is the Activity's ViewModel's (11-4 (a)).
    val compatBridgeQueue by appViewModel.compatBridgeQueue.collectAsState()
    if (consumeAiCommandBridge) {
        LaunchedEffect(appViewModel) { appViewModel.startCompatBridge() }
    }
    val compatBridgeHead = compatBridgeQueue.firstOrNull()
    LaunchedEffect(compatBridgeHead, isAppUnlocked) {
        val head = compatBridgeHead ?: return@LaunchedEffect
        if (!isAppUnlocked) return@LaunchedEffect
        appLock.awaitUnlocked()
        val decision = resolveAiCommandHoldDecision(
            ageMillis = head.ageMillis(),
            maxAgeMillis = head.maxAgeMillis,
            wasHeldByLock = appLock.wasHeldByLock(head.enqueuedAt)
        )
        if (decision != AiCommandHoldDecision.Run) {
            Logger.w(TAG, "Dropped held AI command in compatibility mode: ${head.command.action.id}")
            appViewModel.consumeCompatBridge(head)
        }
    }
    val compatPlatformAiCommand = platformAiCommand ?: compatBridgeHead
        ?.takeIf {
            resolveAiCommandHoldDecision(
                ageMillis = it.ageMillis(),
                maxAgeMillis = it.maxAgeMillis,
                wasHeldByLock = appLock.wasHeldByLock(it.enqueuedAt)
            ) == AiCommandHoldDecision.Run
        }
        ?.command
    CompositionLocalProvider(
        LocalFutachaImageLoader provides compatibilityImageLoader,
        com.valoser.futacha.shared.ui.image.LocalHighQualityThumbnailMode provides highQualityThumbnailMode,
        com.valoser.futacha.shared.ui.image.LocalThumbnailGifAnimation provides thumbnailGifAnimation,
        LocalOriginalMediaSource provides promptMediaSource,
        LocalMediaFeatureSettings provides mediaFeatureSettings,
        LocalMediaFeatureUpdater provides updateMediaFeatures,
        com.valoser.futacha.shared.ui.image.LocalPromptContentVisible provides !promptPrivacyEnabled,
        LocalMediaFeatureGate provides mediaFeatureGate,
        com.valoser.futacha.shared.ui.media.LocalAnalysisModelStore provides analysisModels,
        com.valoser.futacha.shared.audio.LocalSpeechRuntime provides speechRuntime
    ) {
        com.valoser.futacha.shared.ui.media.DeviceImageEditingHost(fileSystem, stateStore) {
        ToshiakiApp(
            store = compatibilityStore,
            repository = sharedRepository,
            stateStore = stateStore,
            historyAutoSavedThreadRepository = autoSavedThreadRepository,
            httpClient = httpClient,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            savedThreadRepository = compatibilitySavedThreadRepository,
            compatibilityHistoryRefresh = compatibilityHistoryRefresh,
            historyRefresher = sharedHistoryRefresher,
            appVersion = remember(versionChecker) { versionChecker?.getCurrentVersion() ?: "1.0" },
            imageLoader = compatibilityImageLoader,
            catalogImageLoader = compatibilityCatalogImageLoader,
            initialThreadDeepLink = platformThreadDeepLink.takeIf { isAppUnlocked },
            initialThreadDeepLinkPreapprovedBoardRegistration =
                platformThreadDeepLinkPreapprovedBoardRegistration,
            onThreadDeepLinkConsumed = onPlatformThreadDeepLinkConsumed,
            initialBoardDeepLink = platformBoardDeepLink.takeIf { isAppUnlocked },
            onBoardDeepLinkConsumed = onPlatformBoardDeepLinkConsumed,
            // Android hands `futacha://ai` links over as links; they were
            // never consumed in this mode (C4-4).
            platformAiDeepLink = platformAiDeepLink,
            onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
            // Passed while locked too: ToshiakiApp records the arrival,
            // waits for the unlock itself and applies the 60 s lock expiry.
            platformAiCommand = compatPlatformAiCommand,
            onPlatformAiCommandConsumed = { consumed ->
                if (consumed === platformAiCommand) {
                    onPlatformAiCommandConsumed(consumed)
                } else {
                    val head = compatBridgeQueue.firstOrNull()
                    if (head != null && head.command === consumed) {
                        appViewModel.consumeCompatBridge(head)
                    }
                }
            },
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            onExitApplication = onExitApplication
        )
        }
    }
}
