@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.state.orSettingNotSaved
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import coil3.ImageLoader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.classic.prependCompatTab
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.util.platformSystemGestureExclusion
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import kotlin.math.roundToInt
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.material3.DrawerState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import kotlinx.coroutines.CoroutineScope
@Composable
internal fun ToshiakiAppFrame(
    appDialogs: ToshiakiAppDialogState,
    apngMarkerCache: ToshiakiApngMarkerCache,
    appVersion: String,
    archiveSearchHistory: List<String>,
    boardPins: ToshiakiBoardPins?,
    boardsRef: StateRef<List<ClassicBoard>>,
    boardsLoadedRef: StateRef<Boolean>,
    catalogAiSlot: ToshiakiAiScreenCommandSlot,
    appNavigation: ToshiakiAppNavigationState,
    catalogImageLoader: ImageLoader,
    catalogSelectorOpenRef: StateRef<Boolean>,
    catalogStateHolder: SaveableStateHolder,
    checkAllTabsFn: (BoardRepository) -> Unit,
    closeDrawerForNavigation: () -> Unit,
    commonNg: ToshiakiCommonNg?,
    confirmMixMembers: suspend (List<String>) -> Boolean,
    cookieRepository: CookieRepository?,
    customFontFamily: FontFamily?,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    drawerEdgeWidthDp: Dp,
    drawerGesturesEnabled: Boolean,
    drawerOpeningGesturesEnabled: Boolean,
    drawerPreviewWidthPx: Float,
    drawerState: DrawerState,
    edgeDrawerModifier: Modifier,
    edgeDrawerPage: ClassicDrawerPage,
    fileSystem: FileSystem?,
    historiesRef: StateRef<List<ClassicHistoryEntry>>,
    httpClient: FutachaHttp?,
    isAppUnlocked: Boolean,
    latestThreadScrollAnchors: MutableMap<String, ScrollAnchor>,
    storeWork: ToshiakiStoreWork,
    mediaReturnState: ToshiakiMediaReturnState,
    mixOverlayIdRef: StateRef<String?>,
    mixStateHolder: SaveableStateHolder,
    ngRulesRef: StateRef<List<ClassicNgRule>>,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    onArchiveReportEnqueued: (Int) -> Unit,
    onThreadDeepLinkConsumed: (String) -> Unit,
    openCanonicalThreadFn: (CanonicalThreadUrl, ClassicBoard, ClassicThreadOrigin, String?, Boolean, ((ToshiakiOpenEnd) -> Unit)?) -> Unit,
    openMhtThreadFn: (com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened) -> Unit,
    openPreferredDrawerFn: () -> Unit,
    openSavedThreadFn: (SavedThread) -> Unit,
    pageSaves: ToshiakiPageSaves,
    pendingPostRefreshTabs: MutableSet<String>,
    preferencesRef: StateRef<Map<String, String>>,
    renderCompatibilityDrawerFn: @Composable (ClassicDrawerPage?) -> Unit,
    repository: BoardRepository?,
    restoreOptimisticTab: (String, List<ClassicTab>) -> Unit,
    runPlatformAiCommandFn: (FutachaAiCommand, com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest?) -> Unit,
    saveNotices: ToshiakiSaveNotices,
    savedThreadRepository: SavedThreadRepository?,
    scope: CoroutineScope,
    settingsRootScrollPosition: Array<Pair<Int, Int>?>,
    settleDrawerPreviewFn: (Float, Boolean) -> Unit,
    stateRef: StateRef<ClassicWorkspaceState>,
    stateStore: AppStateStore?,
    store: ClassicStore,
    threadAiSlot: ToshiakiAiScreenCommandSlot,
    threadReturn: ToshiakiThreadReturnTracker,
    threadSelectorOpenRef: StateRef<Boolean>,
    threadStateHolder: SaveableStateHolder,
    toolbarItemsBySurface: Map<ClassicToolbarSurface, List<ClassicToolbarItem>>,
    toolbarLoadRef: StateRef<ToshiakiToolbarLoadResult>,
    toolbarLoadInProgressRef: StateRef<Boolean>,
    toolbarLoadingStyle: String,
    updateCheckEnabledRef: StateRef<Boolean>,
) {
    var aimogeCalendarOpen by appDialogs.aimogeCalendarOpenState
    var boardUpdateDialogOpen by appDialogs.boardUpdateDialogOpenState
    var boardUpdateNotice by appDialogs.boardUpdateNoticeState
    var boards by boardsRef
    var boardsLoaded by boardsLoadedRef
    var catalogSelectorOpen by catalogSelectorOpenRef
    var closeToastVisible by appDialogs.closeToastVisibleState
    var deepLinkError by appDialogs.deepLinkErrorState
    var drawerPreviewOffsetPx by appNavigation.drawerPreviewOffsetPxState
    var histories by historiesRef
    var mixOverlayId by mixOverlayIdRef
    var ngRules by ngRulesRef
    var pendingPlatformAiConfirmation by appDialogs.pendingPlatformAiConfirmationState
    var pendingUnregisteredDeepLink by appDialogs.pendingUnregisteredDeepLinkState
    var platformAiFeedback by appDialogs.platformAiFeedbackState
    var preferences by preferencesRef
    var state by stateRef
    var threadSelectorOpen by threadSelectorOpenRef
    var toolbarLoad by toolbarLoadRef
    var toolbarLoadInProgress by toolbarLoadInProgressRef
    var toolbarRefreshToken by appNavigation.toolbarRefreshTokenState
    val updateCheckEnabled by updateCheckEnabledRef
    var watcherManagerOpen by appDialogs.watcherManagerOpenState
    fun checkAllTabs(activeRepository: BoardRepository) = checkAllTabsFn(activeRepository)
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    fun openCanonicalThread(parsed: CanonicalThreadUrl, board: ClassicBoard, origin: ClassicThreadOrigin = ClassicThreadOrigin.DEEP_LINK, title: String? = null, keepMixReturn: Boolean = false, onEnded: ((ToshiakiOpenEnd) -> Unit)? = null) = openCanonicalThreadFn(parsed, board, origin, title, keepMixReturn, onEnded)
    fun openMhtThread(opened: com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened) = openMhtThreadFn(opened)
    fun openPreferredDrawer() = openPreferredDrawerFn()
    fun openSavedThread(saved: SavedThread) = openSavedThreadFn(saved)
    @Composable fun renderCompatibilityDrawer(pageOverride: ClassicDrawerPage? = null) = renderCompatibilityDrawerFn(pageOverride)
    fun runPlatformAiCommand(command: FutachaAiCommand, confirmedBy: com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest? = null) = runPlatformAiCommandFn(command, confirmedBy)
    fun settleDrawerPreview(targetPx: Float, openAfter: Boolean = false) = settleDrawerPreviewFn(targetPx, openAfter)
    ToshiakiProfileTheme(
        theme = preferences.classicPreferenceValue("design", "designTheme", "カラーテーマ"),
        textColor = preferences.classicPreferenceValue("design", "designTextColor", "文字色"),
        navigationBarBackground = preferences.classicPreferenceValue(
            "design",
            "designNavigationBar",
            "ナビゲーションバー背景色"
        ) == "ON",
        customFontFamily = customFontFamily
    ) {
    com.valoser.futacha.shared.ui.SettingsRecoveryNoticeDialog()
    // The shared NG / watch word lists of AppState: one that cannot be read is offered 「初期化する」 (L87).
    if (com.valoser.futacha.shared.state.SettingsRecoveryNotices.notice.collectAsStateWithLifecycle().value == null) {
        com.valoser.futacha.shared.ui.UnreadableWordListsDialog(stateStore)
    }
    if (!boardsLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LocalCompatibilityPalette.current.background)
                .testTag("compat-startup-loading"),
            contentAlignment = Alignment.Center
        ) {
            ToshiakiLoadingIndicator(
                style = toolbarLoadingStyle,
                modifier = Modifier,
                size = 50.dp
            )
        }
        return@ToshiakiProfileTheme
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(edgeDrawerModifier)
    ) {
    ModalNavigationDrawer(
        modifier = Modifier.fillMaxSize(),
        drawerState = drawerState,
        // Keep Material's close gesture and scrim dismissal while the drawer
        // is open. When closed, its whole-surface opener is disabled so only
        // the edge recognizer above can start the drawer.
        gesturesEnabled = drawerGesturesEnabled &&
            (drawerState.isOpen || drawerState.targetValue == DrawerValue.Open),
        // A barely visible color keeps Material's dismissible Scrim in the
        // hit-test tree; fully transparent is treated as absent on Android.
        scrimColor = Color.Black.copy(alpha = 0.001f),
        drawerContent = {
            val drawerVisible = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open ||
                drawerState.isAnimationRunning
            CompositionLocalProvider(LocalCompatDrawerVisible provides drawerVisible) { renderCompatibilityDrawer() }
        }
    ) {
        val activeToolbarSurface = when (state.host) {
            is ClassicHost.Catalog -> ClassicToolbarSurface.CATALOG
            is ClassicHost.ThreadWorkspace -> ClassicToolbarSurface.THREAD
            else -> null
        }
        fun openMixEntryAsTab(entry: com.valoser.futacha.shared.mix.MixEntry) {
            val item = entry.item
            val parsed = canonicalizeSiteThreadUrlAsLegacy(item.threadUrl) ?: return
            val board = boards.firstOrNull { it.key == entry.board.id } ?: return
            val now = Clock.System.now().toEpochMilliseconds()
            val previousTabs = state.tabs
            val durable = buildCompatMixTab(entry, board, previousTabs.firstOrNull { it.key == compatTabKey(parsed.canonicalUrl) }, now,
                histories.firstOrNull { it.canonicalUrl == parsed.canonicalUrl }) ?: return
            state = state.copy(tabs = previousTabs.prependCompatTab(durable))
            // The tab is stored whatever comes next; it opens only while no later move was made (ScreenMoves).
            val move = appNavigation.moves.ask()
            scope.launch {
                try {
                    val opened = storeWork.scope.async { persistCompatMixTab(store, entry, board, now) { appNavigation.moves.isLatest(move) } }.await() ?: return@launch
                    appNavigation.moves.showIfLatest(move) {
                        dispatch(ClassicEvent.OpenThread(opened.key, ClassicThreadOrigin.MAIN), keepMixReturn = true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    restoreOptimisticTab(durable.key, previousTabs)
                    deepLinkError = "スレッドを開けませんでした: ${failure.message.orEmpty()}"
                }
            }
        }
        ToshiakiToolbarRecoveryFrame(
            showError = activeToolbarSurface != null && activeToolbarSurface in toolbarLoad.failedSurfaces,
            retrying = toolbarLoadInProgress,
            onRetry = { toolbarRefreshToken += 1L }
        ) {
        when (val host = state.host) {
            ClassicHost.Main -> if (com.valoser.futacha.shared.site.MixAvailability.enabled && mixOverlayId != null && repository != null) ToshiakiMixHost(
                mixId = mixOverlayId!!,
                stateStore = stateStore,
                preferences = preferences,
                store = store,
                repository = repository,
                boards = boards,
                onExit = { mixOverlayId = null },
                    onSwitch = { mixOverlayId = it },
                    stateHolder = mixStateHolder,
                    fileSystem = fileSystem,
                onOpen = { entry -> openMixEntryAsTab(entry) },
                httpClient = httpClient
            ) else ToshiakiMainScreen(
                onOpenMix = if (com.valoser.futacha.shared.site.MixAvailability.enabled && repository != null && com.valoser.futacha.shared.ui.board.mix.mixOfferable(boards.map { it.originalUrl }, preferences[com.valoser.futacha.shared.mix.MIX_DEFINITIONS_KEY])) {
                    {
                        scope.launch {
                            mixOverlayId = toshiakiFirstMixId(store, boards, Clock.System.now().toEpochMilliseconds(), confirmMixMembers).idOrReport { deepLinkError = it }
                        }
                    }
                } else null,
                boardsFromBottom = com.valoser.futacha.shared.ui.board.boards.boardsFromBottom(preferences),
                pinnedBoardKeys = boardPins?.pinnedKeys.orEmpty(),
                onBoardPinToggle = boardPins?.toggle,
                boards = boards,
                isDrawerOpen = drawerState.currentValue == DrawerValue.Open,
                onOpenDrawer = { openPreferredDrawer() },
                onCloseDrawer = { dispatch(ClassicEvent.CloseDrawer) },
                onOpenSettings = {
                    closeDrawerForNavigation()
                    dispatch(ClassicEvent.OpenHost(ClassicHost.Settings(origin = ClassicHost.Main)))
                },
                onOpenHelp = { dispatch(ClassicEvent.OpenHost(ClassicHost.Help(ClassicHost.Main))) },
                onOpenSavedThreads = {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.SavedThreads(ClassicHost.Main)))
                },
                onUpdateBoards = { boardUpdateDialogOpen = true },
                onBoardSelected = { board -> dispatch(ClassicEvent.OpenCatalog(board.key)) },
                onBoardsUpsert = { boards, afterStored -> storeWork.launchTold("board save") { boards.forEach { store.upsertBoard(it) }; afterStored() } },
                onBoardsDelete = { boards, afterStored -> storeWork.launchTold("board deletion") { boards.forEach { store.deleteBoard(it.key) }; afterStored() } },
                onBoardsReordered = { ordered ->
                    storeWork.launchTold("board reorder") { store.reorderBoards(ordered.map { it.key }) }
                }
            )
            is ClassicHost.Catalog -> {
                ToshiakiCatalogHost(
                    archiveSearchHistory = archiveSearchHistory,
                    boardsRef = StateRef({ boards }, { boards = it }),
                    catalogAiSlot = catalogAiSlot,
                    appNavigation = appNavigation,
                    catalogImageLoader = catalogImageLoader,
                    catalogSelectorOpenRef = StateRef({ catalogSelectorOpen }, { catalogSelectorOpen = it }),
                    catalogStateHolder = catalogStateHolder,
                    checkAllTabsFn = { checkAllTabs(it) },
                    closeDrawerForNavigation = closeDrawerForNavigation,
                    commonNg = commonNg,
                    appDialogs = appDialogs,
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    drawerState = drawerState,
                    historiesRef = StateRef({ histories }, { histories = it }),
                    host = host,
                    httpClient = httpClient,
                    isAppUnlocked = isAppUnlocked,
                    ngRulesRef = StateRef({ ngRules }, { ngRules = it }),
                    openPreferredDrawerFn = { openPreferredDrawer() },
                    preferencesRef = StateRef({ preferences }, { preferences = it }),
                    repository = repository,
                    restoreOptimisticTab = restoreOptimisticTab,
                    scope = scope,
                    stateRef = StateRef({ state }, { state = it }),
                    stateStore = stateStore,
                    store = store,
                    toolbarItemsBySurface = toolbarItemsBySurface,
                    toolbarLoadingStyle = toolbarLoadingStyle,
                )
            }
            is ClassicHost.ThreadWorkspace -> {
                ToshiakiThreadHost(
                    archiveSearchHistory = archiveSearchHistory,
                    boardsRef = StateRef({ boards }, { boards = it }),
                    checkAllTabsFn = { checkAllTabs(it) },
                    closeDrawerForNavigation = closeDrawerForNavigation,
                    commonNg = commonNg,
                    cookieRepository = cookieRepository,
                    appDialogs = appDialogs,
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    appNavigation = appNavigation,
                    drawerState = drawerState,
                    fileSystem = fileSystem,
                    historiesRef = StateRef({ histories }, { histories = it }),
                    host = host,
                    httpClient = httpClient,
                    isAppUnlocked = isAppUnlocked,
                    latestThreadScrollAnchors = latestThreadScrollAnchors,
                    storeWork = storeWork,
                    ngRulesRef = StateRef({ ngRules }, { ngRules = it }),
                    onArchiveReportEnqueued = onArchiveReportEnqueued,
                    openCanonicalThreadFn = { parsed, board, origin, title, keepMixReturn, onEnded -> openCanonicalThread(parsed, board, origin, title, keepMixReturn, onEnded) },
                    openPreferredDrawerFn = { openPreferredDrawer() },
                    pageSaves = pageSaves,
                    pendingPostRefreshTabs = pendingPostRefreshTabs,
                    preferencesRef = StateRef({ preferences }, { preferences = it }),
                    repository = repository,
                    restoreOptimisticTab = restoreOptimisticTab,
                    saveNotices = saveNotices,
                    scope = scope,
                    settleDrawerPreviewFn = { targetPx, openAfter -> settleDrawerPreview(targetPx, openAfter) },
                    stateRef = StateRef({ state }, { state = it }),
                    stateStore = stateStore,
                    store = store,
                    threadAiSlot = threadAiSlot,
                    threadReturn = threadReturn,
                    threadSelectorOpenRef = StateRef({ threadSelectorOpen }, { threadSelectorOpen = it }),
                    threadStateHolder = threadStateHolder,
                    toolbarItemsBySurface = toolbarItemsBySurface,
                    toolbarLoadingStyle = toolbarLoadingStyle,
                )
            }
            is ClassicHost.Post -> {
                ToshiakiPostHost(
                    appVersion = appVersion,
                    boardsRef = StateRef({ boards }, { boards = it }),
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    fileSystem = fileSystem,
                    host = host,
                    httpClient = httpClient,
                    pendingPostRefreshTabs = pendingPostRefreshTabs,
                    preferencesRef = StateRef({ preferences }, { preferences = it }),
                    repository = repository,
                    saveNotices = saveNotices,
                    scope = scope,
                    stateRef = StateRef({ state }, { state = it }),
                    stateStore = stateStore,
                    store = store,
                    appNavigation = appNavigation,
                )
            }
            is ClassicHost.PostBuild -> {
                ToshiakiPostBuildHost(
                    appVersion = appVersion,
                    boardsRef = StateRef({ boards }, { boards = it }),
                    appNavigation = appNavigation,
                    appDialogs = appDialogs,
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    fileSystem = fileSystem,
                    host = host,
                    httpClient = httpClient,
                    preferencesRef = StateRef({ preferences }, { preferences = it }),
                    repository = repository,
                    restoreOptimisticTab = restoreOptimisticTab,
                    saveNotices = saveNotices,
                    scope = scope,
                    stateRef = StateRef({ state }, { state = it }),
                    stateStore = stateStore,
                    store = store,
                )
            }
            is ClassicHost.PostDrawing -> ToshiakiPostDrawingScreen(
                onSaved = { drawing ->
                    val localFileSystem = checkNotNull(fileSystem) { "ファイル保存機能を利用できません" }
                    val drawingLocation = parseCompatSaveLocation(
                        preferences.classicPreferenceValue("storage", "dummyDrawingDir", "手書きファイルの保存先")
                    )
                    val now = Clock.System.now().toEpochMilliseconds()
                    storeWork.scope.async { saveCompatDrawingToDraft(store, localFileSystem, host.origin, drawing, now) }.await()
                    dispatch(ClassicEvent.OpenHost(host.origin))
                    // The person's copy does not hold the attachment up (L39).
                    launchCompatDrawingCopy(storeWork.scope, localFileSystem, drawingLocation, drawing, now) {
                        saveNotices.offer("手書き画像のコピーを保存できませんでした（添付は保存しました）")
                    }
                    ToshiakiDrawingSaved.Attached // a draft that could not keep it threw above
                },
                onBack = { dispatch(ClassicEvent.OpenHost(host.origin)) },
                // A drawing lost with the app is offered back the next time (L69).
                recoveryFileSystem = fileSystem
            )
            is ClassicHost.Gallery -> {
                ToshiakiGalleryHost(
                    apngMarkerCache = apngMarkerCache,
                    closeDrawerForNavigation = closeDrawerForNavigation,
                    commonNg = commonNg,
                    cookieRepository = cookieRepository,
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    fileSystem = fileSystem,
                    host = host,
                    httpClient = httpClient,
                    mediaReturnState = mediaReturnState,
                    ngRulesRef = StateRef({ ngRules }, { ngRules = it }),
                    preferencesRef = StateRef({ preferences }, { preferences = it }),
                    saveNotices = saveNotices,
                    scope = scope,
                    stateRef = StateRef({ state }, { state = it }),
                    store = store,
                )
            }
            is ClassicHost.Viewer -> {
                ToshiakiViewerHost(
                    closeDrawerForNavigation = closeDrawerForNavigation,
                    commonNg = commonNg,
                    cookieRepository = cookieRepository,
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    fileSystem = fileSystem,
                    host = host,
                    httpClient = httpClient,
                    latestThreadScrollAnchors = latestThreadScrollAnchors,
                    storeWork = storeWork,
                    mediaReturnState = mediaReturnState,
                    ngRulesRef = StateRef({ ngRules }, { ngRules = it }),
                    preferencesRef = StateRef({ preferences }, { preferences = it }),
                    saveNotices = saveNotices,
                    scope = scope,
                    stateRef = StateRef({ state }, { state = it }),
                    store = store,
                    appNavigation = appNavigation,
                )
            }
            is ClassicHost.SavedThreads -> {
                ToshiakiSavedThreadsHost(
                    appDialogs = appDialogs,
                    dispatchFn = { requested, keepMixReturn -> dispatch(requested, keepMixReturn) },
                    fileSystem = fileSystem,
                    httpClient = httpClient,
                    openMhtThreadFn = { openMhtThread(it) },
                    openSavedThreadFn = { openSavedThread(it) },
                    savedThreadRepository = savedThreadRepository,
                )
            }
            is ClassicHost.ChangeLog -> ToshiakiChangeLogScreen(
                appVersion = appVersion,
                store = store,
                onOpenHelp = {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host)))
                },
                onBack = { dispatch(ClassicEvent.Back) }
            )
            is ClassicHost.License -> ToshiakiLicenseScreen(
                onBack = { dispatch(ClassicEvent.Back) }
            )
            is ClassicHost.Settings -> ToshiakiSettingsScreen(
                stateStore = stateStore,
                path = host.path,
                store = store,
                preferences = preferences,
                fileSystem = fileSystem,
                httpClient = httpClient,
                cookieRepository = cookieRepository,
                appVersion = appVersion,
                isUpdateCheckEnabled = updateCheckEnabled,
                onUpdateCheckChanged = { enabled ->
                    stateStore?.let { sharedStore ->
                        storeWork.launchTold("update setting", "設定を保存できませんでした") {
                            sharedStore.setUpdateCheckEnabled(enabled).orSettingNotSaved()
                        }
                    }
                },
                onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
                onOpenHelp = { dispatch(ClassicEvent.OpenHost(ClassicHost.Help(host))) },
                onOpenSavedThreads = {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.SavedThreads(host)))
                },
                onOpenChangeLog = {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.ChangeLog(host)))
                },
                onOpenLicense = {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.License(host)))
                },
                onNavigate = { path ->
                    if (path == "watcher") watcherManagerOpen = true
                    else dispatch(ClassicEvent.OpenHost(host.copy(path = path)))
                },
                onBack = { dispatch(ClassicEvent.Back) },
                initialScrollPosition = settingsRootScrollPosition[0].takeIf { host.path == "root" },
                onScrollPositionChanged = { position ->
                    if (host.path == "root") settingsRootScrollPosition[0] = position
                },
                // A restore, a font's copy or a cache clear goes on after the settings are left, and its result is
                // told at the bottom of the app (L58).
                lastingScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
                onLastingNotice = { saveNotices.offerTimed(it) },
                onOpenAimogeCalendar = { aimogeCalendarOpen = true }
            )
            is ClassicHost.Help -> ToshiakiHelpScreen(
                appVersion = appVersion,
                onOpenChangeLog = {
                    dispatch(ClassicEvent.OpenHost(ClassicHost.ChangeLog(host)))
                },
                onBack = { dispatch(ClassicEvent.Back) }
            )
            is ClassicHost.ToolbarEditor -> ToshiakiToolbarEditorScreen(
                surface = host.surface,
                store = store,
                onBack = {
                    toolbarRefreshToken += 1L
                    dispatch(ClassicEvent.Back)
                }
            )
        }
        if (boardUpdateDialogOpen) {
            ToshiakiBoardUpdateDialog(
                initialUrl = preferences[TOSHIAKI_BOARD_MENU_URL_KEY]
                    .orEmpty()
                    .let { saved ->
                        if (saved.contains("2chan")) TOSHIAKI_REFERENCE_BOARD_UPDATE_URL else saved
                    }
                    .ifBlank { TOSHIAKI_DEFAULT_BOARD_MENU_URL },
                onDismiss = { boardUpdateDialogOpen = false },
                onExecute = { input ->
                    boardUpdateDialogOpen = false
                    storeWork.launchTold("board menu update", "板一覧を更新できませんでした") {
                        store.savePreference(TOSHIAKI_BOARD_MENU_URL_KEY, input)
                        if (!isCompatBoardUpdateUrlAccepted(input)) {
                            boardUpdateNotice = "アドレスを確認して下さい"
                            // The reference positive button closes the first
                            // DialogFragment, shows the toast, then creates a
                            // new dialog retaining the invalid input.
                            yield()
                            boardUpdateDialogOpen = true
                            return@launchTold
                        }
                        store.savePreference(
                            TOSHIAKI_BOARD_MENU_URL_KEY,
                            TOSHIAKI_REFERENCE_BOARD_UPDATE_URL
                        )
                        boardUpdateNotice = "しばらくお待ち下さい"
                        val result = httpClient?.let { client ->
                            updateCompatBoardsFromMenu(client, store, boards)
                        } ?: Result.failure(IllegalStateException("通信エラー"))
                        boardUpdateNotice = result.fold(
                            onSuccess = { "更新しました" },
                            onFailure = ::toshiakiBoardMenuUpdateFailureNotice
                        )
                    }
                }
            )
        }
        }
        // The sheet position changes on every drag and animation frame. Read it
        // only in the layout/draw lambdas below; composition observes just
        // whether the scrim is shown, so the drawer content is not recomposed
        // per frame.
        val drawerVisibleWidthPx: () -> Float = {
            toshiakiDrawerVisibleWidthPx(
                previewOffsetPx = drawerPreviewOffsetPx,
                isClosed = drawerState.isClosed,
                isOpen = drawerState.isOpen,
                currentOffset = drawerState.currentOffset,
                widthPx = drawerPreviewWidthPx
            )
        }
        val drawerScrimShown by remember(drawerState, drawerPreviewWidthPx) {
            derivedStateOf { drawerVisibleWidthPx() > 0f }
        }
        if (drawerScrimShown) {
            // Keep the action bar and drawer surface undimmed. The reference
            // reference app dims only the catalog area to the right of the visible
            // drawer, starting below the platform status-bar inset plus the
            // 56dp action-bar region. The old currentValue-only overlay
            // appeared/disappeared abruptly and left a bright strip while
            // closing.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .offset { IntOffset(drawerVisibleWidthPx().roundToInt(), 0) }
                    .statusBarsPadding()
                    .padding(top = 56.dp)
                    .navigationBarsPadding()
                    .clickable { dispatch(ClassicEvent.CloseDrawer) }
                    .drawBehind {
                        val fraction = (drawerVisibleWidthPx() / drawerPreviewWidthPx).coerceIn(0f, 1f)
                        drawRect(Color.Black.copy(alpha = toshiakiDrawerScrimAlpha(fraction)))
                    }
            )
        }
        // The theme paints native system-bar bounds outside this drawer tree;
        // do not add the larger Compose safe inset to the toolbar's background.
    }
    if (closeToastVisible) {
        state.pendingClose?.let { batch ->
            val density = LocalDensity.current
            val toastBottomInset = with(density) {
                40.dp.roundToPx() + WindowInsets.navigationBars.getBottom(this)
            }
            FutachaAppLockAwareWindow { Popup(
                alignment = Alignment.BottomCenter,
                // Keep the popup window itself above the bottom toolbar. The
                // old implementation put this value in Surface.padding(),
                // leaving a transparent hit-target over the toolbar and
                // making "スレを閉じる" appear disabled while the toast was
                // visible (#33).
                offset = IntOffset(0, -toastBottomInset),
                properties = PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                    clippingEnabled = false
                )
            ) {
                // Do not use Snackbar's adaptive action slot here. On older
                // Material3 versions it can move the action to the start when
                // the message is long, which makes the two strings overlap.
                Surface(
                    // TalkBack (owner 2026-12-09): read when it appears; the toast looks the same.
                    modifier = Modifier.width(320.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xFF323232),
                    contentColor = Color.White,
                    shadowElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            closedThreadUndoMessage(batch),
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 14.sp
                        )
                        TextButton(onClick = { dispatch(ClassicEvent.UndoClose) }) {
                            Text(
                                "元に戻す",
                                color = LocalCompatibilityPalette.current.closedThreadUndoAction,
                                maxLines = 1
                            )
                        }
                    }
                }
            } }
        }
    }
    boardUpdateNotice?.let { message ->
        FutachaAppLockAwareWindow { Popup(
            alignment = Alignment.BottomCenter,
            properties = PopupProperties(
                focusable = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            )
        ) {
            Surface(
                modifier = Modifier
                    .padding(bottom = 48.dp)
                    .navigationBarsPadding()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("compat-board-update-toast"),
                shape = RoundedCornerShape(4.dp),
                color = Color(0xFF323232),
                contentColor = Color.White,
                shadowElevation = 4.dp
            ) {
                Text(message, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            }
        } }
    }
    val drawerPreviewShown by remember(drawerState) {
        derivedStateOf { drawerPreviewOffsetPx > 0f && drawerState.isClosed }
    }
    if (drawerPreviewShown) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .testTag("compat-drawer-preview")
                    .zIndex(20f)
            ) {
            Box(
                modifier = Modifier
                    .width(320.dp)
                    .fillMaxHeight()
                    .testTag("compat-drawer-preview-sheet")
                    .graphicsLayer {
                        translationX = drawerPreviewOffsetPx - drawerPreviewWidthPx
                    }
            ) {
                renderCompatibilityDrawer(pageOverride = edgeDrawerPage)
            }
        }
    }
    // Android 11's edge-to-edge Back gesture owns the same physical strip as
    // the legacy drawer. Without an exclusion rect, a slow swipe can be
    // delivered to Back after the preview has already moved, navigating from
    // ThreadWorkspace to Catalog (#36). Reserve only the drawer's narrow start
    // region; the rest of the screen keeps normal Back.
    if (drawerOpeningGesturesEnabled || drawerState.isOpen) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                // Keep the exclusion rect exactly as wide as the edge
                // recognizer above, including a landscape cutout inset.
                // A narrower rect lets Android Back reclaim the final
                // inset pixels and recreates the partial-open navigation
                // seen on Android 11 (#36).
                .width(drawerEdgeWidthDp)
                .fillMaxHeight()
                .platformSystemGestureExclusion()
        )
    }
    }
    pendingUnregisteredDeepLink?.takeIf { isAppUnlocked }?.let { (raw, parsed, aiCommand) ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = {
                onThreadDeepLinkConsumed(raw)
                pendingUnregisteredDeepLink = null
            },
            title = { Text("未登録の板") },
            text = { Text("${parsed.canonicalBoardUrl} を板一覧へ追加してスレッドを開きますか？") },
            confirmButton = {
                TextButton(onClick = {
                    val board = ClassicBoard(
                        key = compatBoardKey(parsed.canonicalBoardUrl),
                        name = parsed.boardPath.substringAfterLast('/'),
                        canonicalUrl = parsed.canonicalBoardUrl,
                        originalUrl = parsed.canonicalBoardUrl,
                        sortOrder = boards.size
                    )
                    openCanonicalThread(parsed, board) { end ->
                        onThreadDeepLinkConsumed(raw)
                        // The command is for the thread shown: not after a failure (told) or once the person went on.
                        when (end) {
                            ToshiakiOpenEnd.SHOWN -> aiCommand?.let(threadAiSlot::forward)
                            ToshiakiOpenEnd.OVERTAKEN, ToshiakiOpenEnd.FAILED -> Unit
                        }
                    }
                    pendingUnregisteredDeepLink = null
                }) { Text("追加して開く") }
            },
            dismissButton = {
                TextButton(onClick = {
                    onThreadDeepLinkConsumed(raw)
                    pendingUnregisteredDeepLink = null
                }) { Text("キャンセル") }
            }
        ) }
    }
    pendingPlatformAiConfirmation?.takeIf { isAppUnlocked }?.let { request ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { pendingPlatformAiConfirmation = null },
            title = { Text(request.title) },
            text = { Text(request.message) },
            confirmButton = {
                TextButton(onClick = {
                    pendingPlatformAiConfirmation = null
                    runPlatformAiCommand(request.command, confirmedBy = request)
                }) { Text(request.confirmLabel) }
            },
            dismissButton = {
                TextButton(onClick = { pendingPlatformAiConfirmation = null }) { Text("キャンセル") }
            }
        ) }
    }
    saveNotices.current?.let { message ->
        val saveResult = saveNotices.currentSticky
        val token = saveNotices.currentToken
        val dismissNotice = { saveNotices.dismiss(token) }
        // Long notices (a file path, a reason) stay longer, and the time runs only while the app is unlocked
        // (re-audit M14/M15: every notice went after 4 seconds, also behind the lock screen). A tap still closes it.
        LaunchedEffect(token, isAppUnlocked, saveResult) {
            // Save paths and failures remain readable, including after returning
            // from the background or lock screen. Only the user dismisses them.
            if (saveResult || !isAppUnlocked) return@LaunchedEffect
            kotlinx.coroutines.delay(toshiakiAppNoticeMillis(message))
            saveNotices.dismiss(token)
        }
        FutachaAppLockAwareWindow { Popup(
            alignment = Alignment.BottomCenter,
            offset = IntOffset(0, -with(LocalDensity.current) { 96.dp.roundToPx() + WindowInsets.navigationBars.getBottom(this) }),
            properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false, clippingEnabled = false)
        ) {
            Surface(
                modifier = Modifier.width(320.dp).clickable(onClick = dismissNotice).semantics { liveRegion = LiveRegionMode.Polite }.testTag("compat-app-notice"),
                shape = RoundedCornerShape(4.dp),
                color = Color(0xFF323232),
                contentColor = Color.White,
                shadowElevation = 4.dp
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(message, modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 12.dp), fontSize = 14.sp)
                    if (saveResult) TextButton(onClick = dismissNotice) { Text("閉じる") }
                }
            }
        } }
    }
    deepLinkError?.takeIf { isAppUnlocked }?.let { message ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { deepLinkError = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { deepLinkError = null }) { Text("OK") } }
        ) }
    }
    platformAiFeedback?.takeIf { isAppUnlocked }?.let { message ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { platformAiFeedback = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { platformAiFeedback = null }) { Text("OK") } }
        ) }
    }
    // System navigation is painted by the theme without reserving extra layout
    // space here; each screen already keeps its controls above that boundary.
    }
}
