@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.ftutterCanonicalThreadUrl
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardForUrl
import com.valoser.futacha.shared.classic.ftutter.ftutterThreadIdFromUrl
import com.valoser.futacha.shared.classic.ManualPostMark
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun FtutterThreadPane(
    board: BoardSummary, current: FtutterScreen.Thread, strip: @Composable () -> Unit, twoPane: Boolean,
    savePreferencesTogether: FtutterSaveTogether,
    boards: List<BoardSummary>,
    compatNgRules: List<ClassicNgRule>,
    countStat: (String) -> Unit,
    deleteKey: String?,
    design: FtutterDesignSettings,
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit,
    extensions: FtutterExtensions,
    gesture: FtutterGestureSettings,
    handleBack: (Boolean, () -> Unit) -> Unit,
    history: List<ThreadHistoryEntry>,
    httpClient: FutachaHttp?,
    manualMarks: List<ManualPostMark>,
    mediaServices: FutaberMediaServices?,
    mockRepository: FakeBoardRepository,
    ngRules: List<FtutterNgRule>,
    noticeRef: StateRef<String?>,
    onArchiveReportEnqueued: ((Int) -> Unit)?,
    openDrawer: () -> Unit,
    openThreadUrl: (String, FtutterScreen) -> Unit,
    appDialogs: FtutterAppDialogState,
    autoSavedThreadRepository: com.valoser.futacha.shared.repository.SavedThreadRepository?,
    preferences: Map<String, String>,
    saveNgRules: ((List<FtutterNgRule>) -> List<FtutterNgRule>, String?) -> Unit,
    savePreference: (String, String) -> Unit,
    scope: CoroutineScope,
    appNavigation: FtutterAppNavigationState,
    selfPostMapRef: StateRef<Map<String, List<String>>>,
    sharedNgHeadersRef: StateRef<List<String>>,
    sharedNgWordsRef: StateRef<List<String>>,
    stateStore: AppStateStore,
    tabSettings: FtutterTabSettings,
    tabWriter: FtutterStoreTabWriter,
    threadActions: FtutterThreadActions,
    threadGesture: (FtutterGestureAction, FtutterScreen.Thread, BoardSummary, Boolean) -> String?,
    threadMemory: FtutterThreadMemory,
    threadRepository: BoardRepository,
) {
    var notice by noticeRef
    var postRequest by appDialogs.postRequestState
    var screen by appNavigation.screenState
    val selfPostMap by selfPostMapRef
    val sharedNgHeaders by sharedNgHeadersRef
    val sharedNgWords by sharedNgWordsRef
    var threadRefreshSignal by appNavigation.threadRefreshSignalState
    var toolbarEditor by appDialogs.toolbarEditorState

    val board = board.copy(url = ftutterNetworkUrl(board.url))
    val url = ftutterCanonicalThreadUrl(ftutterThreadUrl(board, current.ref.threadId))
    val refreshOnOpen = remember(current) { threadMemory.takeRefresh(url) }
    val startAtTop = remember(current) { threadMemory.takeStartAtTop(url) } && FtutterExtension.OPEN_AT_TOP in extensions
    FtutterThreadHost(
        board = board,
        ref = current.ref,
        initialPage = threadMemory.page(url),
        openingVisit = threadMemory.opening(url),
        refreshOnOpen = refreshOnOpen,
        startAtTop = startAtTop,
        onPageSnapshot = { threadMemory.put(url, it) },
        autoSavedThreadRepository = autoSavedThreadRepository,
        onThreadPageRead = { readUrl, page -> tabWriter.pageRead(readUrl, page) },
        repository = if (board.isMockBoard()) mockRepository else threadRepository,
        httpClient = httpClient,
        stateStore = stateStore,
        history = history,
        preferences = preferences,
        design = design,
        selfPostMap = selfPostMap,
        store = mediaServices?.store,
        onArchiveReportEnqueued = onArchiveReportEnqueued,
        savePreference = savePreference,
        savePreferencesTogether = savePreferencesTogether,
        editPreference = editPreference,
        onOpenThreadUrl = { url -> openThreadUrl(url, current) },
        onOpenSettings = { screen = FtutterScreen.Settings(current) },
        onBack = { handleBack(twoPane) { screen = if (twoPane) FtutterScreen.Boards else current.back } },
        onNotice = { notice = it },
        onOpenDrawer = openDrawer,
        onFallen = { scope.launch { markFallen(stateStore, board.id, current.ref.threadId) } },
        tabOnTop = tabSettings.tabOnTop,
        tabStrip = strip,
        ngRules = ngRules,
        boards = boards,
        onSaveNgRules = saveNgRules,
        manualMarks = manualMarks,
        deleteKey = deleteKey.orEmpty(),
        onReply = { quote -> postRequest = FtutterPostTarget.Reply(board.id, current.ref.threadId) to quote },
        refreshSignal = threadRefreshSignal,
        gesture = gesture,
        // The reason a gesture did nothing is told only when it came from the menu (as in the original).
        onAppGesture = { action -> val _ = threadGesture(action, current, board, twoPane) },
        onAppMenuGesture = { action -> threadGesture(action, current, board, twoPane)?.let { notice = it } },
        onSwipeTab = { forward -> val _ = threadGesture(if (forward) FtutterGestureAction.NEXT else FtutterGestureAction.PREVIOUS, current, board, twoPane) },
        onEditToolbar = { toolbarEditor = FtutterOrderEditorKind.THREAD },
        mediaServices = mediaServices,
        onSoudaneSent = { countStat(FtutterKeys.STATS_SOUDANE) },
        extensions = extensions,
        commonNgWords = sharedNgWords,
        commonNgHeaders = sharedNgHeaders,
        compatNgRules = compatNgRules,
        threadActions = threadActions
    )

}

