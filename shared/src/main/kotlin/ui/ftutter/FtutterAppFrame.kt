package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.ui.rememberCallback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import androidx.compose.material3.DrawerState
import androidx.compose.runtime.saveable.SaveableStateHolder
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
@Composable
internal fun FtutterMainFrame(
    CatalogPaneFn: @Composable (BoardSummary, FtutterScreen, Int?, @Composable () -> Unit) -> Unit,
    ThreadPaneFn: @Composable (BoardSummary, FtutterScreen.Thread, @Composable () -> Unit, Boolean) -> Unit,
    appDialogs: FtutterAppDialogState,
    appVersion: String,
    boards: List<BoardSummary>,
    bulkAddBoards: (suspend () -> Result<Int>)?,
    catalogHolder: FtutterCatalogHolder,
    closeTabFn: (String) -> Unit,
    appNavigation: FtutterAppNavigationState,
    colors: FtutterColors,
    commonNgOn: Boolean,
    confirmMixMembers: suspend (List<String>) -> Boolean,
    deleteAllHistoryFn: () -> Unit,
    deleteHistoryUrlsFn: (Collection<String>) -> Unit,
    deleteKey: String?,
    design: FtutterDesignSettings,
    drawerContentRef: StateRef<FtutterDrawerContent>,
    drawerState: DrawerState,
    editBoards: ((List<BoardSummary>) -> List<BoardSummary>) -> Unit,
    saveBoards: ((List<BoardSummary>) -> List<BoardSummary>, (Boolean) -> Unit) -> Unit,
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit,
    extensions: FtutterExtensions,
    handleBack: (Boolean, () -> Unit) -> Unit,
    history: List<ThreadHistoryEntry>,
    historyByUrl: Map<String, ThreadHistoryEntry>,
    historyUrls: List<String>,
    httpClient: FutachaHttp?,
    mediaServices: FutaberMediaServices?,
    mixIdRef: StateRef<String?>,
    mixStateHolder: SaveableStateHolder,
    ngRules: List<FtutterNgRule>,
    noticeRef: StateRef<String?>,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    openCatalogFn: (BoardSummary, Boolean) -> Unit,
    openTabUrlFn: (String, Boolean) -> Unit,
    openThreadFn: (BoardSummary, FtutterThreadRef, FtutterScreen, Boolean, Boolean) -> Unit,
    openUrl: (String) -> Unit,
    pickBackup: () -> Unit,
    preferences: Map<String, String>,
    readCounts: Map<String, Int>,
    refreshAllTabsFn: () -> Unit,
    repository: BoardRepository,
    restoreClosedFn: () -> String?,
    saveNgRules: ((List<FtutterNgRule>) -> List<FtutterNgRule>, String?) -> Unit,
    savePreference: (String, String) -> Unit,
    savePreferencesTogether: FtutterSaveTogether,
    scope: CoroutineScope,
    sharedCatalogNgWordsRef: StateRef<List<String>>,
    sharedTabEntries: Map<String, ThreadHistoryEntry>,
    stateStore: AppStateStore,
    tabSettings: FtutterTabSettings,
    tabState: FtutterTabState,
    tabStrip: @Composable () -> Unit,
    tablet: FtutterTabletSettings,
) {
    var aimogeCalendarOpen by appDialogs.aimogeCalendarOpenState
    var closedTabCount by appNavigation.closedTabCountState
    var drawerContent by drawerContentRef
    var drawerFilter by appDialogs.drawerFilterState
    var historyMenu by appDialogs.historyMenuState
    var lastCatalogBoardId by appNavigation.lastCatalogBoardIdState
    var mixId by mixIdRef
    var notice by noticeRef
    var screen by appNavigation.screenState
    val sharedCatalogNgWords by sharedCatalogNgWordsRef
    var tabDialog by appDialogs.tabDialogState
    var tabRefreshJob by appNavigation.tabRefreshJobState
    var tabRefreshProgress by appNavigation.tabRefreshProgressState
    var toolbarEditor by appDialogs.toolbarEditorState
    var twoPaneNow by appNavigation.twoPaneNowState
    @Composable fun CatalogPane(board: BoardSummary, current: FtutterScreen, columnsOverride: Int?, strip: @Composable () -> Unit): Unit = CatalogPaneFn(board, current, columnsOverride, strip)
    @Composable fun ThreadPane(board: BoardSummary, current: FtutterScreen.Thread, strip: @Composable () -> Unit, twoPane: Boolean): Unit = ThreadPaneFn(board, current, strip, twoPane)
    fun closeTab(url: String): Unit = closeTabFn(url)
    fun deleteAllHistory(): Unit = deleteAllHistoryFn()
    fun deleteHistoryUrls(urls: Collection<String>): Unit = deleteHistoryUrlsFn(urls)
    fun openCatalog(board: BoardSummary, tabMove: Boolean = false): Unit = openCatalogFn(board, tabMove)
    fun openTabUrl(url: String, startAtTop: Boolean = false): Unit = openTabUrlFn(url, startAtTop)
    fun openThread(board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean = true, startAtTop: Boolean = true): Unit = openThreadFn(board, ref, back, refreshOnOpen, startAtTop)
    fun restoreClosed(): String? = restoreClosedFn()
    FtutterDrawerHost(
        drawerState = drawerState,
        settings = tabSettings,
        enabled = screen is FtutterScreen.Catalog || screen is FtutterScreen.Thread,
        drawer = {
            // 題名の検索は、打ち終わってから効かせ、正規化した題名は履歴が変わった時に1回だけ裏で作る（監査M11）。
            // できるまでの間は前の行を出したままにする。
            val appliedFilter = drawerFilter.copy(query = com.valoser.futacha.shared.ui.futaber.rememberFutaberDebouncedQuery(drawerFilter.query))
            val searchingTitles = appliedFilter.query.isNotBlank()
            val titleKeys by androidx.compose.runtime.produceState<Pair<Map<String, ThreadHistoryEntry>, Map<String, String>>?>(null, com.valoser.futacha.shared.ui.SameInstance(historyByUrl), searchingTitles) {
                value = if (!searchingTitles) null else historyByUrl to kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                    ftutterDrawerTitleKeys(historyByUrl)
                }
            }
            val keysNow = titleKeys?.takeIf { it.first === historyByUrl }?.second
            // 行は履歴（最大2万件）が変わるたびに全件作るので、解析用のスレッドで作る（再監査M7：ドロワーは閉じていても
            // 組み立てるので、履歴の保存のたびにメインで作っていた）。できるまでの間は前の行を出したままにする。
            val tabUrls = tabState.urls
            val drawerEntries = sharedTabEntries + historyByUrl
            val protectedUrls = tabState.protected
            val rows by androidx.compose.runtime.produceState(
                emptyList<FtutterTabView>(), drawerContent, appliedFilter, historyUrls, tabUrls, protectedUrls, readCounts, drawerEntries, keysNow
            ) {
                if (searchingTitles && keysNow == null) return@produceState
                value = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                    ftutterDrawerRows(drawerContent, historyUrls, tabUrls, protectedUrls, drawerEntries, readCounts, appliedFilter, keysNow)
                }
            }
            FtutterDrawerPanel(
                showStatus = FtutterExtension.TAB_STATUS in extensions,
                content = drawerContent,
                rows = rows,
                filter = drawerFilter,
                closedCount = closedTabCount,
                dismissDirection = tabSettings.dismissDirection,
                design = design,
                onContentChange = { drawerContent = it; savePreference(FtutterKeys.DRAWER_CONTENT, it.stored.toString()) },
                onFilterChange = { drawerFilter = it },
                onRestoreClosed = rememberCallback { -> restoreClosed() },
                refreshingTabs = appNavigation.refreshingTabsState.value,
                refreshProgress = tabRefreshProgress,
                refreshResult = appNavigation.tabRefreshResultState.value,
                onRefreshTabs = rememberCallback { ->
                    if (tabState.urls.isEmpty()) FTUTTER_NO_TABS_TO_REFRESH else { refreshAllTabsFn(); null }
                },
                onStopRefresh = rememberCallback { -> tabRefreshJob?.cancel(); Unit },
                onOpen = { url ->
                    scope.launch { drawerState.close() }
                    openTabUrl(url, startAtTop = drawerContent == FtutterDrawerContent.HISTORY)
                },
                // 原作：「履歴」の行の長押しはカタログと同じメニュー（タブの行でも）。「タブ」の表示はタブのメニュー。
                onLongPress = { url ->
                    if (drawerContent == FtutterDrawerContent.HISTORY) historyMenu = url
                    else tabDialog = url to true
                },
                onClose = rememberCallback { url: String -> closeTab(url) },
                onToggleProtect = { url -> tabState.toggleProtect(url) },
                historyTools = FtutterExtension.HISTORY_TOOLS in extensions,
                privacy = preferences.ftutterBool(FtutterKeys.IS_PRIVACY, false),
                selectionReset = drawerState.isOpen,
                onDeleteHistory = rememberCallback { urls: Collection<String> -> deleteHistoryUrls(urls) },
                onDeleteAllHistory = rememberCallback { -> deleteAllHistory() }
            )
        }
    ) {
        @Composable
        fun MixPane() {
            if (com.valoser.futacha.shared.site.MixAvailability.enabled && mixId != null && mediaServices != null) {
                val hidden = remember(preferences[FtutterKeys.HIDDEN_THREADS]) {
                    parseFtutterHiddenThreads(preferences[FtutterKeys.HIDDEN_THREADS]).toSet()
                }
                val words = if (commonNgOn) sharedCatalogNgWords else emptyList()
                val projection: suspend (List<com.valoser.futacha.shared.mix.MixEntry>) -> List<com.valoser.futacha.shared.mix.MixEntry> = remember(ngRules, hidden, words) {
                    { entries ->
                        val job = kotlinx.coroutines.currentCoroutineContext()
                        ftutterMixEntries(entries, ngRules, hidden, words) { job.ensureActive() }
                    }
                }
                com.valoser.futacha.shared.ui.board.mix.MixScreenHost(
                    mixId = mixId ?: "",
                    store = mediaServices.store,
                    repository = repository,
                    boards = boards,
                    stateStore = stateStore,
                    httpClient = mediaServices.httpClient,
                    onExit = { mixId = null; screen = FtutterScreen.Boards },
                    onSwitch = { mixId = it },
                    stateHolder = mixStateHolder,
                    fileSystem = mediaServices.fileSystem,
                    modePolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.FTUTTER,
                    gridColumns = remember(preferences) { ftutterMixGridColumns(preferences) },
                    projectEntries = projection,
                    catalogWordNgEnabled = commonNgOn,
                    onOpen = { entry ->
                        openThread(entry.board, FtutterThreadRef(entry.board.id, entry.item.id,
                            title = entry.item.title.orEmpty(), thumbnailUrl = entry.item.thumbnailUrl.orEmpty(),
                            catalogReplyCount = entry.replyCountOrNull ?: 0), FtutterScreen.Boards)
                    }
                )
            }
        }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().testTag("ftutter-root")) {
        val twoPane = ftutterIsTwoPane(tablet, maxWidth.value)
        androidx.compose.runtime.SideEffect { twoPaneNow = twoPane }
        // 二画面の列数は、ペインではなく画面全体の向きで縦・横を選ぶ（原作）。
        val tabletColumns = if (maxWidth > maxHeight) tablet.columnsLandscape else tablet.columnsPortrait
        if (com.valoser.futacha.shared.site.MixAvailability.enabled && twoPane && ftutterShowsMixPane(screen, mixId) && mediaServices != null) {
            val thread = screen as? FtutterScreen.Thread
            val threadBoard = thread?.let { current -> boards.firstOrNull { it.id == current.boardId } }
            FtutterTwoPane(tablet,
                catalog = { MixPane() },
                thread = if (thread != null && threadBoard != null) { strip -> ThreadPane(threadBoard, thread, strip, true) } else null,
                tabStrip = tabStrip)
        } else com.valoser.futacha.shared.ui.PushPopTransition(ftutterTransitionScreen(screen, twoPane, mixId != null)) { shown ->
            // 画面の切り替えは iOS の push のように横へ滑る（App Storeのレビュー 2026-11-16）。描く画面は shown から読む。
            when (val current = shown.value) {
            FtutterScreen.Boards -> if (com.valoser.futacha.shared.site.MixAvailability.enabled && mixId != null && mediaServices != null) MixPane() else FtutterBoardListScreen(
                onOpenMix = if (com.valoser.futacha.shared.site.MixAvailability.enabled && mediaServices != null && com.valoser.futacha.shared.ui.board.mix.mixOfferable(boards.map { it.url }, preferences[com.valoser.futacha.shared.mix.MIX_DEFINITIONS_KEY])) {
                    {
                        scope.launch {
                            mixId = com.valoser.futacha.shared.ui.board.mix.firstMixIdOrCreate(
                                mediaServices.store, boards.map { it.url }, kotlin.time.Clock.System.now().toEpochMilliseconds(), confirmMixMembers
                            ).idOrReport { notice = it }
                        }
                    }
                } else null,
                boardsFromBottom = com.valoser.futacha.shared.ui.board.boards.boardsFromBottom(preferences),
                boards = boards,
                httpClient = httpClient,
                onOpenBoard = rememberCallback { board: BoardSummary -> openCatalog(board) },
                onOpenSettings = { screen = FtutterScreen.Settings(FtutterScreen.Boards) },
                onEditBoards = editBoards,
                onSaveBoards = saveBoards,
                onBulkAdd = bulkAddBoards,
                onOpenUrl = openUrl,
                onNotice = { notice = it },
                onOpenAimogeCalendar = if (com.valoser.futacha.shared.ui.aimoge.aimogeEventCalendarAvailable(boards.map { it.url })) {
                    { aimogeCalendarOpen = true }
                } else null
            )
            is FtutterScreen.Catalog, is FtutterScreen.Thread -> {
                val boardId = if (current is FtutterScreen.Catalog) current.boardId else (current as FtutterScreen.Thread).boardId
                val board = boards.firstOrNull { it.id == boardId }
                if (board == null) {
                    LaunchedEffect(Unit) { screen = FtutterScreen.Boards }
                } else if (twoPane) {
                    // 二画面：左（入れ替えで右）は最後に開いたカタログ、反対側はスレッド。スレッドを開いても画面を積まない。
                    // カタログだけの時とスレッドを開いた時を同じ呼び出しで描く（再監査L27：別の場所で描いていたので、
                    // 最初のスレを開くとカタログが作り直され、検索などが消えた）。
                    val thread = current as? FtutterScreen.Thread
                    val catalogBoard = if (thread == null) board else boards.firstOrNull { it.id == lastCatalogBoardId } ?: board
                    val catalogScreen = current as? FtutterScreen.Catalog ?: FtutterScreen.Catalog(catalogBoard.id)
                    BackHandler(enabled = true) { handleBack(true) { screen = FtutterScreen.Boards } }
                    if (thread == null) {
                        // 原作：二画面でカタログを開くと、最後に開いたスレッドを反対側に出す（M21）。
                        val reopenId = ftutterTwoPaneReopenId(tabState.opening, tabState.urls, board)
                        LaunchedEffect(board.id, reopenId) {
                            val id = reopenId ?: return@LaunchedEffect
                            if (screen != current) return@LaunchedEffect
                            lastCatalogBoardId = board.id
                            val title = com.valoser.futacha.shared.ui.futaber.findFutaberHistoryEntry(history, board, id)?.title.orEmpty()
                            openThread(board, FtutterThreadRef(board.id, id, title), current, refreshOnOpen = false, startAtTop = false)
                        }
                    }
                    FtutterTwoPane(
                        tablet,
                        catalog = { strip -> CatalogPane(catalogBoard, catalogScreen, tabletColumns, strip) },
                        thread = thread?.let { t -> { strip -> ThreadPane(board, t, strip, true) } },
                        tabStrip = tabStrip
                    )
                } else if (current is FtutterScreen.Catalog) {
                    BackHandler(enabled = true) { handleBack(false) { screen = FtutterScreen.Boards } }
                    CatalogPane(board, current, null, tabStrip)
                } else {
                    ThreadPane(board, current as FtutterScreen.Thread, tabStrip, false)
                }
            }
            is FtutterScreen.HiddenAndNg -> {
                BackHandler(enabled = true) { screen = current.back }
                FtutterHiddenAndNgScreen(preferences, editPreference, onBack = { screen = current.back }, ngRemoved = catalogHolder.ngRemoved, ngReasons = catalogHolder.ngReasons)
            }
            is FtutterScreen.Settings -> {
                com.valoser.futacha.shared.ui.board.settings.SettingsFontScale(preferences) {
                    FtutterSettingsHost(
                        preferences = preferences,
                        save = savePreference,
                        saveTogether = { savePreferencesTogether(it) {} },
                        edit = editPreference,
                        appVersion = appVersion,
                        boards = boards,
                        ngRules = ngRules,
                        onSaveNgRules = saveNgRules,
                        deleteKey = deleteKey.orEmpty(),
                        ngRemoved = catalogHolder.ngRemoved, ngReasons = catalogHolder.ngReasons,
                        services = mediaServices,
                        stateStore = stateStore,
                        onEditToolbar = { toolbarEditor = it },
                        onImportBackup = pickBackup,
                        onBack = { screen = current.back },
                        repository = repository,
                        onOpenThread = { target, threadId, title ->
                            openThread(target, FtutterThreadRef(target.id, threadId, title), current.back)
                        },
                        appScope = com.valoser.futacha.shared.ui.rememberLastingWork(),
                        onNotice = { notice = it },
                        onArchiveReportEnabledChanged = onArchiveReportEnabledChanged
                    )
                }
            }
        }
        }
        tabRefreshProgress?.let { (done, total) ->
            // 「タブを全て更新」の進み具合と中止（L131）。知らせの1段上に出す。
            Snackbar(
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 160.dp).testTag("ftutter-refresh-tabs-progress"),
                action = {
                    androidx.compose.material3.TextButton(onClick = { tabRefreshJob?.cancel() },
                        modifier = Modifier.testTag("ftutter-refresh-tabs-cancel")) { Text("中止", color = colors.text) }
                },
                containerColor = colors.popUp,
                contentColor = colors.text
            ) { Text("タブを更新しています $done/$total") }
        }
        notice?.let { text ->
            // M7：原作の新着の知らせは、画面の中央やや下の濃い青のカプセル。may 1447424787：ほかの知らせも同じ所・同じ形に
            // まとめる（下に出るのと真ん中に出るのとがばらばらだった）。新着だけ青、ほかはポップアップの色。
            val newCount = ftutterIsNewCountNotice(text)
            Text(
                text,
                color = if (newCount) androidx.compose.ui.graphics.Color.White else colors.text,
                fontSize = 14.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(top = 240.dp, start = 24.dp, end = 24.dp)
                    .background(if (newCount) androidx.compose.ui.graphics.Color(0xFF1A3A8F) else colors.popUp,
                        androidx.compose.foundation.shape.RoundedCornerShape(50))
                    .padding(horizontal = 20.dp, vertical = 8.dp).testTag("ftutter-notice")
                    // A6: read out when it appears; the capsule looks the same.
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
    }
}
