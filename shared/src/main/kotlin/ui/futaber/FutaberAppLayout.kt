package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.network.RowsOfBoard
import com.valoser.futacha.shared.util.SavedTextFiles
import com.valoser.futacha.shared.model.CatalogMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.found
import kotlinx.coroutines.flow.map
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtBox
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtEntry
import com.valoser.futacha.shared.ui.futaber.mht.futaberMhtCanPost
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateHistoryScrollUpdateRequest
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.isMockBoard
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.repository.SavedThreadRepository
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.SaveableStateHolder
import com.valoser.futacha.shared.ui.OffMainMemo
import com.valoser.futacha.shared.ui.PlainTextClipboard
import com.valoser.futacha.shared.ui.board.FutachaSharedFeatures
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.PreferredFileManager
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.classic.ClassicCatalogRuleIndex
import com.valoser.futacha.shared.ui.ftutter.FtutterNgMatcher

@Composable
internal fun FutaberMainLayout(
    addBoardAndOpen: (FutaberBoardAddRequest) -> Unit,
    aiScreens: FutaberAiScreens,
    appPanels: FutaberAppPanelState,
    appVersion: String,
    autoSavedThreadRepository: SavedThreadRepository?,
    boards: List<BoardSummary>,
    bulkAddBoards: (suspend () -> Result<Int>)?,
    catalogNgWordsRef: StateRef<List<String>>,
    catalogOpener: FutaberCatalogOpener,
    catalogPhashThreshold: Int,
    clearSavedBox: (List<FutaberMhtEntry>, List<SavedThread>) -> Unit,
    clipboardManager: PlainTextClipboard,
    closeTabsInBulk: ((List<FutaberTabKey>) -> List<FutaberTabKey>) -> Unit,
    confirmMixMembers: suspend (List<String>) -> Boolean,
    deleteHistory: (ThreadHistoryEntry) -> Unit,
    deleteKeyRef: StateRef<String>,
    deleteSaved: (SavedThread) -> Unit,
    displaySettings: FutaberDisplaySettings,
    displayStyle: FutaberCatalogDisplayStyle,
    drawerGestureEnabled: Boolean,
    drawerOpenRef: StateRef<Boolean>,
    editBoards: ((List<BoardSummary>) -> List<BoardSummary>) -> Unit,
    reorderBoards: (List<String>, () -> Unit) -> Unit,
    editDrafts: ((List<FutaberDraft>) -> List<FutaberDraft>) -> Unit,
    /** Clears the draft of a post that went, and ends its send's record once that is stored. */
    clearSentDraft: (FutaberPostTarget, com.valoser.futacha.shared.ui.picker.SentText) -> Unit,
    editFavorites: ((List<FutaberFavorite>) -> List<FutaberFavorite>) -> Unit,
    editFavoritesThen: ((List<FutaberFavorite>) -> List<FutaberFavorite>, () -> Unit) -> Unit,
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit,
    externalWatcher: FutaberExternalWatcher?,
    favoriteViews: List<FutaberFavoriteView>,
    favorites: List<FutaberFavorite>,
    history: List<ThreadHistoryEntry>,
    historyController: FutaberHistoryController,
    launchStore: (String, suspend () -> Unit) -> Unit,
    changeDeleteKey: (String) -> Unit,
    manageHistoryRowsMemo: OffMainMemo<List<Any?>, List<ThreadHistoryEntry>?>,
    managePanelOpenRef: StateRef<Boolean>,
    mediaServices: FutaberMediaServices?,
    mhtBox: FutaberMhtBox,
    mixIdRef: StateRef<String?>,
    mixStateHolder: SaveableStateHolder,
    mockRepository: BoardRepository,
    ngHeadersRef: StateRef<List<String>>,
    ngRules: List<ClassicNgRule>,
    ngWordsRef: StateRef<List<String>>,
    notify: (String) -> Unit,
    appSaved: FutaberAppSavedState,
    onArchiveReportEnqueued: ((Int) -> Unit)?,
    onRefreshHistory: (suspend () -> FutaberHistoryRefresh)?,
    openBoardCatalog: (BoardSummary) -> Unit,
    openInBrowser: (String) -> Unit,
    openPost: (FutaberPostTarget, String) -> Unit,
    openRef: (BoardSummary, FutaberThreadRef) -> Unit,
    openSaved: (SavedThread) -> Unit,
    openTab: (FutaberTabView) -> Unit,
    openThreadRef: StateRef<FutaberThreadRef?>,
    parityB7b: FutaberNgDetailState,
    pasteboardLink: FutaberPasteboardLink?,
    pickerPreferenceRef: StateRef<AttachmentPickerPreference>,
    postAttachment: FutaberAttachment,
    appPosting: FutaberAppPostState,
    postCleared: MutableState<FutaberClearedText?>,
    postCommentRef: StateRef<String>,
    postSettings: FutaberPostSettings,
    postSubjectRef: StateRef<String>,
    postTargetRef: StateRef<FutaberPostTarget?>,
    preferences: Map<String, String>,
    preferredFileManagerRef: StateRef<PreferredFileManager?>,
    quoteModeRef: StateRef<Boolean>,
    quoteTarget: FutaberPostTarget.Reply?,
    registerNgThread: (CatalogItem) -> Unit,
    repository: BoardRepository,
    restoreTab: () -> Unit,
    /** Leaves the write screen once its text is kept, then runs the given step (FutaberApp's leaveWriteScreen). */
    leaveWriteScreen: (then: () -> Unit) -> Unit,
    saveTabs: ((List<FutaberTabKey>) -> List<FutaberTabKey>) -> Unit,
    savedFileSystem: FileSystem?,
    savedRepository: SavedThreadRepository?,
    scope: CoroutineScope,
    screenOverlay: FutaberScreenOverlay,
    selectedBoardIdRef: StateRef<String?>,
    selfPostMapRef: StateRef<Map<String, List<String>>>,
    sendPost: suspend (FutaberPostTarget, FutaberPostInput) -> Result<String?>,
    settingsOpenRef: StateRef<Boolean>,
    sharedFeatures: FutachaSharedFeatures?,
    stateStore: AppStateStore,
    tabChecker: FutaberTabChecker,
    tabKeys: List<FutaberTabKey>,
    tabStrip: @Composable () -> Unit,
    tabViews: List<FutaberTabView>,
    threadBack: () -> Unit,
    threadRepository: BoardRepository,
    toggleTab: (FutaberTabKey) -> Unit,
    urlSchemeOpener: FutaberUrlSchemeOpener,
    viewedLastPostIds: MutableMap<FutaberTabKey?, Pair<Int, String>>,
    watchResultsRef: StateRef<List<ClassicWatchResult>>,
    watcher: ClassicWatcherRepository?,
    watcherOpenRef: StateRef<Boolean>,
    writePreference: (String, String) -> Unit,
    board: BoardSummary?,
    thread: FutaberThreadRef?,
    sortMode: CatalogMode,
    catalogNgIndex: ClassicCatalogRuleIndex?,
    catalogSharedNg: FtutterNgMatcher?,
    catalogPhashRules: List<ClassicNgRule>,
    catalogSearch: FutaberCatalogSearchState,
    catalogView: FutaberCatalogViewState,
    catalogExtras: FutaberCatalogExtras,
) {
    var aimogeCalendarOpen by appPanels.aimogeCalendarOpenState
    var catalogImageNg by appPanels.catalogImageNgState
    val catalogNgWords by catalogNgWordsRef
    var catalogRefreshSignal by appPanels.catalogRefreshSignalState
    var catalogReport by appPanels.catalogReportState
    var cookiesOpen by appPanels.cookiesOpenState
    val deleteKey by deleteKeyRef
    var drawerOpen by drawerOpenRef
    var managePanelOpen by managePanelOpenRef
    var manageStartCategory by appPanels.manageStartCategoryState
    var mixId by mixIdRef
    val ngHeaders by ngHeadersRef
    val ngWords by ngWordsRef
    var offlineView by appSaved.offlineViewState
    var openThread by openThreadRef
    val pickerPreference by pickerPreferenceRef
    var postCapabilities by appPosting.postCapabilitiesState
    var postComment by postCommentRef
    var postSubject by postSubjectRef
    var postTarget by postTargetRef
    val preferredFileManager by preferredFileManagerRef
    var quoteMode by quoteModeRef
    var restorableTabCount by appPanels.restorableTabCountState
    var savedBox by appSaved.savedBoxState
    var selectedBoardId by selectedBoardIdRef
    val selfPostMap by selfPostMapRef
    var settingsOpen by settingsOpenRef
    var tabSheet by appPanels.tabSheetState
    var threadRefreshSignal by appPanels.threadRefreshSignalState
    val watchResults by watchResultsRef
    var watcherOpen by watcherOpenRef
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val drawerWidth = maxWidth * FUTABER_DRAWER_WIDTH_FRACTION
        val drawerProgress by animateFloatAsState(
            targetValue = if (drawerOpen) 1f else 0f,
            animationSpec = tween(durationMillis = 200),
            label = "futaber-drawer"
        )
        val density = androidx.compose.ui.platform.LocalDensity.current
        val drawerWidthPx = with(density) { drawerWidth.toPx() }
        // The list sits at the start edge, so in a right-to-left layout the screen is pushed the other way.
        val drawerDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1

        // Only whether the drawer is drawn is read here; the slide itself is read where the screen is laid out, so the
        // animation does not compose the whole app on every frame (re-audit M22).
        val drawerDrawn by remember { androidx.compose.runtime.derivedStateOf { drawerProgress > 0f } }
        if (drawerDrawn) {
            FutaberBoardDrawer(
                boardsFromBottom = com.valoser.futacha.shared.ui.board.boards.boardsFromBottom(preferences),
                boards = boards,
                selectedBoardId = board?.id,
                modifier = Modifier.width(drawerWidth).fillMaxHeight(),
                onSelect = { selected ->
                    // A write screen left open would stay on top of another board's catalog: it is left first, once
                    // its text is kept (a draft that cannot be kept leaves it open and the board as it was).
                    leaveWriteScreen {
                        mixId = null
                        quoteMode = false
                        tabSheet = null
                        selectedBoardId = selected.id
                        openThread = null
                        offlineView = null
                        drawerOpen = false
                        writePreference(FutaberPreferenceKeys.LAST_BOARD_ID, selected.id)
                    }
                },
                onAddBoard = { name, url -> editBoards { futaberAddBoard(it, name, url) } },
                onDeleteBoard = { target ->
                    // Its favourites go once the stored list is without it (the prune in FutaberApp): taken off here too,
                    // they went also when the board itself could not be deleted.
                    editBoards { futaberDeleteBoard(it, target.id) }
                },
                onMoveBoard = { target, up -> editBoards { futaberMoveBoard(it, target.id, up) } },
                onRenameBoard = { target, name -> editBoards { futaberRenameBoard(it, target.id, name) } },
                onBulkAdd = bulkAddBoards,
                onTogglePin = if (displaySettings.boardPin) { target -> editBoards { futaberTogglePin(it, target.id) } } else null,
                overlay = screenOverlay,
                onReorderBoards = reorderBoards,
                onOpenAimogeCalendar = if (com.valoser.futacha.shared.ui.aimoge.aimogeEventCalendarAvailable(boards.map { it.url })) {
                    { drawerOpen = false; aimogeCalendarOpen = true }
                } else null,
                onOpenMix = if (com.valoser.futacha.shared.site.MixAvailability.enabled && mediaServices != null && com.valoser.futacha.shared.ui.board.mix.mixOfferable(boards.map { it.url }, preferences[com.valoser.futacha.shared.mix.MIX_DEFINITIONS_KEY])) {
                    {
                        drawerOpen = false
                        // The mix is made in the store whatever comes next; it is shown only while no later move was made.
                        val move = appSaved.moves.ask()
                        launchStore("open mix") {
                            val id = com.valoser.futacha.shared.ui.board.mix.firstMixIdOrCreate(
                                mediaServices.store, boards.map { it.url }, kotlin.time.Clock.System.now().toEpochMilliseconds(), confirmMixMembers
                            ).idOrReport(notify)
                            if (id != null) appSaved.moves.showIfLatest(move) {
                                catalogOpener.reset()
                                openThread = null
                                offlineView = null
                                managePanelOpen = false
                                mixId = id
                            }
                        }
                    }
                } else null
            )
        }
        Box(
            Modifier.fillMaxSize().offset { IntOffset(drawerDirection * (drawerWidthPx * drawerProgress).roundToInt(), 0) }
        ) {
            // Catalog ⇄ thread slide like iOS's push (App Store review 2026-11-16). The thread a screen shows comes from the
            // screen itself, so the thread sliding out on "back" keeps drawing its thread. One id for every thread (and one
            // for every catalog): going from a thread to another (a tab) keeps the screen as before, without a slide.
            // The screen keeps everything it draws (board, MIX, saved copy, thread): a thread sliding out after another board
            // was chosen must not read the new board and fetch its own thread number there (audit 2026-11-17 M2).
            val shownState = FutaberShownScreen(mixId, offlineView, board, thread,
                FutaberShownCatalog(sortMode, catalogNgIndex, catalogSharedNg, catalogPhashRules, catalogSearch, catalogView, catalogExtras))
            val transitionScreen = when {
                com.valoser.futacha.shared.site.MixAvailability.enabled && mixId != null && mediaServices != null ->
                    com.valoser.futacha.shared.ui.PushPopScreen("mix:$mixId", -1, shownState)
                offlineView != null -> com.valoser.futacha.shared.ui.PushPopScreen("offline:${offlineView?.ref?.threadId}", -1, shownState)
                board == null -> com.valoser.futacha.shared.ui.PushPopScreen("none", -1, shownState)
                thread != null -> com.valoser.futacha.shared.ui.PushPopScreen("thread", 1, shownState)
                else -> com.valoser.futacha.shared.ui.PushPopScreen("catalog", 0, shownState)
            }
            com.valoser.futacha.shared.ui.PushPopTransition(transitionScreen) { shown ->
            @Suppress("NAME_SHADOWING") val thread = shown.value.thread
            @Suppress("NAME_SHADOWING") val board = shown.value.board
            val shownCatalog = requireNotNull(shown.value.catalog)
            @Suppress("NAME_SHADOWING") val sortMode = shownCatalog.sortMode
            @Suppress("NAME_SHADOWING") val catalogNgIndex = shownCatalog.ngIndex
            @Suppress("NAME_SHADOWING") val catalogSharedNg = shownCatalog.sharedNg
            @Suppress("NAME_SHADOWING") val catalogPhashRules = shownCatalog.phashRules
            @Suppress("NAME_SHADOWING") val catalogSearch = shownCatalog.search
            @Suppress("NAME_SHADOWING") val catalogView = shownCatalog.view
            @Suppress("NAME_SHADOWING") val catalogExtras = shownCatalog.extras
            @Suppress("NAME_SHADOWING") val openKey = thread?.let { FutaberTabKey(it.boardId, it.threadId) }
            val shownMixId = shown.value.mixId
            val shownOffline = shown.value.offline
            when {
                com.valoser.futacha.shared.site.MixAvailability.enabled && shownMixId != null && mediaServices != null -> com.valoser.futacha.shared.ui.board.mix.MixScreenHost(
                    mixId = shownMixId,
                    store = mediaServices.store,
                    repository = repository,
                    boards = boards,
                    stateStore = stateStore,
                    httpClient = mediaServices.httpClient,
                    onExit = { mixId = null },
                    onSwitch = { mixId = it },
                    stateHolder = mixStateHolder,
                    fileSystem = mediaServices.fileSystem,
                    modePolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.FUTABER,
                    gridColumns = futaberMixGridColumns(displayStyle, displaySettings.catalogFine),
                    onUnavailable = notify,
                    onOpen = { entry ->
                        // Back from the thread lands on that board's catalog, not on the MIX (plan: Back closes the MIX).
                        mixId = null
                        openRef(entry.board, FutaberThreadRef(entry.board.id, entry.item.id, entry.item.title.orEmpty(), entry.item.thumbnailUrl.orEmpty(), entry.replyCountOrNull ?: 0))
                    }
                )
                shownOffline != null -> shownOffline.let { view ->
                    val viewRepository = if (view.board.isMockBoard()) mockRepository else repository
                    val offlineRepository = remember(view) {
                        FutaberOfflineRepository(viewRepository, view.ref.threadId, view.page)
                    }
                    FutaberThreadScreen(
                        board = view.board,
                        ref = view.ref,
                        repository = offlineRepository,
                        isTabbed = false,
                        onToggleTab = {},
                        onOpenManage = { managePanelOpen = !managePanelOpen },
                        onOpenPost = { quote ->
                            // A copy of a board that is not registered here has no board to write to.
                            if (!futaberMhtCanPost(view.board)) notify("この板は登録されていないため、書き込めません")
                            else openPost(FutaberPostTarget.Reply(view.board.id, view.ref.threadId, view.ref.title), quote)
                        },
                        refreshSignal = 0,
                        quoteMode = false,
                        onQuoteLine = {},
                        onOpenDrawer = { drawerOpen = true },
                        drawerGestureEnabled = drawerGestureEnabled,
                        ngWords = ngWords,
                        ngHeaders = ngHeaders,
                        ngRules = ngRules,
                        onChangeNgWords = { edit -> launchStore("save NG words") { stateStore.updateNgWords(edit).orThrow() } },
                        onChangeNgHeaders = { edit -> launchStore("save NG headers") { stateStore.updateNgHeaders(edit).orThrow() } },
                        // A saved copy is not a visit: nothing is written to the history or the reading position.
                        onPageLoaded = {},
                        onScrollSettled = { _, _, _, _ -> },
                        onBack = { if (drawerOpen) drawerOpen = false else offlineView = null },
                        mediaServices = mediaServices,
                        offlineNotice = "保存したコピーを表示中です。最新のスレッドとは異なる場合があります",
                        features = sharedFeatures,
                        tabStrip = tabStrip,
                        stateStore = stateStore,
                        ai = aiScreens.threadLink()
                    )
                }
                board == null -> FutaberNoBoards(
                    onAddBoard = { drawerOpen = true },
                    onOpenSettings = { settingsOpen = true }
                )
                thread != null -> FutaberThreadScreen(
                    initialKnownPostCount = thread.seenCount.takeIf { it > 0 },
                    initialKnownLastPostId = thread.seenLastPostId ?: findFutaberHistoryEntry(history, board, thread.threadId)
                        ?.lastViewedSnapshot?.takeIf { it.postCount == thread.seenCount }?.lastPostId,
                    board = board,
                    ref = thread,
                    repository = if (board.isMockBoard()) mockRepository else threadRepository,
                    deleteKey = deleteKey,
                    // The copy on the device every mode shows when the thread cannot be read, and keeps of one it read.
                    loadOfflineCopy = remember(autoSavedThreadRepository, savedFileSystem, mediaServices, board, thread.threadId) {
                        futaberDeviceCopyLoader(autoSavedThreadRepository, savedFileSystem, mediaServices?.store, board, thread.threadId)
                    },
                    onKeepCopy = mediaServices?.store?.takeUnless { board.isMockBoard() }?.let { store ->
                        { page ->
                            launchStore("keep the thread's copy") {
                                com.valoser.futacha.shared.ui.board.thread.keepDeviceThreadCopy(
                                    store, com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl(board, thread.threadId),
                                    board.name, thread.title, page
                                )
                            }
                        }
                    },
                    // Behind the writing screen (not quote mode, which shows the thread) and the settings the thread waits.
                    paused = (postTarget != null && quoteTarget == null) || settingsOpen,
                    // The board drawer and the manage panel cover the thread: the volume keys leave it alone (audit L17).
                    volumeKeysCovered = drawerOpen || managePanelOpen || tabSheet != null,
                    selfPostIds = remember(selfPostMap, board.id, thread.threadId) {
                        com.valoser.futacha.shared.ui.board.thread.buildSelfPostIdentifierSet(
                            com.valoser.futacha.shared.ui.board.thread.buildPersistedSelfPostIdentifiers(
                                selfPostMap,
                                com.valoser.futacha.shared.ui.board.thread.buildThreadScopedSelfPostKey(board.id, thread.threadId),
                                thread.threadId
                            )
                        )
                    },
                    isTabbed = openKey in tabKeys,
                    onToggleTab = { openKey?.let(toggleTab) },
                    isFavorite = openKey?.let { futaberIsFavorite(favorites, it) } == true,
                    onToggleFavorite = { afterSaved ->
                        val favorite = futaberFavoriteFor(board, thread, Clock.System.now().toEpochMilliseconds())
                        editFavoritesThen({ futaberToggleFavorite(it, favorite) }, afterSaved)
                    },
                    onOpenManage = { managePanelOpen = !managePanelOpen },
                    onOpenPost = { quote ->
                        openPost(FutaberPostTarget.Reply(board.id, thread.threadId, thread.title), quote)
                    },
                    refreshSignal = threadRefreshSignal,
                    quoteMode = quoteTarget != null,
                    onQuoteLine = { line -> postComment = futaberAppendQuote(postComment, ">$line") },
                    onOpenDrawer = { drawerOpen = true },
                    drawerGestureEnabled = drawerGestureEnabled,
                    ngWords = ngWords,
                    ngHeaders = ngHeaders,
                    ngRules = ngRules,
                    onChangeNgWords = { edit -> launchStore("save NG words") { stateStore.updateNgWords(edit).orThrow() } },
                    onChangeNgHeaders = { edit -> launchStore("save NG headers") { stateStore.updateNgHeaders(edit).orThrow() } },
                    onPageLoaded = { posts ->
                        viewedLastPostIds.clear()
                        posts.lastOrNull()?.id?.let { viewedLastPostIds[openKey] = posts.size to it }
                        launchStore("update history after load") {
                            stateStore.updateHistory { futaberHistoryAfterLoad(it, board.id, thread.threadId, posts) }
                        }
                    },
                    onConfirmedGone = {
                        launchStore("mark the thread fallen") {
                            stateStore.updateHistory { futaberHistoryMarkFallen(it, board.id, thread.threadId) }
                        }
                    },
                    onLivePageConfirmed = {
                        launchStore("mark the thread alive") {
                            val now = Clock.System.now().toEpochMilliseconds()
                            stateStore.updateHistory { futaberHistoryMarkAlive(it, board.id, thread.threadId, now) }
                        }
                        scope.launch {
                            futaberNoteViewedThread(mediaServices?.store, board, thread.threadId, onArchiveReportEnqueued)
                        }
                    },
                    onScrollSettled = { index, offset, postId, total ->
                        // How far this person has read is written only when the reading position settles (or the
                        // screen is left): this is the count the next visit marks new posts from.
                        // (A value that is already stored is not written again.)
                        editPreference(FutaberPreferenceKeys.SEEN) { stored ->
                            futaberSeenCountsAfterForBoard(stored, board, thread.threadId, total, viewedLastPostIds[openKey]?.takeIf { it.first == total }?.second)
                                ?.let { com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(it, com.valoser.futacha.shared.classic.FUTABER_SEEN_DISPOSABLE) }
                        }
                        launchStore("save reading position") {
                            stateStore.updateHistoryScrollPositionImmediately(
                                AppStateHistoryScrollUpdateRequest(
                                    threadId = thread.threadId,
                                    index = index,
                                    offset = offset,
                                    postId = postId,
                                    boardId = board.id,
                                    title = thread.title,
                                    titleImageUrl = thread.thumbnailUrl,
                                    boardName = board.name,
                                    boardUrl = futaberHistoryThreadUrl(board, thread.threadId),
                                    replyCount = total
                                )
                            )
                        }
                    },
                    onBack = threadBack,
                    mediaServices = mediaServices,
                    features = sharedFeatures,
                    // The volume keys' "タブのスレッドを切り替え": the neighbour in the tab strip's order.
                    onVolumeKeyThread = { forward ->
                        futaberAdjacentTab(tabViews.map { it.key }, openKey, forward)
                            ?.let { key -> tabViews.firstOrNull { it.key == key } }?.let(openTab)
                    },
                    onWritePreference = writePreference,
                    tabStrip = tabStrip,
                    onOpenCacheSearch = catalogExtras.openCacheSearch,
                    cacheSearchEnabled = catalogExtras.cacheSearchEnabled,
                    ngDetail = futaberNgDetailEntry(displaySettings.extNgDetail, sharedFeatures != null, board, thread.threadId) { parityB7b.ngDetail = it },
                    stateStore = stateStore,
                    ai = aiScreens.threadLink(),
                    onOpenNgSettings = { parityB7b.settingsAtNg = true; settingsOpen = true },
                    handoff = remember(openKey) { catalogOpener.take(openKey) },
                    // Made again only when what it is made from changes (re-audit M22: every composition, a keystroke on
                    // the write screen included, searched the whole history for the thread).
                    autoSave = remember(
                        displaySettings.extAutoSaveView, autoSavedThreadRepository, mediaServices, stateStore, history, board, thread.threadId
                    ) {
                        futaberAutoSaveLink(
                            displaySettings.extAutoSaveView, autoSavedThreadRepository, mediaServices, stateStore, history, board, thread.threadId
                        )
                    }
                )
                else -> FutaberCatalogScreen(
                    // V12: the rows of the threads in the shared history are grey.
                    readThreadIds = remember(history, board.id, board.url) { futaberReadThreadIds(history, board) },
                    viewedFirstEnabled = preferences[com.valoser.futacha.shared.ui.board.thread.viewedThreadFirstKey(board.url)] == "ON",
                    lastViewedThreadId = history.filter(RowsOfBoard(board)::has).maxByOrNull { it.lastVisitedEpochMillis }?.threadId,
                    onViewedFirstChange = { writePreference(com.valoser.futacha.shared.ui.board.thread.viewedThreadFirstKey(board.url), if (it) "ON" else "OFF") },
                    board = board,
                    repository = if (board.isMockBoard()) mockRepository else repository,
                    displayStyle = displayStyle,
                    sortMode = sortMode,
                    onDisplayStyleChange = { writePreference(FutaberPreferenceKeys.CATALOG_DISPLAY_STYLE, it.persistedValue) },
                    onSortChange = { mode ->
                        if (displaySettings.extSortByBoard) {
                            val boardIds = boards.map { it.id } + boards.map(::futaberStoredBoardId)
                            editPreference(FutaberPreferenceKeys.CATALOG_SORT_BY_BOARD) { stored ->
                                com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(
                                    futaberSortByBoardAfter(stored, board.id, mode, boardIds, futaberStoredBoardId(board)),
                                    com.valoser.futacha.shared.classic.FUTABER_SORT_BY_BOARD_DISPOSABLE,
                                )
                            }
                        } else writePreference(FutaberPreferenceKeys.CATALOG_SORT, mode.name)
                    },
                    onOpenDrawer = { drawerOpen = true },
                    // The swipes leave the catalog alone while the board list, the panel, the settings, the writing
                    // screen, a tab sheet or a dialog is on top (the same conditions as the thread's).
                    swipeEnabled = drawerGestureEnabled,
                    // As in the original, a swipe to the left goes back into the thread last read on this board.
                    onSwipeForward = {
                        history.filter(RowsOfBoard(board)::has).maxByOrNull { it.lastVisitedEpochMillis }
                            ?.let { entry -> futaberRefForHistory(entry, boards) }
                            ?.let { ref -> openRef(board, ref) }
                    },
                    onOpenSettings = { settingsOpen = true },
                    onOpenManage = { managePanelOpen = !managePanelOpen },
                    onCreateThread = { openPost(FutaberPostTarget.CreateThread(board.id), "") },
                    refreshSignal = catalogRefreshSignal,
                    catalogNgWords = catalogNgWords,
                    catalogSharedNg = catalogSharedNg,
                    catalogNgIndex = catalogNgIndex,
                    onOpenThread = { item -> openRef(board, item.toFutaberThreadRef(board.id)) },
                    opener = catalogOpener,
                    onOpenRow = { item ->
                        catalogOpener.open(scope, board.id, item.id, fetch = {
                            (if (board.isMockBoard()) mockRepository else threadRepository).getThreadContent(board.url, item.id)
                        }) { openRef(board, item.toFutaberThreadRef(board.id)) }
                    },
                    archiveHttpClient = mediaServices?.httpClient,
                    // M05: the original's items (履歴から削除 only for a thread in the history), then this app's own
                    // and the extension (futaberCatalogSheetExtras, for F-B2).
                    longPressActions = { item ->
                        val inHistory = findFutaberHistoryEntry(history, board, item.id)
                        futaberCatalogSheetActions(
                            inHistory = inHistory != null,
                            ngThreadEnabled = mediaServices != null && futaberNgScopeKey(board) != null,
                            // M13: the thread's address through the registered URL scheme action.
                            onUrlScheme = { urlSchemeOpener.action(futaberHistoryThreadUrl(board, item.id)) },
                            onCopyUrl = { clipboardManager.setText(futaberHistoryThreadUrl(board, item.id)) },
                            // Hides this thread from the catalog; the rule is the one ふたちゃ and としあき(仮) use, and
                            // can be taken back in the settings (NG > NGスレッド).
                            onNgThread = { registerNgThread(item) },
                            onRemoveHistory = { inHistory?.let(deleteHistory) },
                            extras = futaberCatalogSheetExtras(
                                onBrowser = { openInBrowser(futaberHistoryThreadUrl(board, item.id)) },
                                onReport = { catalogReport = board to item },
                                // An extension: the picture of this thread hides look-alike catalog pictures (the shared rule).
                                imageNg = futaberCatalogImageNgAction(
                                    displaySettings.extCatalogLongPress, item, futaberNgScopeKey(board), sharedFeatures != null
                                ) { catalogImageNg = it }
                            )
                        )
                    },
                    phashRules = catalogPhashRules,
                    phashThreshold = catalogPhashThreshold,
                    phashStore = mediaServices?.store,
                    leftThreads = remember(board, mediaServices, repository) {
                        com.valoser.futacha.shared.ui.board.catalog.leftThreadsBoardOf(board, mediaServices?.store, repository)
                    },
                    view = catalogView,
                    search = catalogSearch,
                    tabStrip = tabStrip,
                    extraSorts = catalogExtras.extraSorts,
                    watchWords = catalogExtras.watchWords,
                    projection = catalogExtras.projection,
                    refreshActions = catalogExtras.refreshActions + listOfNotNull(
                        if (!displaySettings.extOpenUrl) null else FutaberPostAction("open-url", "URLから開く", extra = true) {
                            screenOverlay.show {
                                FutaberOpenUrlAlert(screenOverlay::dismiss) { raw ->
                                    // The same reading as a link from another app: a registered board opens, an unregistered one is offered.
                                    val parsed = com.valoser.futacha.shared.site.canonicalizeThreadUrl(raw)
                                    val owner = parsed?.let { link ->
                                        boards.firstOrNull { com.valoser.futacha.shared.site.canonicalizeBoardUrl(it.url) == link.canonicalBoardUrl }
                                    }
                                    val boardOnly = com.valoser.futacha.shared.site.canonicalizeBoardUrl(raw)
                                        ?.let { c -> boards.firstOrNull { com.valoser.futacha.shared.site.canonicalizeBoardUrl(it.url) == c } }
                                    when {
                                        parsed != null && owner != null -> openRef(owner, FutaberThreadRef(owner.id, parsed.threadNo, "", "", 0))
                                        parsed == null && boardOnly != null -> openBoardCatalog(boardOnly)
                                        else -> futaberBoardAddRequest(raw)?.let(addBoardAndOpen) ?: notify("このURLを開けません")
                                    }
                                }
                            }
                        },
                        futaberNgDetailCatalogAction(
                        futaberNgDetailEntry(displaySettings.extNgDetail, sharedFeatures != null, board, null) { parityB7b.ngDetail = it }
                    )),
                    perGenerationBack = catalogExtras.perGenerationBack
                )
            }
            }
            FutaberCatalogImageNgHost(catalogImageNg, sharedFeatures, boards) { catalogImageNg = null }
            FutaberNgDetailHost(parityB7b.ngDetail, sharedFeatures, boards) { parityB7b.ngDetail = null }
            FutaberCatalogExtrasHost(catalogExtras, board, mediaServices, preferences) { target, item ->
                openRef(target, item.toFutaberThreadRef(target.id))
            }
            if (managePanelOpen) {
                // The panel sits between the top (the catalog's navigation bar, or the thread's title row) and the bottom
                // bar, which stay visible but dimmed; tapping either closes it, and so does the panel button again.
                val density = androidx.compose.ui.platform.LocalDensity.current
                val topInset = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
                val bottomInset = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
                val topEdge = topInset + futaberManagePanelTopDp(threadShown = thread != null || offlineView != null).dp
                val bottomEdge = bottomInset + FUTABER_BOTTOM_BAR_HEIGHT_DP.dp
                Box(Modifier.fillMaxSize().padding(top = topEdge, bottom = bottomEdge)) {
                    FutaberManagePanel(
                        onRefreshHistory = onRefreshHistory,
                        history = history,
                        boards = boards,
                        tabs = tabViews,
                        savedBox = savedBox,
                        savedBoxAvailable = savedRepository != null,
                        onOpenSaved = openSaved,
                        onDeleteSaved = deleteSaved,
                        mht = mhtBox,
                        onClearSavedBox = clearSavedBox,
                        notifications = externalWatcher?.results ?: watchResults,
                        notificationsAvailable = watcher != null,
                        notificationsStatus = externalWatcher?.results?.let { externalWatcher.status } ?: futaberNotificationsStatus(preferences),
                        onOpenNotification = { result ->
                            futaberRefForWatchResult(result, boards)?.let { ref ->
                                boards.firstOrNull { it.id == ref.boardId }?.let { target -> openRef(target, ref) }
                            }
                        },
                        onRemoveNotification = { result ->
                            // The shown result itself (address and when it was found): a result found again since stays.
                            if (externalWatcher?.results != null) externalWatcher.remove(result)
                            else launchStore("remove a patrol result") {
                                watcher?.deleteEachFound(listOf(result.found), Clock.System.now().toEpochMilliseconds())
                            }
                        },
                        onClearNotifications = {
                            if (externalWatcher?.results != null) externalWatcher.clear()
                            else {
                                // The results shown, and no more.
                                val shown = watchResults.map { it.found }
                                launchStore("clear the patrol results") {
                                    watcher?.deleteEachFound(shown, Clock.System.now().toEpochMilliseconds())
                                }
                            }
                        },
                        onOpenWatcherManager = { watcherOpen = true },
                        favorites = favoriteViews,
                        onOpenFavorite = { view ->
                            futaberRefForFavorite(view, boards)?.let { ref ->
                                boards.firstOrNull { it.id == ref.boardId }?.let { target -> openRef(target, ref) }
                            }
                        },
                        onRemoveFavorite = { view -> editFavorites { futaberRemoveFavorite(it, view.favorite.key) } },
                        onClearFavorites = { editFavorites { emptyList() } },
                        onOpenHistory = { entry ->
                            futaberRefForHistory(entry, boards)?.let { ref ->
                                boards.firstOrNull { it.id == ref.boardId }?.let { target -> openRef(target, ref) }
                            }
                        },
                        onDeleteHistory = deleteHistory,
                        onOpenTab = openTab,
                        onRemoveTab = { view -> saveTabs { futaberRemoveTab(it, view.key) } },
                        onClearTabs = { closeTabsInBulk { emptyList() } },
                        onClose = { managePanelOpen = false },
                        onAddBoardAndOpen = addBoardAndOpen,
                        onReopenSaved = if (displaySettings.extSavedDetail) { saved ->
                            val repo = savedRepository
                            if (repo != null) appSaved.moves.open(
                                scope,
                                load = {
                                    val metadata = repo.loadThreadMetadata(saved.threadId, saved.boardId).getOrThrow()
                                    futaberBoardOfSave(saved, metadata.boardUrl, boards) ?: throw FutaberSaveBoardUnregisteredException()
                                },
                                failed = { error -> appSaved.savedNoticeState.value = futaberSavedOpenFailure(error) },
                            ) { target -> openRef(target, futaberRefForSaved(saved, target)) }
                        } else null,
                        otherModeTabs = if (displaySettings.extOtherFavorites) mediaServices?.store?.tabs else null,
                        onOpenOtherFavorite = { target, ref -> openRef(target, ref) },
                        historyRowsMemo = manageHistoryRowsMemo,
                        historyTools = futaberHistoryTools(
                            historyController,
                            clearEnabled = displaySettings.extHistory,
                            archiveEnabled = displaySettings.extHistoryArchive && savedFileSystem != null
                        ),
                        // L-B10: the category chosen last (S24), 「すべて削除」 of the history (M29) and the alerts over the screen.
                        initialCategory = manageStartCategory ?: futaberManageCategoryFromStored(preferences[FutaberPreferenceKeys.MANAGE_CATEGORY]),
                        onCategoryChange = { writePreference(FutaberPreferenceKeys.MANAGE_CATEGORY, it.persisted) },
                        onClearHistory = historyController::openClear,
                        overlay = screenOverlay
                    )

                }
                Box(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().height(topEdge)
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.2f))
                        .clickable(onClickLabel = "パネルを閉じる") { managePanelOpen = false }
                        .testTag("futaber-manage-close-top")
                )
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottomEdge)
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.2f))
                        .clickable(onClickLabel = "パネルを閉じる") { managePanelOpen = false }
                        .testTag("futaber-manage-close")
                )
            }
            tabSheet?.let { tab -> FutaberTabSheetHost(tab, tabViews, tabKeys, onClose = { tabSheet = null }, onRemoveTab = {
                saveTabs { list -> futaberRemoveTab(list, tab.key) }
            }, closeTabsInBulk = closeTabsInBulk, restore = if (displaySettings.extTabs) {
                FutaberPostAction(
                    "tab-restore", "閉じたタブを元に戻す（${restorableTabCount}）", enabled = restorableTabCount > 0
                ) { restoreTab() }
            } else null, checkAll = futaberTabCheckAction(displaySettings.extTabsCheck, tabChecker) {
                tabChecker.check(futaberTabCheckTargets(tabKeys, history, boards), boards, onMessage = notify)
            }, closeFallen = futaberTabCloseFallenAction(displaySettings.extTabsCloseFallen, tabChecker) {
                // F-B4 E2: check every tab, then close the ones the check found fallen (those already fallen go too).
                val already = futaberFallenTabKeys(tabKeys, history)
                if (already.isNotEmpty()) closeTabsInBulk { futaberRemoveFallenTabs(it, already) }
                tabChecker.check(futaberTabCheckTargets(tabKeys, history, boards), boards, onChecked = { after ->
                    val fallenNow = futaberFallenTabKeys(tabKeys, after)
                    if (fallenNow.isNotEmpty()) closeTabsInBulk { futaberRemoveFallenTabs(it, fallenNow) }
                }, onMessage = notify)
            }) }
            // The write screen reads the text being typed in a scope of its own, so a keystroke does not compose the thread or
            // the catalog behind it again (re-audit M22).
            FutaberRecomposeScope {
                if (quoteTarget != null) {
                    FutaberQuoteStrip(
                        comment = postComment,
                        onBackToWriting = { quoteMode = false },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                    BackHandler(enabled = true) { quoteMode = false }
                } else postTarget?.let { target ->
                    val targetBoard = boards.firstOrNull { it.id == target.boardId }
                    // A board that is gone drops the write screen (the effect above); nothing is drawn meanwhile.
                    if (targetBoard != null) {
                        // The app ended while this screen's post was being sent: it may be up already.
                        com.valoser.futacha.shared.ui.picker.PostSendLeftoverNotice(mediaServices?.store, futaberPostSendKey(target))
                        FutaberPostScreen(
                            target = target,
                            // V37: the board's address without its page, as the catalog's heading.
                            boardAddress = futaberCatalogHeading(targetBoard.url),
                            legacySubjectField = displaySettings.legacySubjectField,
                            cleared = postCleared,
                            onImageQualityChange = { writePreference(FutaberPreferenceKeys.POST_IMAGE_QUALITY, it.persisted) },
                            boardUrl = targetBoard.url,
                            destinationConfirm = displaySettings.postDestinationConfirm,
                            subject = postSubject,
                            comment = postComment,
                            onSubjectChange = { postSubject = it },
                            onCommentChange = { postComment = it },
                            // Quoting needs the thread the reply is for to be on screen behind the writing.
                            onEnterQuoteMode = if (target is FutaberPostTarget.Reply && thread?.threadId == target.threadId) {
                                { quoteMode = true }
                            } else null,
                            attachment = postAttachment,
                            capabilities = postCapabilities
                                ?: com.valoser.futacha.shared.network.defaultBoardPostingCapabilities(targetBoard.url),
                            pickerPreference = pickerPreference,
                            preferredFileManagerPackage = preferredFileManager?.packageName,
                            settings = postSettings,
                            deleteKey = deleteKey,
                            onSettingsChange = { name, email, confirm ->
                                writePreference(FutaberPreferenceKeys.POST_NAME, name)
                                writePreference(FutaberPreferenceKeys.POST_EMAIL, email)
                                writePreference(FutaberPreferenceKeys.POST_CONFIRM, if (confirm) "ON" else "OFF")
                            },
                            onDeleteKeyChange = changeDeleteKey,
                            onSend = { input -> sendPost(target, input) },
                            tools = FutaberPostTools(
                                enabled = displaySettings.extPostTools,
                                httpClient = mediaServices?.httpClient,
                                fileSystem = mediaServices?.fileSystem,
                                drawingCopyLocation = futaberDrawingCopyLocation(preferences),
                                appVersion = appVersion,
                                cookieRepository = mediaServices?.cookieRepository,
                                openCookies = if (mediaServices?.cookieRepository != null) { { cookiesOpen = true } } else null,
                                pickerPreference = pickerPreference,
                                preferredFileManagerPackage = preferredFileManager?.packageName
                            ),
                            pasteboard = pasteboardLink,
                            onSent = { posted ->
                                // What was typed names a new thread until the thread itself is read.
                                val sentSubject = postSubject
                                // The form took no letters during the send, so nothing stored by now is newer than it.
                                val sent = com.valoser.futacha.shared.ui.picker.SentText(postSubject, postComment, Clock.System.now().toEpochMilliseconds())
                                SavedTextFiles.forget(postSubject, postComment) // sent: long texts kept apart for the saved state go
                                postSubject = ""
                                postComment = ""
                                postAttachment.clear()
                                clearSentDraft(target, sent)
                                futaberWithdrawSharedDraft(mediaServices?.store, target, boards)
                                postTarget = null
                                when (target) {
                                    is FutaberPostTarget.Reply -> threadRefreshSignal += 1
                                    is FutaberPostTarget.CreateThread -> {
                                        if (board?.id == target.boardId) catalogView.afterThreadCreated()
                                        catalogRefreshSignal += 1
                                        // The new thread opens at once when the server named it.
                                        if (!posted.isNullOrBlank()) {
                                            openRef(targetBoard, FutaberThreadRef(targetBoard.id, posted, futaberNewThreadTitle(sentSubject), "", 0))
                                        }
                                    }
                                }
                            },
                            // Closed once its text is kept; a draft that cannot be kept leaves it open, told.
                            onClose = { leaveWriteScreen {} }
                        )
                    }
                }
            }
            // L-B12 (C14〜C16): the wallpaper of the screen that is up, faintly over it (it takes no touch).
            FutaberWallpaperOverlay(
                when {
                    postTarget != null -> FutaberWallpaperSlot.Post
                    thread != null || offlineView != null -> FutaberWallpaperSlot.Thread
                    else -> FutaberWallpaperSlot.Catalog
                }
            )
            if (drawerOpen) {
                // Tapping the pushed-aside screen closes the board list; it is dimmed a little meanwhile (V31).
                Box(
                    Modifier.fillMaxSize()
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = FUTABER_DRAWER_DIM_ALPHA))
                        .clickable(onClickLabel = "板一覧を閉じる") { drawerOpen = false }
                        .testTag("futaber-drawer-scrim")
                )
            }
        }
        // L-B10: an alert or a sheet the board list or the panel asked for, over the whole screen.
        FutaberScreenOverlayHost(screenOverlay)
    }
}