@Composable
internal fun FtutterCatalogPane(
    board: BoardSummary, current: FtutterScreen, columnsOverride: Int?, strip: @Composable () -> Unit,
    boards: List<BoardSummary>,
    catalogGesture: (FtutterGestureAction, BoardSummary) -> String?,
    catalogHolder: FtutterCatalogHolder,
    commonNgOn: Boolean,
    compatNgRules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    deleteHistoryUrls: (Collection<String>) -> Unit,
    dismissHistoryRows: (List<ThreadHistoryEntry>) -> Unit,
    /** Answers whether the change was written: the catalog's notices wait for it. */
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit, (FtutterStoredWrite) -> Unit) -> Unit,
    extensions: FtutterExtensions,
    gesture: FtutterGestureSettings,
    history: List<ThreadHistoryEntry>,
    historyByUrl: Map<String, ThreadHistoryEntry>,
    httpClient: FutachaHttp?,
    appNavigation: FtutterAppNavigationState,
    latestBoardsState: State<List<BoardSummary>>,
    launchLasting: (suspend () -> Unit) -> Unit,
    mediaServices: com.valoser.futacha.shared.ui.futaber.FutaberMediaServices?,
    mockRepository: FakeBoardRepository,
    ngRules: List<FtutterNgRule>,
    noticeRef: StateRef<String?>,
    openCatalogFn: (BoardSummary, Boolean) -> Unit,
    openDrawer: () -> Unit,
    openThreadFn: (BoardSummary, FtutterThreadRef, FtutterScreen, Boolean, Boolean) -> Unit,
    openThreadUrl: (String, FtutterScreen) -> Unit,
    appDialogs: FtutterAppDialogState,
    preferences: Map<String, String>,
    repository: BoardRepository,
    saveNgRules: ((List<FtutterNgRule>) -> List<FtutterNgRule>, String?) -> Unit,
    savePreference: (String, String) -> Unit,
    scope: CoroutineScope,
    sendThreadDel: (BoardSummary, String) -> Unit,
    sharedCatalogNgWordsRef: StateRef<List<String>>,
    stateStore: AppStateStore,
    tabSettings: FtutterTabSettings,
    tabState: FtutterTabState,
    tabUrlSet: HashSet<String>,
) {
    var lastCatalogBoardId by appNavigation.lastCatalogBoardIdState
    var notice by noticeRef
    var postRequest by appDialogs.postRequestState
    var screen by appNavigation.screenState
    val sharedCatalogNgWords by sharedCatalogNgWordsRef
    var toolbarEditor by appDialogs.toolbarEditorState
    fun openCatalog(board: BoardSummary, tabMove: Boolean = false): Unit = openCatalogFn(board, tabMove)
    fun openThread(board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean = true, startAtTop: Boolean = true): Unit = openThreadFn(board, ref, back, refreshOnOpen, startAtTop)

    val board = board.copy(url = ftutterNetworkUrl(board.url))
    LaunchedEffect(board.id) { lastCatalogBoardId = board.id }
    val pictureNg = rememberFtutterCatalogPictureNg(board, boards, FtutterExtension.IMAGE_MENU in extensions, compatNgRules, mediaServices, repository)
    FtutterCatalogScreen(
        leftThreads = remember(board, mediaServices, repository) { com.valoser.futacha.shared.ui.board.catalog.leftThreadsBoardOf(board, mediaServices?.store, repository) },
        board = board,
        boards = boards,
        repository = if (board.isMockBoard()) mockRepository else repository,
        history = history,
        preferences = preferences,
        holder = catalogHolder,
        savePreference = savePreference,
        editPreferenceAnswering = editPreference,
        onBack = { screen = FtutterScreen.Boards },
        onSwitchBoard = { openCatalog(it) },
        onOpenSettings = { screen = FtutterScreen.Settings(current) },
        onOpenThread = { item ->
            openThread(board, FtutterThreadRef(
                boardId = board.id, threadId = item.id, title = item.title.orEmpty(),
                thumbnailUrl = item.thumbnailUrl.orEmpty(), catalogReplyCount = item.replyCount
            ), current)
        },
        onOpenHiddenAndNg = { screen = FtutterScreen.HiddenAndNg(current) },
        onOpenUrl = { url ->
            val target = ftutterBoardForUrl(boards, url)
            when {
                target != null && ftutterUrlOpensCatalog(url) -> openCatalog(target)
                target != null -> openThreadUrl(url, current)
                // M63：原作は登録していない板のURLならその板を板一覧に足して開き、ふたばでないURLは知らせるだけ。
                else -> when (val kind = ftutterOpenUrlBoard(url, boards)) {
                    null -> notice = "URLが対応していない形式です"
                    else -> {
                        // The board is added whatever comes next; it opens only while no later move was made.
                        val move = appNavigation.moves.ask()
                        scope.launch {
                            ftutterAddBoardForUrl(httpClient, kind, boards, stateStore) { latestBoardsState.value }
                                .onFailure { notice = it.message }
                                .onSuccess { board ->
                                    appNavigation.moves.showIfLatest(move) {
                                        val threadId = ftutterThreadIdFromUrl(url)
                                        if (threadId == null) openCatalog(board)
                                        else openThread(board, FtutterThreadRef(board.id, threadId, title = ""), current)
                                    }
                                }
                        }
                    }
                }
            }
        },
        onDeleteHistory = { entry ->
            // 原作：タブを閉じて履歴から削除する（ドロワーの「履歴から削除」と同じ後片付け）。
            val url = ftutterHistoryThreadUrl(entry, boards)
            if (url != null) deleteHistoryUrls(listOf(url)) else dismissHistoryRows(listOf(entry))
        },
        onNotice = { notice = it },
        onOpenDrawer = openDrawer,
        onAddTab = { item ->
            val url = ftutterCanonicalThreadUrl(ftutterThreadUrl(board, item.id))
            tabState.push(url, FtutterTabSeed(item.title.orEmpty(), item.thumbnailUrl.orEmpty(), item.replyCount))
            // 原作ではタブは履歴の中にしか無いので、履歴にも入れる（再監査M2：入れないと、次にこのモードを開いた時の整理で
            // 「履歴に無いタブ」として黙って消えた）。題名・サムネ・レス数はカタログのもの。
            val added = com.valoser.futacha.shared.ui.futaber.buildFutaberOpenHistoryEntry(
                null, board,
                com.valoser.futacha.shared.ui.futaber.FutaberThreadRef(
                    board.id, item.id, item.title.orEmpty(), item.thumbnailUrl.orEmpty(), item.replyCount + 1
                ),
                kotlin.time.Clock.System.now().toEpochMilliseconds()
            )
            val request = stateStore.askHistoryOpen(added.threadId, added.boardId, added.boardUrl)
            if (historyByUrl[url] == null) launchLasting {
                runSuspendCatchingPreservingCancellation {
                    // Each outcome is logged by the store; the tab is added whatever was written.
                    val _ = stateStore.prependOrReplaceHistoryEntry(added, request)
                }.onFailure { com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to record the added tab in the history", it) }
            }
        },
        tabOnTop = tabSettings.tabOnTop,
        tabStrip = strip,
        gesture = gesture,
        // As for the thread: the reason is told only from the menu.
        onAppGesture = { action -> val _ = catalogGesture(action, board) },
        onAppMenuGesture = { action -> catalogGesture(action, board)?.let { notice = it } },
        onSwipeBoard = { forward -> val _ = catalogGesture(if (forward) FtutterGestureAction.NEXT else FtutterGestureAction.PREVIOUS, board) },
        onEditToolbar = { toolbarEditor = FtutterOrderEditorKind.CATALOG },
        columnsOverride = columnsOverride,
        openTabUrls = tabUrlSet,
        commonCatalogNgWords = if (commonNgOn) sharedCatalogNgWords else emptyList(),
        serverSearchClient = if (board.isMockBoard()) null else httpClient,
        archiveClient = if (FtutterExtension.ARCHIVE_SEARCH in extensions && !board.isMockBoard()) httpClient else null,
        ngRules = ngRules,
        onSaveNgRules = saveNgRules,
        onCreateThread = { postRequest = FtutterPostTarget.Create(board.id) to null },
        onDelThread = { item -> sendThreadDel(board, item.id) },
        pictureNg = pictureNg
    )

}

/**
 * カタログの画像NG（拡張[on]の間だけ）と、その登録のダイアログ（ふたばー風のカタログと同じ部品。色はこのモードの物）。
 */
@Composable
private fun rememberFtutterCatalogPictureNg(
    board: BoardSummary,
    boards: List<BoardSummary>,
    on: Boolean,
    rules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    services: com.valoser.futacha.shared.ui.futaber.FutaberMediaServices?,
    repository: BoardRepository
): FtutterCatalogPictureNg? {
    val features = com.valoser.futacha.shared.ui.futaber.rememberFutaberSharedFeatures(services, repository)
    val sharedPreferencesFlow = services?.store?.preferences
    val sharedPreferences by remember(sharedPreferencesFlow) {
        sharedPreferencesFlow ?: kotlinx.coroutines.flow.flowOf(emptyMap<String, String>())
    }.collectAsStateWithLifecycle(emptyMap())
    val threshold = sharedPreferences[com.valoser.futacha.shared.ui.futaber.futaberImageNgThresholdKey]?.toIntOrNull()
    var target by remember(board.id) { mutableStateOf<com.valoser.futacha.shared.ui.futaber.FutaberCatalogImageNgTarget?>(null) }
    if (!on || services == null || features == null || board.isMockBoard()) return null
    com.valoser.futacha.shared.ui.futaber.FutaberCatalogImageNgHost(target, features, boards, ftutterMediaPalette(LocalFtutterColors.current)) { target = null }
    val scopeKey = remember(board) { com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey(board) }
    return remember(board.url, scopeKey, rules, threshold, services) {
        FtutterCatalogPictureNg.of(board.url, scopeKey, rules, threshold, services.httpClient, services.store) { item ->
            val url = com.valoser.futacha.shared.ui.futaber.futaberCatalogImageUrl(item)
            if (scopeKey != null && url != null) target = com.valoser.futacha.shared.ui.futaber.FutaberCatalogImageNgTarget(
                scopeKey, url, "No.${item.id}", item.id, item.thumbnailUrl ?: url)
        }
    }
}

/**
 * 登録していない板 [kind] を板一覧に足し、画面の板一覧（[shownBoards]）に届いた板を返す。名前が読めない、保存できない、
 * 3 秒たっても画面に届かない時は、知らせる文を message に持つ失敗を返す（届く前に開くと「板が無い」として板一覧へ戻るため）。
 */
internal suspend fun ftutterAddBoardForUrl(
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp?,
    kind: String,
    boards: List<BoardSummary>,
    stateStore: AppStateStore,
    shownBoards: () -> List<BoardSummary>
): Result<BoardSummary> = com.valoser.futacha.shared.util.resultCatching {
    val name = fetchFtutterBoardName(httpClient, kind) ?: return Result.failure(IllegalStateException("板を読み込めませんでした"))
    val added = com.valoser.futacha.shared.ui.board.boards.createCustomBoardSummary(name = name, url = kind, existingBoards = boards)
    var board = added
    val saved = stateStore.updateBoards { latest ->
        ftutterBoardForUrl(latest, kind)?.let { board = it; latest } ?: (latest + added)
    }
    // 保存できなかった板は開かない（開いても「板が無い」として板一覧へ戻るだけ）。
    if (!saved) return Result.failure(IllegalStateException("板を追加できませんでした"))
    val arrived = kotlinx.coroutines.withTimeoutOrNull(3_000) {
        androidx.compose.runtime.snapshotFlow { shownBoards() }.first { list -> list.any { it.id == board.id } }
    }
    return if (arrived == null) Result.failure(IllegalStateException("板を読み込めませんでした")) else Result.success(board)
}
