@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import com.valoser.futacha.shared.classic.noticeDeadlineEpochMillis
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import coil3.compose.LocalPlatformContext
import coil3.ImageLoader
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.ClosedTabBatch
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.resolveCompatCloseToastDurationMillis
import com.valoser.futacha.shared.classic.shouldShowCompatCloseToast
import com.valoser.futacha.shared.classic.classicCatalogLastFetchCountPreferenceKey
import com.valoser.futacha.shared.classic.distinctCompatBoards
import com.valoser.futacha.shared.classic.distinctCompatTabs
import com.valoser.futacha.shared.classic.distinctCompatHistory
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.classic.reduceCompatibilityWorkspace
import com.valoser.futacha.shared.classic.refreshCompatTabsInBackground
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.buildImportedHistoryRepository
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.parseFutachaAiDeepLink
import com.valoser.futacha.shared.ai.watchRelayLinkNoticeOutsideFutacha
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.addPlatformImageComponents
import coil3.serviceLoaderEnabled
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.ui.FutachaAppLockHolder

// HttpBoardApi deliberately gets two attempts for Futaba's occasionally
// stale keep-alive sockets. The former 15-second screen timeout cancelled that
// retry loop midway, leaving a cold thread dependent on a manual reload.
internal const val TOSHIAKI_THREAD_LOAD_TIMEOUT_MILLIS = 75_000L

internal const val TOSHIAKI_CATALOG_REFRESH_TIMEOUT_MILLIS = 20_000L

internal const val TOSHIAKI_CATALOG_MAX_ROLLBACK_GENERATIONS = 4

internal const val TOSHIAKI_CATALOG_LAYOUT_SWITCH_LOADING_MIN_MILLIS = 320L

internal const val TOSHIAKI_DROPPED_PROBE_TOTAL_TIMEOUT_MILLIS = 5_000L

internal const val TOSHIAKI_DROPPED_PROBE_MAX_ITEMS = 64

internal const val TOSHIAKI_PHASH_SAVE_BATCH = 16

internal const val TOSHIAKI_READ_ALOUD_TIMER_TICK_MILLIS = 5_000L

/** How long read-aloud waits for new replies to pass the display filtering after a reload brought them. */
internal const val TOSHIAKI_READ_ALOUD_FILTER_WAIT_MILLIS = 5_000L

/** Read-aloud's reload brought replies past the last one spoken ([cursor] indexes the thread's posts). */
internal fun toshiakiReadAloudReloadBroughtNewPosts(loadedPostCount: Int, cursor: Int): Boolean = loadedPostCount > cursor

private const val TOSHIAKI_CLOSED_BATCH_DEADLINE_RECHECK_MILLIS = 1_000L

internal val TOSHIAKI_THREAD_PLATFORM_AI_ACTIONS = setOf(
    FutachaAiAction.RefreshCurrentThread,
    FutachaAiAction.ScrollThreadToTop,
    FutachaAiAction.ScrollThreadToBottom,
    FutachaAiAction.StartThreadSearch,
    FutachaAiAction.SearchThread,
    FutachaAiAction.NextSearchResult,
    FutachaAiAction.PreviousSearchResult,
    FutachaAiAction.OpenGallery,
    FutachaAiAction.OpenThreadSettings,
    FutachaAiAction.SaveCurrentThread,
    FutachaAiAction.DraftReply,
    FutachaAiAction.StartThreadReadAloud,
    FutachaAiAction.PauseThreadReadAloud,
    FutachaAiAction.StopThreadReadAloud,
    FutachaAiAction.NextThreadReadAloud,
    FutachaAiAction.PreviousThreadReadAloud
)

internal fun toshiakiCatalogLastFetchCountKey(boardKey: String, sort: ClassicCatalogSort): String =
    classicCatalogLastFetchCountPreferenceKey(boardKey, sort.name)

internal class ToshiakiCatalogRefreshTimeoutException : IllegalStateException()

internal fun toshiakiFixtureThreadUrl(board: ClassicBoard, item: CatalogItem): String =
    "${board.canonicalUrl.trimEnd('/')}/res/${item.id}.htm"

internal fun formatCompatCatalogTime(epochMillis: Long): String {
    val local = Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    return local.format(DateText.HOUR_MINUTE)
}

@Composable
fun ToshiakiApp(
    store: ClassicStore,
    repository: BoardRepository?,
    stateStore: AppStateStore? = null,
    historyAutoSavedThreadRepository: SavedThreadRepository? = null,
    httpClient: FutachaHttp? = null,
    fileSystem: FileSystem? = null,
    cookieRepository: CookieRepository? = null,
    savedThreadRepository: SavedThreadRepository? = null,
    compatibilityHistoryRefresh: (suspend () -> Result<String>)? = null,
    appVersion: String = "1.0",
    imageLoader: ImageLoader? = null,
    /** ふたちゃ's history refresher (the shared AppState history); null hides the history tools' refresh. */
    historyRefresher: com.valoser.futacha.shared.service.HistoryRefresher? = null,
    catalogImageLoader: ImageLoader? = null,
    initialThreadDeepLink: String? = null,
    initialThreadDeepLinkPreapprovedBoardRegistration: Boolean = false,
    onThreadDeepLinkConsumed: (String) -> Unit = {},
    initialBoardDeepLink: String? = null,
    onBoardDeepLinkConsumed: (String) -> Unit = {},
    platformAiDeepLink: String? = null,
    onPlatformAiDeepLinkConsumed: (String) -> Unit = {},
    platformAiCommand: FutachaAiCommand? = null,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    onArchiveReportEnqueued: (Int) -> Unit = {},
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    onExitApplication: () -> Unit
) {
    val platformContext = LocalPlatformContext.current
    // NetworkFetcher.Factory(networkClient) is the only way to route Coil through the shared client.
    @OptIn(coil3.annotation.ExperimentalCoilApi::class)
    val effectiveImageLoader = imageLoader ?: remember(platformContext, httpClient) {
        // ToshiakiApp is also used directly by host/instrumentation tests.
        // Keep that supported without requiring every caller to know about the
        // application-level image loader provider.
        ImageLoader.Builder(platformContext)
            .serviceLoaderEnabled(false)
            .components {
                addPlatformImageComponents(httpClient?.let { com.valoser.futacha.shared.media.transport.imageOkHttpClientOver(it) })
                httpClient?.let { com.valoser.futacha.shared.media.transport.coilNetworkClientOver(it) }?.let { client -> add(coil3.network.NetworkFetcher.Factory(networkClient = { com.valoser.futacha.shared.ui.image.CacheOnlyAwareNetworkClient(client) })) }
            }
            .build()
    }
    val relatedTap by remember(store) {
        store.preferences.map { it.classicPreferenceValue("control", "controlPostTapBehavior") == "related" }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(false)
    val effectiveCatalogImageLoader = catalogImageLoader ?: effectiveImageLoader
    DisposableEffect(effectiveImageLoader, imageLoader) {
        onDispose {
            if (imageLoader == null) effectiveImageLoader.shutdown()
        }
    }
    val historyImageRepositories = com.valoser.futacha.shared.ui.image.rememberHistoryImageRepositories(
        fileSystem, historyAutoSavedThreadRepository
    )
    com.valoser.futacha.shared.ui.privacy.PrivacyModeHost(store, stateStore, compatibilityMode = true, ngPolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.COMPAT) {
    CompositionLocalProvider(
        com.valoser.futacha.shared.ui.board.LocalRelatedPostTap provides relatedTap,
        LocalCompatAiPreviewCache provides remember(store, stateStore) { ToshiakiAiPreviewCache() },
        com.valoser.futacha.shared.ui.image.LocalHistoryImageRepositories provides historyImageRepositories,
        LocalFutachaImageLoader provides effectiveImageLoader,
        LocalFutachaCatalogImageLoader provides effectiveCatalogImageLoader
    ) {
        ToshiakiAppContent(
            store = store,
            repository = repository,
            stateStore = stateStore,
            historyAutoSavedThreadRepository = historyAutoSavedThreadRepository,
            httpClient = httpClient,
            fileSystem = fileSystem,
            cookieRepository = cookieRepository,
            savedThreadRepository = savedThreadRepository,
            compatibilityHistoryRefresh = compatibilityHistoryRefresh,
            appVersion = appVersion,
            historyRefresher = historyRefresher,
            catalogImageLoader = effectiveCatalogImageLoader,
            initialThreadDeepLink = initialThreadDeepLink,
            initialThreadDeepLinkPreapprovedBoardRegistration =
                initialThreadDeepLinkPreapprovedBoardRegistration,
            onThreadDeepLinkConsumed = onThreadDeepLinkConsumed,
            initialBoardDeepLink = initialBoardDeepLink,
            onBoardDeepLinkConsumed = onBoardDeepLinkConsumed,
            platformAiDeepLink = platformAiDeepLink,
            onPlatformAiDeepLinkConsumed = onPlatformAiDeepLinkConsumed,
            platformAiCommand = platformAiCommand,
            onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            onExitApplication = onExitApplication
        )
    }
    }
}

@Composable
private fun ToshiakiAppContent(
    store: ClassicStore,
    repository: BoardRepository?,
    stateStore: AppStateStore? = null,
    historyAutoSavedThreadRepository: SavedThreadRepository? = null,
    httpClient: FutachaHttp? = null,
    fileSystem: FileSystem? = null,
    cookieRepository: CookieRepository? = null,
    savedThreadRepository: SavedThreadRepository? = null,
    compatibilityHistoryRefresh: (suspend () -> Result<String>)? = null,
    appVersion: String = "1.0",
    historyRefresher: com.valoser.futacha.shared.service.HistoryRefresher? = null,
    catalogImageLoader: ImageLoader,
    initialThreadDeepLink: String? = null,
    initialThreadDeepLinkPreapprovedBoardRegistration: Boolean = false,
    onThreadDeepLinkConsumed: (String) -> Unit = {},
    initialBoardDeepLink: String? = null,
    onBoardDeepLinkConsumed: (String) -> Unit = {},
    platformAiDeepLink: String? = null,
    onPlatformAiDeepLinkConsumed: (String) -> Unit = {},
    platformAiCommand: FutachaAiCommand? = null,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    onArchiveReportEnqueued: (Int) -> Unit = {},
    onArchiveReportEnabledChanged: (Boolean) -> Unit = {},
    onExitApplication: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    // The mirrors of the store below run only while the app is started: in the background each change of the store
    // (a patrol, a watch sync, another mode's write) ran this screen's work with nothing on screen (CollectWhileStopped).
    val screenLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // Links and AI commands wait for a post being sent (L30).
    val postingInFlight = com.valoser.futacha.shared.ui.LocalPostingInFlight.current
    val apngMarkerCache = remember(scope) { ToshiakiApngMarkerCache(scope) }
    val updateCheckEnabled by produceState(initialValue = true, stateStore) {
        stateStore?.isUpdateCheckEnabled?.flowWithLifecycle(screenLifecycle)?.collect { value = it }
    }
    val importedHistoryRepository = remember(fileSystem) {
        buildImportedHistoryRepository(fileSystem)
    }
    // The workspace and the store copies live in a ViewModel owned by this screen (11-5C): one per composition, as before.
    val workspaceModel = rememberCompatWorkspaceViewModel()
    var state by workspaceModel.stateState
    val stateRef = StateRef({ state }, { state = it })
    val isAppUnlocked = com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current
    // Command handling reads the lock outside composition: Android pauses
    // recomposition after ON_STOP, so [isAppUnlocked] stays stale (C-1).
    val appLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current ?: remember {
        com.valoser.futacha.shared.ui.FutachaAppLockHolder().apply {
            openSessionWithoutLock()
            setContentVisible(true)
        }
    }
    var boards by workspaceModel.boardsState
    val boardsRef = StateRef({ boards }, { boards = it })
    var boardsLoaded by workspaceModel.boardsLoadedState
    val boardsLoadedRef = StateRef({ boardsLoaded }, { boardsLoaded = it })
    var histories by workspaceModel.historiesState
    var historiesLoaded by workspaceModel.historiesLoadedState
    var workspaceLoaded by workspaceModel.workspaceLoadedState
    var preferences by workspaceModel.preferencesState
    var preferencesLoaded by workspaceModel.preferencesLoadedState
    val preferencesLoadedRef = StateRef({ preferencesLoaded }, { preferencesLoaded = it })
    val appDialogs = remember { ToshiakiAppDialogState() }
    var changeLogChecked by appDialogs.changeLogCheckedState
    // Parsed once per stored value: a fresh list on every recomposition made
    // ToshiakiCatalogScreen/ToshiakiThreadScreen impossible to skip.
    val archiveSearchHistoryRaw = preferences[TOSHIAKI_ARCHIVE_SEARCH_HISTORY_KEY]
    val archiveSearchHistory = remember(archiveSearchHistoryRaw) {
        parseCompatArchiveSearchHistory(archiveSearchHistoryRaw)
    }
    var catalogSelectorOpen by rememberSaveable { mutableStateOf(false) }
    val appNavigation = remember {
        ToshiakiAppNavigationState(
            drawerPreviewOffsetPxInitial = 0f,
        )
    }
    var threadSelectorOpen by rememberSaveable { mutableStateOf(false) }
    var ngRules by workspaceModel.ngRulesState
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    // Threads created per board: a catalog placement made before one no longer applies (L37).
    var toolbarLoad by remember(store) { mutableStateOf(ToshiakiToolbarLoadResult()) }
    val toolbarItemsBySurface = toolbarLoad.items
    var toolbarLoadInProgress by remember(store) { mutableStateOf(false) }
    // Settings screens are host-level destinations and therefore leave the
    // composition while a child page is open. Keep only the root anchor at
    // workspace level so returning from a child restores the exact root
    // position. Child pages intentionally start at the top each time, as in
    // the reference app's separate PreferenceActivity instances (#39).
    // This value is only consumed after navigation changes the host. Keeping it
    // outside snapshot state avoids recomposing the whole app for every pixel
    // scrolled in Settings while preserving the exact return position.
    val settingsRootScrollPosition = remember { arrayOfNulls<Pair<Int, Int>>(1) }
    // Thread screens report an exact close/Undo anchor on every scroll frame.
    // Retain that operational value without making the workspace snapshot
    // observable; persistence still runs after the existing debounce.
    val latestThreadScrollAnchors = remember { mutableMapOf<String, ScrollAnchor>() }
    var previousCompatHost by appNavigation.previousCompatHostState
    val threadReturn = remember { ToshiakiThreadReturnTracker() }
    val pendingPostRefreshTabs = remember { mutableSetOf<String>() }
    var pendingUnregisteredDeepLink by appDialogs.pendingUnregisteredDeepLinkState
    var deepLinkError by appDialogs.deepLinkErrorState
    var mixOverlayId by rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    LaunchedEffect(com.valoser.futacha.shared.site.MixAvailability.enabled) {
        if (!com.valoser.futacha.shared.site.MixAvailability.enabled) mixOverlayId = null
    }
    val mixStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val confirmMixMembers = com.valoser.futacha.shared.ui.board.mix.rememberMixR18Confirmation(store)
    var aimogeCalendarOpen by appDialogs.aimogeCalendarOpenState
    // A result told without stopping what the person is doing (audit L34: the history refresh, up to a minute, ended in a
    // dialog over whatever screen was open by then).
    val saveNotices = remember { ToshiakiSaveNotices() }
    val pageSaves = remember { ToshiakiPageSaves() }
    // "全タブ更新確認": one at a time, and its end is told (re-audit L17: pressed again it ran beside itself, and nothing
    // said when it was over).
    var refreshingAllTabs by appNavigation.refreshingAllTabsState
    val threadAiSlot = remember { ToshiakiAiScreenCommandSlot() }
    val pendingThreadCommandTarget = remember(com.valoser.futacha.shared.ui.AiCommandEffectKey(threadAiSlot.pending)) {
        state.activeTabKey
    }
    LaunchedEffect(state.activeTabKey, state.host) {
        if (threadAiSlot.pending != null &&
            (state.activeTabKey != pendingThreadCommandTarget || state.host !is ClassicHost.ThreadWorkspace)) {
            threadAiSlot.clear()
        }
    }
    var platformAiFeedback by appDialogs.platformAiFeedbackState
    // A command the thread never consumes must not block later ones, but the
    // wait covers a slow thread load (up to ~75 s) and the user is told when
    // one is dropped (C-5). The age counts from the forwarding, also while
    // stopped or locked, and one held behind the lock follows the 60 s rule
    // (C4-1/E4-1).
    LaunchedEffect(com.valoser.futacha.shared.ui.AiCommandEffectKey(threadAiSlot.pending), isAppUnlocked) {
        threadAiSlot.supervise(appLock)?.let { platformAiFeedback = it }
    }
    val catalogAiSlot = remember { ToshiakiAiScreenCommandSlot() }
    LaunchedEffect(com.valoser.futacha.shared.ui.AiCommandEffectKey(catalogAiSlot.pending), isAppUnlocked) {
        catalogAiSlot.supervise(appLock)?.let { platformAiFeedback = it }
    }
    var boardUpdateNotice by appDialogs.boardUpdateNoticeState
    var closeToastVisible by appDialogs.closeToastVisibleState
    var isCompatHostForeground by appNavigation.isCompatHostForegroundState
    var workspaceRecord by appNavigation.workspaceRecordState
    // A committed refresh is fresh for this Activity session. Persisted
    // snapshots regain their cache timestamp after process recreation (#46).
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var threadDrawerOpeningAllowed by appNavigation.threadDrawerOpeningAllowedState
    val toolbarLoadingStyle = preferences.classicPreferenceValue(
        "design", "designLoading", "ローディング"
    ) ?: "デフォルト"
    with(appDialogs.boardUpdateNoticeState) { EndsAfter { 2_000 } }
    // ViewPager keeps each fragment instance alive while another tab is selected.
    // SaveableStateHolder gives the Compose implementation the same per-tab lifetime
    // for LazyList/search/dialog state instead of reusing the active tab's state.
    val threadStateHolder = rememberSaveableStateHolder()
    PruneCompatClosedTabSaveableState(threadStateHolder) { state }
    // Catalog is removed from the host tree while a thread, settings, or another
    // secondary screen is visible. Keep one saveable state per board so returning
    // to the catalog restores the exact grid/list position instead of recreating a
    // new LazyGridState at item 0.
    val catalogStateHolder = rememberSaveableStateHolder()
    val mediaReturnOrigin = toshiakiMediaReturnOrigin(state.host)
    val mediaReturnState = remember(mediaReturnOrigin) { ToshiakiMediaReturnState() }
    val compatPlatformContext = LocalPlatformContext.current
    val externalWatcher = rememberCompatExternalWatcher(store)
    var watcherManagerOpen by appDialogs.watcherManagerOpenState
    var externalWatcherSnapshot by appDialogs.externalWatcherSnapshotState
    val latestCompatTabs by rememberUpdatedState(state.tabs)
    // Optimistic tabs opened before their store write commits; see ReplaceTabs.
    val optimisticOpenTabs = remember { LinkedHashMap<String, ClassicTab>() }
    // Close batches the user undid, possibly before their close write committed.
    val undoneCloseBatchIds = remember { mutableSetOf<String>() }
    val closedTabHistory = remember(store) { ToshiakiClosedTabHistoryDeletes(store) }
    val latestCompatPreferences by rememberUpdatedState(preferences)
    val latestCompatPreferencesRef = StateRef({ latestCompatPreferences })
    val latestCompatBoards by rememberUpdatedState(boards)
    val latestCompatHistories by rememberUpdatedState(histories)
    // A reference Activity starts the status AsyncTask from onCreate and does
    // not cancel it merely because the user opens Settings. Keep the probe in
    // the root composition scope rather than tying its lifetime to one host.
    val cacheStatusProbeJob = remember { ToshiakiCacheHealthRun() }
    val platformAiHistoryRefresh = remember { ToshiakiJobSlot() }
    val referenceTimerHostActive = when (state.host) {
        ClassicHost.Main, is ClassicHost.Catalog, is ClassicHost.ThreadWorkspace -> true
        else -> false
    }
    ToshiakiForegroundLifecycleEffect { isCompatHostForeground = it }
    ToshiakiDroppedReferencePruneEffect(
        store = store,
        active = workspaceLoaded && historiesLoaded && boardsLoaded && preferencesLoaded,
        tabs = state.tabs,
        pendingClose = state.pendingClose,
        histories = histories,
        boards = boards
    )

    // A store write a person asked for runs on lasting work, so a mode switch never stops it half way (ToshiakiStoreWork).
    val storeWork = remember(lastingWork) {
        ToshiakiStoreWork(lastingWork, "CompatibilityApp", defaultMessage = "保存に失敗しました") { words -> deepLinkError = words }
    }

    // Work of the screen's own (a check of every tab): ends with the mode; a failure is logged.
    fun launchOnScreenSafely(operation: String, block: suspend () -> Unit): Job =
        scope.launch {
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { block() }
                .onFailure { failure -> Logger.e("CompatibilityApp", "$operation failed", failure) }
        }

    // One check of all the tabs at a time, from the drawer, the toolbars and the tab list alike, and its end is told
    // (L40: the toolbars and the tab list started one more check on each press, all running at once, telling nothing).
    fun checkAllTabs(activeRepository: BoardRepository) {
        if (refreshingAllTabs) {
            saveNotices.offerTimed(TOSHIAKI_REFRESH_ALL_TABS_BUSY_NOTICE)
            return
        }
        refreshingAllTabs = true
        launchOnScreenSafely("refresh all tabs") {
            try {
                val result = refreshCompatTabsInBackground(
                    store = store,
                    repository = activeRepository,
                    nowEpochMillis = Clock.System.now().toEpochMilliseconds(),
                    maxTabs = Int.MAX_VALUE,
                    checkUpdates = true,
                    checkExistence = true,
                    existenceStaleMillis = 0L,
                    checkWatchWords = false
                )
                saveNotices.offerTimed(toshiakiRefreshAllTabsDoneNotice(result))
            } finally {
                refreshingAllTabs = false
            }
        }
    }

    // Board pins (shared AppState; null without a state store): see CompatBoardPinSupport.kt.
    val boardPins = rememberCompatBoardPins(stateStore) { block ->
        storeWork.launchTold("board pin", "ピン留めを保存できませんでした") { block() }
    }
    // The common NG lists of ふたちゃ / ふたばー風 (edit, and apply behind a switch): see ToshiakiCommonNg.kt.
    val commonNg = rememberCompatCommonNg(stateStore, store, preferences)
    // History tools (a control-page switch, AppState only): see ToshiakiHistoryTools.kt.
    val historyTools = rememberCompatHistoryTools(
        stateStore = stateStore,
        preferences = preferences,
        fileSystem = fileSystem,
        sources = remember(historyAutoSavedThreadRepository, savedThreadRepository, importedHistoryRepository) {
            com.valoser.futacha.shared.ui.HistoryArchiveSources.of(
                historyAutoSavedThreadRepository, savedThreadRepository, importedHistoryRepository
            )
        },
        importedHistoryRepository = importedHistoryRepository,
        historyRefresher = historyRefresher,
        appVersion = appVersion,
        onMessage = { saveNotices.offerTimed(it) }
    )

    suspend fun loadPendingClosedTabsSafely(): ClosedTabBatch? = try {
        store.loadPendingClosedTabs(Clock.System.now().toEpochMilliseconds())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        // Activity recreation and store teardown can overlap the expiry read.
        // A stale Undo batch is recoverable on the next app start; it must not
        // take down the Compose host with an uncaught SQLite exception.
        Logger.e("CompatibilityApp", "Failed to load pending closed tabs", failure)
        null
    }

    fun restoreOptimisticTab(tabKey: String, previousTabs: List<ClassicTab>) {
        val previousTab = previousTabs.firstOrNull { it.key == tabKey }
        val currentWithoutOptimistic = state.tabs.filterNot { it.key == tabKey }.toMutableList()
        if (previousTab != null) {
            val previousIndex = previousTabs.indexOfFirst { it.key == tabKey }
            currentWithoutOptimistic.add(
                previousIndex.coerceIn(0, currentWithoutOptimistic.size),
                previousTab
            )
        }
        state = state.copy(tabs = distinctCompatTabs(currentWithoutOptimistic))
    }

    /**
     * Deletes the history rows of [canonicalUrls] the way the drawer's 「削除する」 does (every mode's copy and the
     * stored bodies). Used by the history-delete action and by the optional 「タブを閉じたら履歴も消す」 link.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteCompatHistoryRows(entries: List<ClassicHistoryEntry>): Unit = deleteCompatHistoryRowsAtOnce(
        modernStore = stateStore,
        compatibilityStore = store,
        autoSavedThreadRepository = historyAutoSavedThreadRepository,
        importedHistoryRepository = importedHistoryRepository,
        entries = entries
    )

    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) {
        dispatchToshiakiEvent(
            requested = requested,
            keepMixReturn = keepMixReturn,
            appNavigation = appNavigation,
            catalogSelectorOpenRef = StateRef({ catalogSelectorOpen }, { catalogSelectorOpen = it }),
            appDialogs = appDialogs,
            deleteCompatHistoryRows = { deleteCompatHistoryRows(it) },
            latestThreadScrollAnchors = latestThreadScrollAnchors,
            storeWork = storeWork,
            mixOverlayIdRef = StateRef({ mixOverlayId }, { mixOverlayId = it }),
            onExitApplication = onExitApplication,
            preferencesRef = StateRef({ preferences }, { preferences = it }),
            scope = lastingWork,
            stateRef = StateRef({ state }, { state = it }),
            store = store,
            threadSelectorOpenRef = StateRef({ threadSelectorOpen }, { threadSelectorOpen = it }),
            undoneCloseBatchIds = undoneCloseBatchIds,
            closedTabHistory = closedTabHistory,
        )
    }
    // Effects dispatch after their waits (a store write, a posting in flight): with the newest composition's step.
    val latestDispatch by rememberUpdatedState<(ClassicEvent) -> Unit> { dispatch(it) }

    fun preferredDrawerPage(): ClassicDrawerPage = state.lastDrawerPage ?: when (state.host) {
        // The tab drawer is the thread-screen default in the reference app;
        // other hosts open the history page on their first use.
        is ClassicHost.ThreadWorkspace -> ClassicDrawerPage.TABS
        else -> ClassicDrawerPage.HISTORY
    }

    fun openPreferredDrawer() {
        dispatch(ClassicEvent.OpenDrawer(preferredDrawerPage()))
    }

    // Empty placeholders before the store has loaded are not the user's
    // boards, history or settings; the theme guard relies on this.
    LaunchedEffect(store) {
        store.isLoaded.first { it }
        store.boards.flowWithLifecycle(screenLifecycle).collectLatest {
            boards = distinctCompatBoards(it.filter { board -> com.valoser.futacha.shared.site.isSiteAddressShown(board.canonicalUrl) })
            boardsLoaded = true
        }
    }
    LaunchedEffect(store) {
        store.isLoaded.first { it }
        // A long history is de-duplicated (and compared) off the main thread.
        store.history
            .map { list -> distinctCompatHistory(list.filter { com.valoser.futacha.shared.site.isSiteAddressShown(it.canonicalUrl) }) }
            .distinctUntilChanged()
            .flowOn(AppDispatchers.parsing)
            .flowWithLifecycle(screenLifecycle)
            .collectLatest {
                histories = it
                historiesLoaded = true
            }
    }
    LaunchedEffect(store) {
        store.isLoaded.first { it }
        store.preferences.flowWithLifecycle(screenLifecycle).collectLatest {
            preferences = it
            preferencesLoaded = true
        }
    }
    LaunchedEffect(
        preferencesLoaded,
        workspaceLoaded,
        boardsLoaded,
        historiesLoaded,
        appVersion,
        initialThreadDeepLink,
        initialBoardDeepLink,
        state.host
    ) {
        if (changeLogChecked || !preferencesLoaded || !workspaceLoaded ||
            !boardsLoaded || !historiesLoaded || state.host != ClassicHost.Main ||
            initialThreadDeepLink != null || initialBoardDeepLink != null
        ) return@LaunchedEffect
        changeLogChecked = true
        // This effect restarts whenever one of its keys changes (a loaded flag, the host). A restart cancels what
        // it was suspended in and finds changeLogChecked already set, so the check would never finish and the
        // update notice would be lost. Run the check in the composition's own scope, which key changes leave alone.
        // The app's own move: shown only while the person made no move since the check began (ScreenMoves).
        val move = appNavigation.moves.sinceNow()
        scope.launch {
            storeWork.persist("change log startup check") {
                val before = store.loadPreference(TOSHIAKI_USED_VERSION_KEY)
                if (consumeCompatChangeLogUpdate(store, appVersion) &&
                    !appNavigation.moves.showIfLatest(move) { latestDispatch(ClassicEvent.OpenHost(ClassicHost.ChangeLog())) } &&
                    before != null
                ) {
                    // Not shown, the person having moved while it was checked: the notice waits for the next start.
                    store.savePreference(TOSHIAKI_USED_VERSION_KEY, before)
                }
            }
        }
    }
    LaunchedEffect(store) { store.ngRules.flowWithLifecycle(screenLifecycle).collectLatest { ngRules = it } }
    LaunchedEffect(store, toolbarRefreshToken) {
        toolbarLoadInProgress = true
        try {
            toolbarLoad = loadCompatToolbarsWithRecovery(toolbarLoad.items, store::loadToolbar)
        } finally {
            toolbarLoadInProgress = false
        }
    }
    var customFontPath by appDialogs.customFontPathState
    LaunchedEffect(fileSystem, preferences[classicPreferenceStorageKey("design", "dummyCustomFont")]) {
        val selectedFont = preferences[classicPreferenceStorageKey("design", "dummyCustomFont")]
            ?.takeUnless { it.isBlank() || it == "デフォルト" }
        customFontPath = if (fileSystem == null || selectedFont == null) {
            null
        } else {
            withContext(AppDispatchers.io) {
                sharedCustomFontFile(fileSystem, selectedFont)?.let(fileSystem::resolveAbsolutePath)
            }
        }
    }
    val customFontFamily = rememberCompatCustomFontFamily(customFontPath)
    ToshiakiReferenceTimerEffect(
        cacheStatusProbeJob = cacheStatusProbeJob,
        httpClient = httpClient,
        appNavigation = appNavigation,
        latestCompatPreferencesRef = latestCompatPreferencesRef,
        storeWork = storeWork,
        preferencesLoadedRef = preferencesLoadedRef,
        referenceTimerHostActive = referenceTimerHostActive,
        scope = scope,
        stateRef = stateRef,
        store = store,
    )
    // Keyed on stable inputs only: navigating between Main, a catalog and a
    // thread must not restart the timer (and with it every interval).
    // Outlives the loop, which a child screen cancels: a pass goes on from where it stopped (audit M21).
    val foregroundPassProgress = remember(store) { ToshiakiForegroundPassProgress() }
    LaunchedEffect(
        repository,
        store,
        compatPlatformContext,
        isCompatHostForeground,
        referenceTimerHostActive,
        preferencesLoaded,
        boardsLoaded,
        historiesLoaded,
        workspaceLoaded
    ) {
        if (
            !isCompatHostForeground || !referenceTimerHostActive || !preferencesLoaded || !boardsLoaded ||
            !historiesLoaded || !workspaceLoaded
        ) return@LaunchedEffect
        val activeRepository = repository ?: return@LaunchedEffect
        runCompatForegroundRefreshLoop(
            store = store,
            repository = activeRepository,
            platformContext = compatPlatformContext,
            preferences = { latestCompatPreferences },
            tabs = { latestCompatTabs },
            boards = { latestCompatBoards },
            histories = { latestCompatHistories },
            persist = storeWork,
            progress = foregroundPassProgress
        )
    }
    val latestDeleteCompatHistoryRows by rememberUpdatedState<suspend (List<ClassicHistoryEntry>) -> Unit> { rows -> lastingWork.async { deleteCompatHistoryRows(rows) }.await() }
    LaunchedEffect(store) {
        val pending = loadPendingClosedTabsSafely()
        if (pending != null) state = state.copy(pendingClose = pending)
        // The closes the app ended after, before their notice did.
        storeWork.launchTold("closed tab history", "履歴の削除に失敗しました") {
            closedTabHistory.deleteFinal(showing = pending?.id, latestDeleteCompatHistoryRows)
        }
    }
    LaunchedEffect(store) {
        combine(store.tabs, store.workspace) { tabs, workspace ->
            tabs.filter { com.valoser.futacha.shared.site.isSiteAddressShown(it.canonicalUrl) } to workspace
        }
            .flowWithLifecycle(screenLifecycle)
            .collectLatest { (tabs, workspace) ->
                workspaceRecord = workspace
                state = reduceCompatibilityWorkspace(
                    state,
                    ClassicEvent.ReplaceTabs(tabs, workspace.activeTabKey, optimisticOpenTabs.values.toList())
                ).state.copy(
                    catalogHostBoardKey = workspace.catalogHostBoardKey,
                    selectorPresentation = if (
                        preferences.classicPreferenceValue(
                            "design", "designTabSelectorLocation", "タブ一覧の表示位置"
                        )?.let { toshiakiPreferenceDisplayValue("designTabSelectorLocation", it) } ==
                            "ツールバーの上に重ねる"
                    ) SelectorPresentation.OVER else SelectorPresentation.ABOVE
                )
                workspaceLoaded = true
            }
    }
    LaunchedEffect(
        preferencesLoaded,
        preferences.classicPreferenceValue("design", "designTabSelectorOpened", "最初から表示する")
    ) {
        if (!preferencesLoaded) return@LaunchedEffect
        val initiallyOpen = preferences.classicPreferenceValue(
            "design", "designTabSelectorOpened", "最初から表示する"
        ) == "ON"
        state = state.copy(selectorOpen = initiallyOpen)
        // This preference is the initial visibility for both activities in the
        // reference app. Toolbar toggles are temporary UI state: they must not
        // turn an OFF startup preference into a permanently open selector.
        // Re-apply both values when the preference itself changes so switching
        // OFF in Settings takes effect for Catalog and Thread together.
        catalogSelectorOpen = initiallyOpen
        threadSelectorOpen = initiallyOpen
    }
    LaunchedEffect(
        preferencesLoaded,
        preferences.classicPreferenceValue("design", "designTabSelectorLocation", "タブ一覧の表示位置")
    ) {
        if (!preferencesLoaded) return@LaunchedEffect
        state = state.copy(
            selectorPresentation = if (
                preferences.classicPreferenceValue(
                    "design", "designTabSelectorLocation", "タブ一覧の表示位置"
                )?.let { toshiakiPreferenceDisplayValue("designTabSelectorLocation", it) } ==
                    "ツールバーの上に重ねる"
            ) SelectorPresentation.OVER else SelectorPresentation.ABOVE
        )
    }
    LaunchedEffect(state.drawerPage) {
        if (state.drawerPage != null) drawerState.open() else drawerState.close()
    }
    LaunchedEffect(drawerState.currentValue) {
        if (drawerState.currentValue == DrawerValue.Closed && state.drawerPage != null) {
            dispatch(ClassicEvent.CloseDrawer)
        }
    }
    // A closed tab's undo notice ends at its own deadline, also in the background (the batch and its attachment are
    // discarded then); it wakes at most once a second, only until that deadline.
    val latestLoadPendingClosedTabsSafely by rememberUpdatedState<suspend () -> ClosedTabBatch?> { loadPendingClosedTabsSafely() }
    @Suppress("ScreenLoopWhileStopped")
    LaunchedEffect(state.pendingClose?.id) {
        val batch = state.pendingClose ?: return@LaunchedEffect
        while (true) {
            // Plan B6: the notice's own deadline; the record itself is kept 24 hours.
            val remaining = remainingCompatDeadlineMillis(
                batch.noticeDeadlineEpochMillis,
                Clock.System.now().toEpochMilliseconds()
            )
            if (remaining <= 0L) break
            // delay() may resume a fraction early; re-check the absolute deadline so an
            // early wake-up cannot strand the serialized batch and its attachment.
            delay(remaining.coerceIn(1L, TOSHIAKI_CLOSED_BATCH_DEADLINE_RECHECK_MILLIS))
        }
        if (state.pendingClose?.id == batch.id) {
            state = state.copy(pendingClose = null)
            // The close is final: the history waiting for it is deleted now (「タブを閉じたら履歴も消す」).
            storeWork.launchTold("closed tab history", "履歴の削除に失敗しました") {
                closedTabHistory.deleteFinal(showing = null, latestDeleteCompatHistoryRows)
            }
            // Expiry is a permanent discard boundary: remove the serialized draft and
            // let the platform store release its private attachment payload immediately.
            val _ = latestLoadPendingClosedTabsSafely()
        }
    }
    val closeToastDurationMillis = resolveCompatCloseToastDurationMillis(
        preferences.classicPreferenceValue(
            "control", "controlCloseToastDuration", "タブを閉じた時の通知"
        )
    )
    LaunchedEffect(state.pendingClose?.id, closeToastDurationMillis) {
        val batchId = state.pendingClose?.id
        val shouldShow = batchId != null && shouldShowCompatCloseToast(
            state.pendingClose?.tabs?.size ?: 0,
            closeToastDurationMillis
        )
        closeToastVisible = shouldShow
        if (shouldShow) {
            delay(closeToastDurationMillis)
            if (state.pendingClose?.id == batchId) closeToastVisible = false
        }
    }
    // Keep the workspace callback out of the thread screen.  Android 8/10's
    // OnBackPressedDispatcher ordering can deliver the callback registered by
    // the parent before the nested search callback, which skips the reference app-style
    // IME/focus/close stages.  The thread surface installs its own fallback
    // below, after its search/quote handlers.
    BackHandler(
        enabled = state.host !is ClassicHost.ThreadWorkspace
    ) {
        // The toolbar editor persists each change immediately, but the screen
        // behind it must also re-read the toolbar when Android's system Back
        // (gesture or 3-button navigation) is used.  The top-left arrow takes
        // this same refresh path in the editor callback; keep both paths
        // equivalent so a restart is never required to see the new toolbar.
        if (state.host is ClassicHost.ToolbarEditor) {
            toolbarRefreshToken += 1L
        }
        dispatch(ClassicEvent.Back)
    }

    suspend fun closeCompatDrawerSurface() {
        try {
            // Keep drawerContent composed until the modal surface has finished
            // closing. Removing it first can cancel close() on Android 11 and
            // leave a transparent layer intercepting the destination (#10).
            com.valoser.futacha.shared.util.moveDrawerUnlessHeld { drawerState.close() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // The activity may already be disposing the drawer. Callers still
            // clear the logical drawer state below.
        }
    }

    /**
     * Clear the logical drawer state before waiting for Material's close
     * animation.  Waiting first made history/tab/settings taps look dead when
     * the drawer animation was delayed by a busy frame (#10).
     */
    fun closeDrawerForNavigation() {
        dispatch(ClassicEvent.CloseDrawer)
        scope.launch { closeCompatDrawerSurface() }
    }

    fun openHistory(entry: ClassicHistoryEntry) {
        openToshiakiHistory(
            entry = entry,
            closeDrawerForNavigation = { closeDrawerForNavigation() },
            appDialogs = appDialogs,
            dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
            optimisticOpenTabs = optimisticOpenTabs,
            restoreOptimisticTab = { tabKey, previousTabs -> restoreOptimisticTab(tabKey, previousTabs) },
            scope = lastingWork,
            stateRef = StateRef({ state }, { state = it }),
            store = store,
        )
    }

    fun openExternalWatcherEntry(entry: ToshiakiExternalWatcherEntry) {
        val parsed = canonicalizeSiteThreadUrlAsLegacy(entry.threadUrl)
        if (parsed == null) return
        val board = boards.firstOrNull { it.canonicalUrl == parsed.canonicalBoardUrl }
        if (board == null) {
            pendingUnregisteredDeepLink = ToshiakiUnregisteredThreadRequest(entry.threadUrl, parsed)
            closeDrawerForNavigation()
            return
        }
        val now = Clock.System.now().toEpochMilliseconds()
        openHistory(
            ClassicHistoryEntry(
                canonicalUrl = parsed.canonicalUrl,
                originalUrl = entry.threadUrl,
                boardKey = board.key,
                boardName = entry.boardName.orEmpty().ifBlank { board.name },
                threadNo = parsed.threadNo,
                title = entry.title.ifBlank { "No.${parsed.threadNo}" },
                thumbnailUrl = entry.thumbnailUrl,
                replyCount = entry.replyCount,
                contentUpdatedAtEpochMillis = entry.updatedAtEpochMillis.takeIf { it > 0L } ?: now
            )
        )
    }

    // One reader of the list while the drawer shows it: a reload drops an older read's answer, and the app's own results
    // follow the store (before, each refresh was a launch of its own and the last to end won).
    val patrolResults = rememberPatrolResults(externalWatcher, active = state.drawerPage == ClassicDrawerPage.WATCHER)
    fun refreshExternalWatcher() = patrolResults.reload()
    LaunchedEffect(patrolResults) {
        snapshotFlow { patrolResults.snapshot }.collect { externalWatcherSnapshot = it ?: ToshiakiExternalWatcherSnapshot() }
    }
    // What a delete said when it did not delete, as the store's other failures are told.
    LaunchedEffect(patrolResults.notice) { patrolResults.notice?.let { saveNotices.offerTimed(it) } }

    historyTools?.let { ToshiakiHistoryToolsHost(it, histories) }
    commonNg?.let { ToshiakiCommonNgSheetHost(it) }
    // While the common NG sheet is open, the sheet shows the failure itself (re-audit M15: on Android the notice popup
    // stayed under the sheet's window).
    commonNg?.failureNotice?.takeIf { commonNg.sheet == null }?.let { notice ->
        LaunchedEffect(notice) {
            saveNotices.offerTimed(notice)
            commonNg.failureNotice = null
        }
    }
    if (watcherManagerOpen) {
        ToshiakiWatcherManager(
            store = store, repository = repository,
            onDismiss = { watcherManagerOpen = false; refreshExternalWatcher() },
            onResultsChanged = { refreshExternalWatcher() },
            onOpenExternal = { externalWatcher.openManager() },
            onOpenHelp = {
                watcherManagerOpen = false
                dispatch(ClassicEvent.OpenHost(ClassicHost.Help(state.host)))
            }
        )
    }

    // Settings is a host-level screen, not a child of the navigation drawer.
    // Some entry points (notably the toolbar/settings path on older state
    // restores) can change the host without going through the drawer callback.
    // Close the modal drawer whenever Settings becomes the active host so it
    // cannot remain over the settings screen or intercept its back gesture.
    LaunchedEffect(state.host, state.drawerPage) {
        if (state.host is ClassicHost.Settings && state.drawerPage != null) {
            closeCompatDrawerSurface()
            dispatch(ClassicEvent.CloseDrawer)
        }
    }

    // A settings child page is an in-place navigation within one settings
    // session, so the root anchor survives that round trip. Once the entire
    // settings host is left, start a fresh session on the next entry instead
    // of restoring an old root offset (#39).
    LaunchedEffect(state.host) {
        val wasSettings = previousCompatHost is ClassicHost.Settings
        val isSettings = state.host is ClassicHost.Settings
        if (wasSettings && !isSettings) {
            settingsRootScrollPosition[0] = null
        }
        previousCompatHost = state.host
    }
    // Read while the next host composes (before this runs again), so the thread screen knows where it came back from.
    SideEffect { threadReturn.lastHost = state.host }

    fun openCanonicalThread(
        parsed: CanonicalThreadUrl,
        board: ClassicBoard,
        origin: ClassicThreadOrigin = ClassicThreadOrigin.DEEP_LINK,
        title: String? = null,
        keepMixReturn: Boolean = false,
        onEnded: ((ToshiakiOpenEnd) -> Unit)? = null
    ) {
        openToshiakiCanonicalThread(
            parsed = parsed,
            board = board,
            origin = origin,
            title = title,
            keepMixReturn = keepMixReturn,
            onEnded = onEnded,
            appDialogs = appDialogs,
            dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
            restoreOptimisticTab = { tabKey, previousTabs -> restoreOptimisticTab(tabKey, previousTabs) },
            scope = lastingWork,
            moves = appNavigation.moves,
            stateRef = StateRef({ state }, { state = it }),
            store = store,
        )
    }

    if (aimogeCalendarOpen) {
        com.valoser.futacha.shared.ui.aimoge.AimogeEventCalendarDialog(
            onOpenThread = { row ->
                val parsed = row.threadUrl?.let { com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(it) }
                val board = parsed?.let { thread -> boards.firstOrNull { it.canonicalUrl == thread.canonicalBoardUrl } }
                if (parsed == null || board == null) {
                    deepLinkError = "この板（/${row.slug}/）は登録されていません。板一覧から追加してください"
                } else {
                    aimogeCalendarOpen = false
                    state.tabs.firstOrNull { it.canonicalUrl == parsed.canonicalUrl }
                        ?.let { existing -> dispatch(ClassicEvent.OpenThread(existing.key, ClassicThreadOrigin.MAIN)) }
                        ?: openCanonicalThread(parsed, board, ClassicThreadOrigin.MAIN, title = row.title)
                }
            },
            onDismiss = { aimogeCalendarOpen = false }
        )
    }

    fun currentPlatformAiTab(): ClassicTab? = state.activeTabKey?.let { key ->
        state.tabs.firstOrNull { it.key == key }
    }

    // The pending command is set only once its tab is active (in place, or in
    // onEnded after OpenThread was dispatched): the cleanup effect above drops
    // a command recorded against the previous tab.
    fun deliverPlatformAiThreadCommand(command: FutachaAiCommand, action: FutachaAiAction) {
        toshiakiPlatformAiThreadUrlRejection(command)?.let { deepLinkError = it; return }
        val route = resolvePlatformAiThreadRoute(command, state, boards)
        val threadNo = when (route) {
            is ToshiakiPlatformAiThreadRoute.Active -> route.tab.threadNo
            is ToshiakiPlatformAiThreadRoute.Open -> route.thread.threadNo
            null -> {
                deepLinkError = if (platformAiCommandNamesThread(command)) "対象スレを特定できませんでした" else "先に対象スレを開いてください"
                return
            }
        }
        val forwarded = command.copy(action = action, parameters = command.parameters + ("threadId" to threadNo))
        when (route) {
            is ToshiakiPlatformAiThreadRoute.Active -> {
                if (state.host !is ClassicHost.ThreadWorkspace) {
                    dispatch(ClassicEvent.OpenThread(route.tab.key, ClassicThreadOrigin.DEEP_LINK))
                }
                threadAiSlot.forward(forwarded)
            }
            is ToshiakiPlatformAiThreadRoute.Open ->
                if (toshiakiPlatformAiNeedsBoardConsent(route.board, boards)) {
                    pendingUnregisteredDeepLink = ToshiakiUnregisteredThreadRequest(route.thread.canonicalUrl, route.thread, forwarded)
                } else {
                    openCanonicalThread(route.thread, route.board, onEnded = { if (it == ToshiakiOpenEnd.SHOWN) threadAiSlot.forward(forwarded) })
                }
        }
    }

    // Through the one part that tells every failure: the command arrives from an effect with no handler.
    fun runPlatformAiCommand(command: FutachaAiCommand, confirmedBy: com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest? = null) =
        com.valoser.futacha.shared.ui.runAiCommandTold<Unit>("ToshiakiAi", command, failed = { message -> deepLinkError = message }) {
        runToshiakiPlatformAiCommand(
            command = command,
            confirmedBy = confirmedBy,
            appLock = appLock,
            boardsRef = StateRef({ boards }, { boards = it }),
            catalogAiSlot = catalogAiSlot,
            compatibilityHistoryRefresh = compatibilityHistoryRefresh,
            appDialogs = appDialogs,
            deliverPlatformAiThreadCommand = { command, action -> deliverPlatformAiThreadCommand(command, action) },
            dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
            historiesRef = StateRef({ histories }, { histories = it }),
            historyAutoSavedThreadRepository = historyAutoSavedThreadRepository,
            importedHistoryRepository = importedHistoryRepository,
            storeWork = storeWork,
            mixOverlayIdRef = StateRef({ mixOverlayId }, { mixOverlayId = it }),
            openCanonicalThreadFn = { parsed, board, origin, title, keepMixReturn, onEnded -> openCanonicalThread(parsed, board, origin, title, keepMixReturn, onEnded) },
            platformAiHistoryRefresh = platformAiHistoryRefresh,
            preferencesRef = StateRef({ preferences }, { preferences = it }),
            savedThreadRepository = savedThreadRepository,
            stateRef = StateRef({ state }, { state = it }),
            stateStore = stateStore,
            store = store,
            appNavigation = appNavigation,
        )
        }

    // Waits (unconsumed) for the stored boards, history, tabs and settings: run
    // against the empty placeholders the command failed and was lost (C4-2).
    // Then the same "AIアプリ操作" setting as the modern mode applies (C4-4).
    suspend fun deliverPlatformAiCommand(command: FutachaAiCommand, arrivedAt: kotlin.time.TimeSource.Monotonic.ValueTimeMark) {
        snapshotFlow { boardsLoaded && historiesLoaded && workspaceLoaded && preferencesLoaded }.first { it }
        when (holdCompatPlatformAiCommand(arrivedAt, appLock)) {
            com.valoser.futacha.shared.ui.AiCommandHoldDecision.Run -> {
                postingInFlight?.awaitIdle()
                val enabled = com.valoser.futacha.shared.ui.readPersistedAiCommandEnabled(stateStore, fallback = false)
                val rejection = toshiakiPlatformAiDisabledRejection(command, enabled)
                if (rejection != null) deepLinkError = rejection else runPlatformAiCommand(command)
            }
            com.valoser.futacha.shared.ui.AiCommandHoldDecision.DropExpired -> Unit
            com.valoser.futacha.shared.ui.AiCommandHoldDecision.DropHeldByLock ->
                platformAiFeedback = com.valoser.futacha.shared.ui.buildAiCommandHeldByLockMessage(command)
        }
    }
    // Not keyed on the lock: a command arriving while locked stays unconsumed
    // and waits for the unlock, keeping its arrival time (C-1).
    val platformAiArrivals = remember { ToshiakiPlatformAiArrivalTracker() }
    LaunchedEffect(com.valoser.futacha.shared.ui.AiCommandEffectKey(platformAiCommand)) {
        val command = platformAiCommand ?: return@LaunchedEffect
        deliverPlatformAiCommand(command, platformAiArrivals.arrivalOf(command))
        onPlatformAiCommandConsumed(command)
    }
    // Android `futacha://ai` links (C4-4), consumed only after they were handled.
    val latestOnPlatformAiDeepLinkConsumed by rememberUpdatedState(onPlatformAiDeepLinkConsumed)
    LaunchedEffect(platformAiDeepLink) {
        val raw = platformAiDeepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val arrivedAt = kotlin.time.TimeSource.Monotonic.markNow()
        val command = parseFutachaAiDeepLink(raw, source = "platform")
        // L121: the watch's "スマホで開く" link is for ふたちゃ mode only; not run here whatever the AI setting.
        val watchRelayNotice = command?.watchRelayLinkNoticeOutsideFutacha()
        if (command == null) {
            appLock.awaitUnlocked()
            deepLinkError = "AI操作のURLを解釈できませんでした"
        } else if (watchRelayNotice != null) {
            appLock.awaitUnlocked()
            deepLinkError = watchRelayNotice
        } else {
            deliverPlatformAiCommand(command, arrivedAt)
        }
        latestOnPlatformAiDeepLinkConsumed(raw)
    }

    fun openSavedThread(saved: SavedThread) {
        openToshiakiSavedThread(
            saved = saved,
            boardsRef = StateRef({ boards }, { boards = it }),
            appDialogs = appDialogs,
            dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
            fileSystem = fileSystem,
            savedThreadRepository = savedThreadRepository,
            scope = lastingWork,
            moves = appNavigation.moves,
            stateRef = StateRef({ state }, { state = it }),
            store = store,
        )
    }

    /**
     * Opens an MHT file as a tab, the way a saved thread opens: its pictures are local copies, and the tab and
     * history entry are the same kind a saved thread makes.
     */
    fun openMhtThread(opened: com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened) {
        openToshiakiMhtThread(
            opened = opened,
            boardsRef = StateRef({ boards }, { boards = it }),
            appDialogs = appDialogs,
            dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
            scope = lastingWork,
            moves = appNavigation.moves,
            stateRef = StateRef({ state }, { state = it }),
            store = store,
        )
    }

    ToshiakiInitialThreadDeepLinkEffect(
        boardsRef = boardsRef,
        boardsLoadedRef = boardsLoadedRef,
        appDialogs = appDialogs,
        initialThreadDeepLink = initialThreadDeepLink,
        initialThreadDeepLinkPreapprovedBoardRegistration = initialThreadDeepLinkPreapprovedBoardRegistration,
        onThreadDeepLinkConsumed = onThreadDeepLinkConsumed,
        openCanonicalThreadFn = { parsed, board, origin, title, keepMixReturn, onEnded -> openCanonicalThread(parsed, board, origin, title, keepMixReturn, onEnded) },
        postingInFlight = postingInFlight,
    )

    val latestOnBoardDeepLinkConsumed by rememberUpdatedState(onBoardDeepLinkConsumed)
    LaunchedEffect(initialBoardDeepLink, boards, boardsLoaded) {
        val raw = initialBoardDeepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        // A link from outside: its board opens only while the person made no move since (ScreenMoves). Not asked as a
        // move itself: the effect starts again whenever the boards change, and must not stop the person's opens.
        val move = appNavigation.moves.sinceNow()
        postingInFlight?.awaitIdle()
        if (!boardsLoaded) return@LaunchedEffect
        val canonical = com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(raw)
        val board = canonical?.let { target ->
            boards.firstOrNull { it.canonicalUrl.equals(target, ignoreCase = true) }
        }
        if (board == null) {
            deepLinkError = "板URLを解釈できませんでした"
        } else {
            appNavigation.moves.showIfLatest(move) { latestDispatch(ClassicEvent.OpenCatalog(board.key)) }
        }
        latestOnBoardDeepLinkConsumed(raw)
    }

    // Material3's ModalNavigationDrawer installs an anchored drag recognizer on
    // the whole content surface.  That makes a catalog swipe start from the
    // second grid column on some devices, and it also competes with the thread
    // pager.  Keep the close gesture provided by Material while closed-state
    // opening is owned by this narrow legacy-compatible edge recognizer.
    val drawerEdgeWidthPx = with(LocalDensity.current) {
        // In landscape a display cutout can move to the physical left edge.
        // Compose lays the safe content out after that inset, so a physical
        // edge touch arrives with the inset already included in
        // PointerInputChange.position.x. Include it in the hit region or the
        // drawer silently rejects the first gesture on notched devices (#36).
        TOSHIAKI_DRAWER_EDGE_GESTURE_WIDTH_DP.dp.toPx() +
            maxOf(
                WindowInsets.statusBars.getLeft(this, LayoutDirection.Ltr),
                WindowInsets.displayCutout.getLeft(this, LayoutDirection.Ltr)
            )
    }
    val drawerEdgeWidthDp = with(LocalDensity.current) { drawerEdgeWidthPx.toDp() }
    val drawerSwipeTriggerPx = with(LocalDensity.current) {
        TOSHIAKI_DRAWER_SWIPE_TRIGGER_DP.dp.toPx()
    }
    val drawerPreviewWidthPx = with(LocalDensity.current) { 320.dp.toPx() }
    val drawerTouchSlopPx = LocalViewConfiguration.current.touchSlop
    // Settings is a separate host-level surface. It must not expose the
    // compatibility drawer's edge or modal drag recognizers (#43).
    // Nor the drawing screen: a stroke from the left edge opened the drawer, and leaving through it lost the drawing
    // without asking (L65).
    val drawerGesturesEnabled = state.host !is ClassicHost.Settings && state.host !is ClassicHost.PostDrawing
    val drawerOpeningGesturesEnabled = drawerGesturesEnabled &&
        (state.host !is ClassicHost.ThreadWorkspace || threadDrawerOpeningAllowed)
    var drawerPreviewOffsetPx by appNavigation.drawerPreviewOffsetPxState
    var drawerPreviewAnimationJob by appNavigation.drawerPreviewAnimationJobState
    val edgeDrawerPage = preferredDrawerPage()
    val latestEdgeDrawerPage = rememberUpdatedState(edgeDrawerPage)
    val latestDrawerGesturesEnabled = rememberUpdatedState(drawerGesturesEnabled)
    fun settleDrawerPreview(targetPx: Float, openAfter: Boolean = false) {
        drawerPreviewAnimationJob?.cancel()
        val startPx = drawerPreviewOffsetPx
        drawerPreviewAnimationJob = scope.launch {
            Animatable(startPx).animateTo(
                targetValue = targetPx,
                animationSpec = tween(TOSHIAKI_DRAWER_SWIPE_ANIMATION_MILLIS)
            ) { drawerPreviewOffsetPx = value }
            if (openAfter) {
                // Switch the real Material drawer only after the preview has
                // reached its final position. This keeps the visible motion
                // continuous instead of jumping from closed to fully open at
                // the trigger point.
                if (!latestDrawerGesturesEnabled.value) {
                    drawerPreviewOffsetPx = 0f
                    drawerPreviewAnimationJob = null
                    return@launch
                }
                com.valoser.futacha.shared.util.moveDrawerUnlessHeld { drawerState.snapTo(DrawerValue.Open) }
                drawerPreviewOffsetPx = 0f
                latestDispatch(
                    ClassicEvent.OpenDrawer(latestEdgeDrawerPage.value)
                )
            }
            drawerPreviewAnimationJob = null
        }
    }
    // The drawer's gesture outlives a composition: it settles through the newest function.
    val latestSettleDrawerPreview by androidx.compose.runtime.rememberUpdatedState { targetPx: Float, openAfter: Boolean -> settleDrawerPreview(targetPx, openAfter) }
    val edgeDrawerModifier = remember(drawerEdgeWidthPx, drawerOpeningGesturesEnabled, appNavigation, drawerPreviewWidthPx, drawerState, drawerSwipeTriggerPx, drawerTouchSlopPx) {
        toshiakiEdgeDrawerModifier(
            drawerEdgeWidthPx = drawerEdgeWidthPx,
            drawerOpeningGesturesEnabled = drawerOpeningGesturesEnabled,
            appNavigation = appNavigation,
            drawerPreviewWidthPx = drawerPreviewWidthPx,
            drawerState = drawerState,
            drawerSwipeTriggerPx = drawerSwipeTriggerPx,
            drawerTouchSlopPx = drawerTouchSlopPx,
            latestSettleDrawerPreview = { targetPx, openAfter -> latestSettleDrawerPreview(targetPx, openAfter) },
        )
    }

    LaunchedEffect(drawerOpeningGesturesEnabled) {
        if (!drawerOpeningGesturesEnabled) {
            drawerPreviewAnimationJob?.cancel()
            drawerPreviewOffsetPx = 0f
        }
    }
    // Also re-run when the drawer itself moves: a preview that settles open after the host became the drawing
    // screen left the drawer open there with nothing able to close it.
    LaunchedEffect(drawerGesturesEnabled, drawerState.targetValue, drawerState.currentValue) {
        if (!drawerGesturesEnabled) {
            drawerPreviewAnimationJob?.cancel()
            drawerPreviewOffsetPx = 0f
            closeCompatDrawerSurface()
            if (state.drawerPage != null) {
                dispatch(ClassicEvent.CloseDrawer)
            }
        }
    }

    @Composable
    fun renderCompatibilityDrawer(pageOverride: ClassicDrawerPage? = null) {
        ToshiakiAppDrawer(
            pageOverride = pageOverride,
            checkAllTabsFn = { checkAllTabs(it) },
            closeDrawerForNavigation = { closeDrawerForNavigation() },
            deleteCompatHistoryRows = { deleteCompatHistoryRows(it) },
            dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
            patrolResults = patrolResults,
            appDialogs = appDialogs,
            historiesRef = StateRef({ histories }, { histories = it }),
            historyAutoSavedThreadRepository = historyAutoSavedThreadRepository,
            historyTools = historyTools,
            importedHistoryRepository = importedHistoryRepository,
            storeWork = storeWork,
            openExternalWatcherEntryFn = { openExternalWatcherEntry(it) },
            openHistoryFn = { openHistory(it) },
            preferencesRef = StateRef({ preferences }, { preferences = it }),
            preferredDrawerPage = { preferredDrawerPage() },
            refreshExternalWatcherFn = { refreshExternalWatcher() },
            repository = repository,
            scope = scope,
            moves = appNavigation.moves,
            stateRef = StateRef({ state }, { state = it }),
            stateStore = stateStore,
            store = store,
        )
    }

    // Do not apply the default compatibility palette while the persisted
    // palette is still loading. In particular, a saved black/futaba theme
    // must never receive a teal/gray intermediate frame on Android 11 (#53).
    if (!preferencesLoaded) return

    ToshiakiAppFrame(
        appDialogs = appDialogs,
        apngMarkerCache = apngMarkerCache,
        appVersion = appVersion,
        archiveSearchHistory = archiveSearchHistory,
        boardPins = boardPins,
        boardsRef = StateRef({ boards }, { boards = it }),
        boardsLoadedRef = StateRef({ boardsLoaded }, { boardsLoaded = it }),
        catalogAiSlot = catalogAiSlot,
        appNavigation = appNavigation,
        catalogImageLoader = catalogImageLoader,
        catalogSelectorOpenRef = StateRef({ catalogSelectorOpen }, { catalogSelectorOpen = it }),
        catalogStateHolder = catalogStateHolder,
        checkAllTabsFn = { checkAllTabs(it) },
        closeDrawerForNavigation = { closeDrawerForNavigation() },
        commonNg = commonNg,
        confirmMixMembers = confirmMixMembers,
        cookieRepository = cookieRepository,
        customFontFamily = customFontFamily,
        dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
        drawerEdgeWidthDp = drawerEdgeWidthDp,
        drawerGesturesEnabled = drawerGesturesEnabled,
        drawerOpeningGesturesEnabled = drawerOpeningGesturesEnabled,
        drawerPreviewWidthPx = drawerPreviewWidthPx,
        drawerState = drawerState,
        edgeDrawerModifier = edgeDrawerModifier,
        edgeDrawerPage = edgeDrawerPage,
        fileSystem = fileSystem,
        historiesRef = StateRef({ histories }, { histories = it }),
        httpClient = httpClient,
        isAppUnlocked = isAppUnlocked,
        latestThreadScrollAnchors = latestThreadScrollAnchors,
        storeWork = storeWork,
        mediaReturnState = mediaReturnState,
        mixOverlayIdRef = StateRef({ mixOverlayId }, { mixOverlayId = it }),
        mixStateHolder = mixStateHolder,
        ngRulesRef = StateRef({ ngRules }, { ngRules = it }),
        onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
        onArchiveReportEnqueued = onArchiveReportEnqueued,
        onThreadDeepLinkConsumed = onThreadDeepLinkConsumed,
        openCanonicalThreadFn = { parsed, board, origin, title, keepMixReturn, onEnded -> openCanonicalThread(parsed, board, origin, title, keepMixReturn, onEnded) },
        openMhtThreadFn = { openMhtThread(it) },
        openPreferredDrawerFn = { openPreferredDrawer() },
        openSavedThreadFn = { openSavedThread(it) },
        pageSaves = pageSaves,
        pendingPostRefreshTabs = pendingPostRefreshTabs,
        preferencesRef = StateRef({ preferences }, { preferences = it }),
        // Not memoized: it calls a local composable function, and a remembered lambda would keep calling the first
        // composition's one with the values it captured then (12-12: FtutterModeInstrumentedTest lost the window focus).
        renderCompatibilityDrawerFn = @DontMemoize { pageOverride -> renderCompatibilityDrawer(pageOverride) },
        repository = repository,
        restoreOptimisticTab = { tabKey, previousTabs -> restoreOptimisticTab(tabKey, previousTabs) },
        runPlatformAiCommandFn = { command, confirmedBy -> runPlatformAiCommand(command, confirmedBy) },
        saveNotices = saveNotices,
        savedThreadRepository = savedThreadRepository,
        scope = scope,
        settingsRootScrollPosition = settingsRootScrollPosition,
        settleDrawerPreviewFn = { targetPx, openAfter -> settleDrawerPreview(targetPx, openAfter) },
        stateRef = StateRef({ state }, { state = it }),
        stateStore = stateStore,
        store = store,
        threadAiSlot = threadAiSlot,
        threadReturn = threadReturn,
        threadSelectorOpenRef = StateRef({ threadSelectorOpen }, { threadSelectorOpen = it }),
        threadStateHolder = threadStateHolder,
        toolbarItemsBySurface = toolbarItemsBySurface,
        toolbarLoadRef = StateRef({ toolbarLoad }, { toolbarLoad = it }),
        toolbarLoadInProgressRef = StateRef({ toolbarLoadInProgress }, { toolbarLoadInProgress = it }),
        toolbarLoadingStyle = toolbarLoadingStyle,
        updateCheckEnabledRef = StateRef({ updateCheckEnabled }),
    )
}

/**
 * Thread tab keys whose saveable state may be dropped: keys seen before that
 * are neither open nor awaiting Undo in the pending close batch.
 */
/** The order (and the created-thread count) a "閲覧スレを先頭へ" placement was made under (L37). */
internal fun toshiakiViewedFirstTag(sort: ClassicCatalogSort, extraMode: ToshiakiCatalogExtraMode?, createdThreadToken: Long): String =
    "${sort.name}/${extraMode?.storedValue.orEmpty()}/$createdThreadToken"

internal fun toshiakiStaleThreadStateKeys(
    known: Set<String>,
    open: Set<String>,
    pendingClose: Set<String>
): Set<String> = known.filterTo(mutableSetOf()) { it !in open && it !in pendingClose }

private fun remainingCompatDeadlineMillis(deadlineMillis: Long, nowMillis: Long): Long {
    if (deadlineMillis <= nowMillis) return 0L
    val remaining = deadlineMillis - nowMillis
    return if (remaining < 0L) Long.MAX_VALUE else remaining
}

internal class ToshiakiSeenReferences {
    var tabKeys: Set<String> = emptySet()
    var boardKeys: Set<String> = emptySet()
    /** References seen to go whose marks are not removed yet: kept until the store answers, tried again after a failure. */
    var droppedTabKeys: Set<String> = emptySet()
    var droppedBoardKeys: Set<String> = emptySet()
}
