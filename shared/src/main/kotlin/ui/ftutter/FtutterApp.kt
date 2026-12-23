@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.ftutter

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import com.valoser.futacha.shared.ui.rememberCallback
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.classic.shownSiteTabs
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.futaber.FutaberAiInbox
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_TABS_UNSTARRED_KEY
import com.valoser.futacha.shared.classic.ftutter.ftutterConsumedTabs
import com.valoser.futacha.shared.classic.ftutter.ftutterHistoryLimit
import com.valoser.futacha.shared.classic.ftutter.parseFtutterProtected
import com.valoser.futacha.shared.classic.ftutter.parseFtutterTabs
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterCanonicalThreadUrl
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_TAB_PROFILE
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardForUrl
import com.valoser.futacha.shared.classic.ftutter.ftutterThreadIdFromUrl
import com.valoser.futacha.shared.util.StateRef

/** 画面の行き先。段階ごとに増やす。 */
internal sealed interface FtutterScreen {
    data object Boards : FtutterScreen
    data class Catalog(val boardId: String) : FtutterScreen
    data class Thread(val boardId: String, val ref: FtutterThreadRef, val back: FtutterScreen) : FtutterScreen
    data class HiddenAndNg(val back: FtutterScreen) : FtutterScreen
    data class Settings(val back: FtutterScreen) : FtutterScreen
}

/**
 * The slide of a screen change: boards → catalog → thread → settings go deeper. In two panes the catalog and the thread are
 * one screen (they are drawn by the same call; re-audit L27), and the MIX does not slide. One id for every thread and every
 * catalog: another thread (a tab) or board keeps the screen as before, without a slide.
 */
internal fun ftutterTransitionScreen(screen: FtutterScreen, twoPane: Boolean, mixOpen: Boolean): com.valoser.futacha.shared.ui.PushPopScreen<FtutterScreen> =
    when (screen) {
        FtutterScreen.Boards -> com.valoser.futacha.shared.ui.PushPopScreen(if (mixOpen) "mix" else "boards", if (mixOpen) -1 else 0, screen)
        is FtutterScreen.Catalog ->
            if (twoPane) com.valoser.futacha.shared.ui.PushPopScreen("two-pane", 1, screen)
            else com.valoser.futacha.shared.ui.PushPopScreen("catalog", 1, screen)
        is FtutterScreen.Thread ->
            if (twoPane) com.valoser.futacha.shared.ui.PushPopScreen("two-pane", 1, screen)
            else com.valoser.futacha.shared.ui.PushPopScreen("thread", 2, screen)
        is FtutterScreen.HiddenAndNg -> com.valoser.futacha.shared.ui.PushPopScreen("hidden-ng", 3, screen)
        is FtutterScreen.Settings -> com.valoser.futacha.shared.ui.PushPopScreen("settings", 3, screen)
    }

internal const val FTUTTER_HANDWRITING_COPY_FAILURE = "手書き画像のコピーを保存できませんでした（添付はそのままです）"

/** AI 操作はこのモードでは動かさない。答えにはこのモードの名前を出す（L120。以前はふたばー風の文を流用していた）。 */
internal fun ftutterAiUnsupportedNotice(command: com.valoser.futacha.shared.ai.FutachaAiCommand): String =
    "「${command.action.label}」はふたったー風モードでは使えません。ふたちゃモードで実行してください"

/**
 * ふたったー風モードの画面の根。
 *
 * 第3段階まで：板一覧・カタログ・スレッド。タブ・書き込み等は後の段階で足す
 * （docs/ftutter-mode-implementation-plan-2026-10-13.md）。
 */
@Composable
internal fun FtutterApp(data: FtutterAppData, actions: FtutterAppActions, parts: FtutterAppParts) {
    FtutterAppContent(
        boards = data.boards,
        history = data.history,
        repository = parts.repository,
        stateStore = parts.stateStore,
        preferences = data.preferences,
        ngRules = data.ngRules,
        mediaServices = parts.mediaServices,
        autoSavedThreadRepository = parts.autoSavedThreadRepository,
        appVersion = data.appVersion,
        initialThreadDeepLink = data.initialThreadDeepLink,
        onThreadDeepLinkConsumed = actions.onThreadDeepLinkConsumed,
        initialBoardDeepLink = data.initialBoardDeepLink,
        onBoardDeepLinkConsumed = actions.onBoardDeepLinkConsumed,
        onWatchAlertSettingChangeRequested = actions.onWatchAlertSettingChangeRequested,
        externalNotice = data.externalNotice,
        onExternalNoticeShown = actions.onExternalNoticeShown,
        onArchiveReportEnqueued = actions.onArchiveReportEnqueued,
        onArchiveReportEnabledChanged = actions.onArchiveReportEnabledChanged,
        aiInbox = parts.aiInbox,
        mediaHost = parts.mediaHost,
        onRefreshHistory = actions.onRefreshHistory,
        savePreference = actions.savePreference,
        editPreference = actions.editPreference,
        editPreferenceNow = actions.editPreferenceNow,
        importPreferences = actions.importPreferences,
    )
}

/** [FtutterApp]'s screen, its arguments taken out of the holders (the body is as it was before 7-2). */
@Composable
private fun FtutterAppContent(
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    repository: BoardRepository,
    stateStore: AppStateStore,
    preferences: Map<String, String>,
    ngRules: List<ClassicNgRule>,
    mediaServices: FutaberMediaServices?,
    autoSavedThreadRepository: SavedThreadRepository?,
    appVersion: String,
    initialThreadDeepLink: String?,
    onThreadDeepLinkConsumed: (String) -> Unit,
    initialBoardDeepLink: String?,
    onBoardDeepLinkConsumed: (String) -> Unit,
    onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)?,
    externalNotice: String?,
    onExternalNoticeShown: () -> Unit,
    onArchiveReportEnqueued: ((Int) -> Unit)?,
    onArchiveReportEnabledChanged: (Boolean) -> Unit,
    aiInbox: FutaberAiInbox?,
    mediaHost: @Composable (@Composable () -> Unit) -> Unit,
    onRefreshHistory: suspend () -> Unit,
    savePreference: (String, String, (FtutterStoredWrite) -> Unit) -> Unit,
    /** 保存されている値に変更を当てる（監査M2）。変換が null なら書かない。書けたかどうかを答える。 */
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit, (FtutterStoredWrite) -> Unit) -> Unit,
    editPreferenceNow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite,
    /** Writes an import's settings in turn with the other writes (re-audit L28); null writes them directly as before. */
    importPreferences: (suspend (Map<String, com.valoser.futacha.shared.classic.StoredEdit>) -> Unit)? = null
) {
    val design = remember(preferences) { parseFtutterDesign(preferences) }
    val appNavigation = remember {
        FtutterAppNavigationState(
            screenInitial = FtutterScreen.Boards,
            lastCatalogBoardIdInitial = preferences[FtutterKeys.LAST_BOARD].orEmpty(),
        )
    }
    var screen by appNavigation.screenState
    // 同じ文の通知が続いても、出し直して時間を数え直す（監査L7：同じ文字列では前の4秒のまま消えていた）。
    val noticeHolder = remember { FtutterNoticeHolder() }
    var notice by noticeHolder
    // 保存の入口：1つの設定の上限（2万字）を超える値は送らず、保存できなかったことを知らせる（監査A9。以前はストアの
    // 例外がログに出るだけで、「登録しました」と出たまま保存されていなかった）。このモードの保存はすべてここを通る。
    // 書けなかった保存は、ログだけでなく画面にも伝える（以前は onFailure がログに出すだけだった）。
    val toldIfNotWritten: (FtutterStoredWrite) -> Unit = { answer -> if (answer == FtutterStoredWrite.Failed) notice = FTUTTER_SAVE_FAILED_NOTICE }
    val storeSave = savePreference
    @Suppress("NAME_SHADOWING")
    val savePreference: (String, String) -> Unit = { key, value ->
        if (com.valoser.futacha.shared.classic.isValidCompatPreference(key, value)) storeSave(key, value, toldIfNotWritten)
        else notice = FTUTTER_SAVE_REFUSED_NOTICE
    }
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    /** Settings chosen by one OK: written together, so either all of them hold or none does. */
    val savePreferencesTogether: FtutterSaveTogether = { values, onSaved ->
        val importer = importPreferences
        if (importer == null) { values.forEach { (key, value) -> savePreference(key, value) }; onSaved() } else lastingWork.launch {
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                importer(values.mapValues { (_, value) -> { _: String? -> com.valoser.futacha.shared.classic.StoredRewrite.replacing(value) } })
                onSaved()
            }.onFailure { failure ->
                com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to save settings together", failure)
                notice = FTUTTER_SAVE_FAILED_NOTICE
            }
        }
    }
    val storeEdit = editPreference
    /**
     * As editPreference, and [onAnswer] hears whether it was written. A notice of the change is shown there, once it is
     * [FtutterStoredWrite.Written], never in the transform (which runs before the write: NoticeAfterTheWriteArchitectureTest).
     */
    val editPreferenceAnswering: (String, com.valoser.futacha.shared.classic.StoredEdit, (FtutterStoredWrite) -> Unit) -> Unit = { key, transform, onAnswer ->
        storeEdit(key, { stored ->
            transform(stored)?.let { rewrite ->
                if (com.valoser.futacha.shared.classic.isValidCompatPreference(key, rewrite.value)) rewrite else {
                    notice = FTUTTER_SAVE_REFUSED_NOTICE
                    null
                }
            }
        }) { answer -> toldIfNotWritten(answer); onAnswer(answer) }
    }
    @Suppress("NAME_SHADOWING")
    val editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit = { key, transform ->
        editPreferenceAnswering(key, transform) {}
    }

    val storeEditNow = editPreferenceNow
    @Suppress("NAME_SHADOWING")
    val editPreferenceNow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite = { key, transform ->
        var refused = false
        val written = storeEditNow(key) { stored ->
            transform(stored)?.let { rewrite ->
                if (com.valoser.futacha.shared.classic.isValidCompatPreference(key, rewrite.value)) rewrite else {
                    notice = FTUTTER_SAVE_REFUSED_NOTICE
                    refused = true
                    null
                }
            }
        }
        if (refused) FtutterStoredWrite.Refused else written
    }

    // AI commands: this stage runs none of them, so every one is answered (left alone they would pile up and replay).
    val currentInbox by rememberUpdatedState(aiInbox)
    DisposableEffect(aiInbox) {
        currentInbox?.runner = { command -> notice = ftutterAiUnsupportedNotice(command) }
        onDispose { currentInbox?.runner = null }
    }
    LaunchedEffect(externalNotice) {
        val text = externalNotice ?: return@LaunchedEffect
        notice = text
        onExternalNoticeShown()
    }
    noticeHolder.HidesAfterShown()

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val openUrl = rememberFtutterUrlLauncher(preferences)
    val catalogHolder = remember { FtutterCatalogHolder() }
    val threadMemory = remember { FtutterThreadMemory() }
    // スレ画面・タブ帯より長く持つもの（再監査M3）：送信・過去ログ取得の受け皿と、タブ帯の位置。
    val threadActions = remember(lastingWork) { FtutterThreadActions(lastingWork) }
    // タブと対になる履歴の書き込みは、すぐに始めて取り消されない形で最後まで書く（L152：書き込みの途中で画面が作り直される・
    // モードを切り替えると[scope]と一緒に取り消され、履歴の行が入らないまま、次にこのモードを開いた時の整理でそのタブが
    // 「履歴に無いタブ」として閉じられた）。
    fun launchLasting(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        lastingWork.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { block() }
        }
    }
    // Plan B7a: the tab bar is a view of the shared tabs (their order under this mode's mark, the ★ as protection). This
    // mode's old rows (`compat.ftutter.tabs` / `protected`) are only read for the threads with no shared place and the
    // tabs the migration stage has not taken in yet.
    val tabStore = mediaServices?.store
    val sharedTabSource = remember(tabStore) { tabStore?.tabs?.shownSiteTabs() ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
    val sharedTabs by sharedTabSource.collectAsStateWithLifecycle(emptyList())
    val tabViewSource = remember(tabStore) { tabStore?.tabViews ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
    val allTabViews by tabViewSource.collectAsStateWithLifecycle(emptyList())
    val migrationsSettled by (tabStore?.sharedMigrationsSettled ?: remember { kotlinx.coroutines.flow.MutableStateFlow(true) }).collectAsStateWithLifecycle()
    var consumedTabs by remember(tabStore) { mutableStateOf<Set<String>?>(if (tabStore == null) emptySet() else null) }
    LaunchedEffect(tabStore, migrationsSettled, preferences[FtutterKeys.TABS]) {
        val store = tabStore ?: return@LaunchedEffect
        if (!migrationsSettled) return@LaunchedEffect
        try {
            val data = store.loadSharedData()
            consumedTabs = ftutterConsumedTabs(data)
            data[FTUTTER_TABS_UNSTARRED_KEY]?.toIntOrNull()?.takeIf { it > 0 }?.let { count ->
                store.saveSharedData(mapOf(FTUTTER_TABS_UNSTARRED_KEY to null))
                notice = ftutterUnstarredNotice(count)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to read the tab migration record", error)
        }
    }
    val tabSnapshot = remember(sharedTabs, allTabViews, preferences[FtutterKeys.TABS], preferences[FtutterKeys.PROTECTED], consumedTabs) {
        ftutterTabSnapshot(sharedTabs, allTabViews, parseFtutterTabs(preferences).urls, parseFtutterProtected(preferences), consumedTabs)
    }
    val latestHistoryForTabs by rememberUpdatedState(history)
    val latestBoardsState = rememberUpdatedState(boards)
    // The writer is kept with the store: its row edits go through the newest composition's edit.
    val latestEditPreferenceNow by rememberUpdatedState(editPreferenceNow)
    val tabWriter = remember(tabStore) {
        FtutterStoreTabWriter(
            store = tabStore,
            boards = { latestBoardsState.value },
            history = { latestHistoryForTabs },
            editRow = { key, transform ->
                latestEditPreferenceNow(key) { stored ->
                    val read = com.valoser.futacha.shared.classic.ftutter.readFtutterList(stored)
                    com.valoser.futacha.shared.classic.StoredRewrite.from(read, encodeFtutterList(transform(read.items)))
                }
            },
            notice = { notice = it }
        )
    }
    val tabState = remember(tabWriter) {
        FtutterTabState(tabSnapshot, preferences[FtutterKeys.OPENING]?.let(::ftutterCanonicalThreadUrl).orEmpty(), tabWriter) { block ->
            lastingWork.launch {
                try {
                    block()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to write the tabs", error)
                    notice = "タブを保存できませんでした"
                }
            }
        }
    }
    LaunchedEffect(tabState, tabSnapshot) { tabState.sync(tabSnapshot) }
    // Every write done: show the stores' newest snapshot a little later (the write's own snapshot may not have come yet).
    LaunchedEffect(tabState, tabState.settledWrites) {
        if (tabState.settledWrites == 0) return@LaunchedEffect
        delay(300)
        tabState.showLatest()
    }
    // The open tab is this mode's own row (`compat.ftutter.opening`): it is not a shared tab's property.
    val heldOpening = tabState.opening
    LaunchedEffect(tabState, heldOpening) {
        if (heldOpening.isNotEmpty() && preferences[FtutterKeys.OPENING] != heldOpening) savePreference(FtutterKeys.OPENING, heldOpening)
    }
    // B4: the shown tab is held from the shared tab trim while this mode is on screen.
    DisposableEffect(tabStore, heldOpening) {
        val store = tabStore
        val key = ftutterHeldTabKey(heldOpening)
        store?.setScreenHeldTabs(com.valoser.futacha.shared.mode.ExperienceProfile.FTUTTER, setOfNotNull(key))
        onDispose { store?.setScreenHeldTabs(com.valoser.futacha.shared.mode.ExperienceProfile.FTUTTER, emptySet()) }
    }
    val tabStripState = androidx.compose.foundation.lazy.rememberLazyListState()
    val mockRepository = remember { com.valoser.futacha.shared.repo.mock.FakeBoardRepository() }
    // スレッドは、ふたちゃ・ふたばー風と同じ共有の層を通す（キャッシュサーバーの設定、長いスレッドの欠けの補完）。
    val threadRepository = remember(repository, mediaServices?.store, mediaServices?.httpClient) {
        mediaServices?.let { com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository(repository, it.store, it.httpClient) } ?: repository
    }
    val httpClient = mediaServices?.httpClient
    // 「板一覧から一括追加」：公式の板一覧（ふたちゃ・ふたばー風と同じ取得）から、未登録の板を足す。
    val bulkAddBoards: (suspend () -> Result<Int>)? = httpClient?.let { client ->
        {
            try {
                val discovered = com.valoser.futacha.shared.ui.toshiaki.fetchDefaultCompatBoardsFromMenu(
                    client, com.valoser.futacha.shared.classic.modernBoardsToCompatibility(boards)
                ).getOrThrow()
                var added = 0
                val saved = stateStore.updateBoards { current ->
                    val next = com.valoser.futacha.shared.ui.futaber.futaberAddDiscoveredBoards(current, discovered.map { it.name to it.originalUrl })
                    added = next.size - current.size
                    next
                }
                // A count is reported only for boards that were saved.
                if (saved) Result.success(added) else Result.failure(IllegalStateException("The added boards could not be saved"))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
        }
    }
    // Not saved (the board list's edits: order, pin, name, delete): the list stays as it was, and the person is told.
    val editBoards: ((List<BoardSummary>) -> List<BoardSummary>) -> Unit = { transform ->
        scope.launch { if (!stateStore.updateBoards(transform)) notice = FTUTTER_BOARDS_NOT_SAVED_NOTICE }
    }
    // As editBoards, telling [onSaved] whether the change was saved (adding a board says so only when it was).
    val saveBoards: ((List<BoardSummary>) -> List<BoardSummary>, (Boolean) -> Unit) -> Unit = { transform, onSaved ->
        scope.launch { onSaved(stateStore.updateBoards(transform)) }
    }
    var mixId by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    LaunchedEffect(com.valoser.futacha.shared.site.MixAvailability.enabled) {
        if (!com.valoser.futacha.shared.site.MixAvailability.enabled) mixId = null
    }
    var lastCatalogBoardId by appNavigation.lastCatalogBoardIdState
    // Whether the screen is drawn in two panes now (set by the layout; audit C8).
    var twoPaneNow by appNavigation.twoPaneNowState
    fun openCatalog(board: BoardSummary, tabMove: Boolean = false) {
        mixId = null
        catalogHolder.openBoard(board.id, tabMove,
            preferences.ftutterBool(FtutterKeys.REFRESH_ON_TAB_MOVE_CATALOG, false))
        savePreference(FtutterKeys.LAST_BOARD, board.id)
        // Two panes with this board's open tab beside the catalog: the catalog opening would put that same thread back
        // at once (M21), so the thread pane is kept instead of being closed and built again (audit C8).
        val shown = screen
        if (shown is FtutterScreen.Thread && ftutterTwoPaneKeepsThread(twoPaneNow, shown.boardId, board.id,
                ftutterTwoPaneReopenId(tabState.opening, tabState.urls, board), shown.ref.threadId)) {
            lastCatalogBoardId = board.id
            return
        }
        screen = FtutterScreen.Catalog(board.id)
    }
    // 統計（端末の中だけ）。
    fun countStat(key: String) {
        editPreference(key) { stored -> com.valoser.futacha.shared.classic.StoredRewrite.replacing(ftutterIncrementedCount(stored)) }
    }
    val selfPostMap by stateStore.selfPostIdentifiersByThread.collectAsStateWithLifecycle(emptyMap<String, List<String>>())
    // スレッドを開くと履歴の先頭へ（原作：開く・個別に更新するたびに先頭へ移る）。閲覧時刻は開いた時だけ書く。
    // [startAtTop]: an opening from the catalog, the history or a link (the extension 「スレッドを先頭から開く」 then shows the
    // first post); moving between tabs passes false and keeps the place.
    fun openThread(board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean = true, startAtTop: Boolean = true) {
        if (back != FtutterScreen.Boards) mixId = null
        val openingUrl = ftutterCanonicalThreadUrl(ftutterThreadUrl(board, ref.threadId))
        val baseline = parseFtutterReadCounts(preferences[FtutterKeys.READ_COUNTS])[openingUrl]?.let(::ftutterPostsReadFromStored)
        val viewed = com.valoser.futacha.shared.ui.futaber.findFutaberHistoryEntry(history, board, ref.threadId)?.lastViewedSnapshot
        threadMemory.open(openingUrl, refreshOnOpen, baseline,
            ftutterReadBoundaryId(preferences[FTUTTER_READ_BOUNDARIES_KEY], openingUrl, baseline)
                ?: viewed?.lastPostId?.takeIf { viewed.postCount == baseline },
            startAtTop = startAtTop)
        screen = FtutterScreen.Thread(board.id, ref, back)
        countStat(FtutterKeys.STATS_OPENED)
        val url = ftutterCanonicalThreadUrl(ftutterThreadUrl(board, ref.threadId))
        tabState.open(url, FtutterTabSeed(ref.title, ref.thumbnailUrl, ref.catalogReplyCount))
        val existing = com.valoser.futacha.shared.ui.futaber.findFutaberHistoryEntry(history, board, ref.threadId)
        val opened = com.valoser.futacha.shared.ui.futaber.buildFutaberOpenHistoryEntry(
            existing = existing,
            board = board,
            ref = com.valoser.futacha.shared.ui.futaber.FutaberThreadRef(
                boardId = board.id, threadId = ref.threadId, title = ref.title,
                thumbnailUrl = ref.thumbnailUrl, replyCount = ref.catalogReplyCount
            ),
            nowEpochMillis = kotlin.time.Clock.System.now().toEpochMilliseconds()
        )
        // Asked now: a deletion made before the write below lands wins over it.
        val request = stateStore.askHistoryOpen(opened.threadId, opened.boardId, opened.boardUrl)
        launchLasting {
            try {
                // Each outcome is logged by the store; the screen shows the thread whatever was written.
                val _ = stateStore.prependOrReplaceHistoryEntry(opened, request)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to record history", error)
            }
        }
    }
    val appDialogs = remember { FtutterAppDialogState() }
    var aimogeCalendarOpen by appDialogs.aimogeCalendarOpenState
    // The MIX stays chosen while a thread opened from it is read: Back returns to the board list, which shows it again.
    val mixStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val confirmMixMembers = com.valoser.futacha.shared.ui.board.mix.rememberMixR18Confirmation(mediaServices?.store)
    if (aimogeCalendarOpen) {
        com.valoser.futacha.shared.ui.aimoge.AimogeEventCalendarDialog(
            onOpenThread = { row ->
                val target = com.valoser.futacha.shared.ui.aimoge.aimogeCalendarBoardIn(boards, row)
                val threadId = row.threadId
                if (target == null || threadId == null) {
                    notice = "この板（/${row.slug}/）は登録していません。板追加から登録してください"
                } else {
                    aimogeCalendarOpen = false
                    openThread(target, FtutterThreadRef(target.id, threadId, title = row.title), FtutterScreen.Boards)
                }
            },
            onDismiss = { aimogeCalendarOpen = false }
        )
    }
    // アプリ内で開くスレッドURL（本文のリンク、URLから開く）。登録していない板は開けない。
    fun openThreadUrl(url: String, back: FtutterScreen) {
        val threadId = ftutterThreadIdFromUrl(url)
        val target = ftutterBoardForUrl(boards, url)
        when {
            target == null -> notice = "登録していない板です"
            threadId == null -> openCatalog(target)
            else -> openThread(target, FtutterThreadRef(target.id, threadId, title = ""), back)
        }
    }

    // Browser links, single-thread notifications and watch-to-phone requests use this same entry.
    // RuntimeHost waits for stored boards/history before composing this app, so an empty list is
    // a loaded empty list. Handle it with a notice too, rather than leaving the link pending forever.
    // Key only by the request: later preference/board/history updates must not reopen it.
    // A post going out ends before the screen changes, as in the other modes; the link is then opened with the boards
    // and the screen as they are after the wait.
    val postingInFlight = com.valoser.futacha.shared.ui.LocalPostingInFlight.current
    val openThreadLink by rememberUpdatedState { raw: String ->
        when (val link = ftutterResolveThreadLink(raw, boards)) {
            FtutterThreadLink.Unparsed -> notice = "スレッドURLを解釈できませんでした"
            FtutterThreadLink.UnknownBoard -> notice = "登録していない板です"
            is FtutterThreadLink.Open -> {
                val target = link.board
                openCatalog(target)
                openThread(target, FtutterThreadRef(target.id, link.threadId, title = ""), FtutterScreen.Catalog(target.id))
            }
        }
        onThreadDeepLinkConsumed(raw)
    }
    val openBoardLink by rememberUpdatedState { raw: String ->
        when (val link = ftutterResolveBoardLink(raw, boards)) {
            FtutterBoardLink.Unparsed -> notice = "板URLを解釈できませんでした"
            FtutterBoardLink.UnknownBoard -> notice = "登録していない板です"
            is FtutterBoardLink.Open -> openCatalog(link.board)
        }
        onBoardDeepLinkConsumed(raw)
    }
    // A link from outside opens only while the person made no move since (ScreenMoves); it is used up either way.
    val threadDeepLinkConsumed by rememberUpdatedState(onThreadDeepLinkConsumed)
    val boardDeepLinkConsumed by rememberUpdatedState(onBoardDeepLinkConsumed)
    LaunchedEffect(initialThreadDeepLink) {
        val raw = initialThreadDeepLink ?: return@LaunchedEffect
        val move = appNavigation.moves.sinceNow()
        postingInFlight?.awaitIdle()
        if (!appNavigation.moves.showIfLatest(move) { openThreadLink(raw) }) threadDeepLinkConsumed(raw)
    }
    LaunchedEffect(initialBoardDeepLink) {
        val raw = initialBoardDeepLink ?: return@LaunchedEffect
        val move = appNavigation.moves.sinceNow()
        postingInFlight?.awaitIdle()
        if (!appNavigation.moves.showIfLatest(move) { openBoardLink(raw) }) boardDeepLinkConsumed(raw)
    }

    // ---- 拡張機能（既定OFF） ----
    // 他モードと共有のNG（画像NGのルールを含む）。下の`ngRules`（このモードのNG）と名前が重なるので先に取っておく。
    val compatNgRules = ngRules
    val extensions = remember(preferences) { parseFtutterExtensions(preferences) }
    val commonNgOn = FtutterExtension.COMMON_NG in extensions
    val sharedNgWords by stateStore.ngWords.collectAsStateWithLifecycle(emptyList())
    val sharedNgHeaders by stateStore.ngHeaders.collectAsStateWithLifecycle(emptyList())
    val sharedCatalogNgWords by stateStore.catalogNgWords.collectAsStateWithLifecycle(emptyList())

    // ---- NG・マーク・削除キー・書き込み ----
    val ngRules = remember(preferences[FtutterKeys.NG_LIST]) { parseFtutterNgList(preferences[FtutterKeys.NG_LIST]) }
    // 既定値を書かない形で保存し、それでも上限に入らなければ断って理由を出す（監査A9）。変更は保存されている一覧へ当てる
    // （監査M2。画面の一覧は保存より遅れて届くので、続けて消す・足すと1回目が戻っていた）。保存できた時だけ[savedNotice]を出す。
    val saveNgRules: FtutterNgEdit = { transform, savedNotice ->
        var written: String? = null
        editPreferenceAnswering(FtutterKeys.NG_LIST, { stored ->
            val read = readFtutterNgList(stored)
            val before = read.items
            val after = transform(before)
            val problem = ftutterNgCapacityError(after)
            when {
                after == before -> null
                problem != null -> { notice = problem; null }
                else -> {
                    // M55：原作は足した時に「abc を追加しました」と知らせる。書けた後に出す。
                    written = savedNotice ?: ftutterNgAddedNotice(before, after)
                    com.valoser.futacha.shared.classic.StoredRewrite.from(read, encodeFtutterNgListForStore(after))
                }
            }
        }) { answer -> if (answer == FtutterStoredWrite.Written) written?.let { notice = it } }
    }
    val manualMarks = remember(preferences[com.valoser.futacha.shared.classic.MANUAL_POST_MARKS_KEY]) {
        com.valoser.futacha.shared.classic.decodeManualPostMarks(preferences[com.valoser.futacha.shared.classic.MANUAL_POST_MARKS_KEY])
    }
    // 削除キー：初回に英数字8文字を作る（原作どおり。他モードの削除キーとは別に持つ）。
    val deleteKey = preferences[FtutterKeys.DELETE_KEY]?.takeIf { it.isNotBlank() }
    // D-B6 (J6)：削除キーは4モードで1つ。共有の最後に使った削除キーと同じ値にそろえる（初回は共有側が勝つ）。
    val sharedDeleteKey by stateStore.observedLastUsedDeleteKey.collectAsStateWithLifecycle(null)
    var syncedDeleteKey by appDialogs.syncedDeleteKeyState
    LaunchedEffect(deleteKey, sharedDeleteKey) {
        // Not read yet is not "no key set": nothing is written until the shared key is known (the old own key, or a new
        // one, went over the key the other modes use).
        val shared = sharedDeleteKey ?: return@LaunchedEffect
        // Agreed only once both are seen to hold it, never when the write is asked for: it may fail.
        if (deleteKey != null && deleteKey == shared) syncedDeleteKey = shared
        val plan = ftutterDeleteKeySync(deleteKey, shared, syncedDeleteKey) { ftutterGenerateDeleteKey() }
        plan.own?.let { savePreference(FtutterKeys.DELETE_KEY, it) }
        // Not stored (logged there): syncedDeleteKey stays, so the next change of either key decides again.
        plan.shared?.let { val _ = stateStore.setLastUsedDeleteKey(it) }
    }
    // シートで送信に失敗した時の添付（下書きにはファイルが残らないので、次に同じ所へ開いた時に戻す。T-B3）。
    var threadRefreshSignal by appNavigation.threadRefreshSignalState
    val pickerPreference by stateStore.attachmentPickerPreference.collectAsStateWithLifecycle(com.valoser.futacha.shared.util.AttachmentPickerPreference.MEDIA)
    val preferredFileManager by stateStore.getPreferredFileManager().collectAsStateWithLifecycle(null)
    fun repositoryFor(board: BoardSummary) = if (board.isMockBoard()) mockRepository else repository
    // 送信は、ふたちゃ・ふたばー風と同じ共有の処理（公式の送信前処理・フォームの取得・自動再送の抑止を含む）。
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun sendPost(target: FtutterPostTarget, input: FtutterPostInput): Result<String?> {
        return sendFtutterPost(
            target = target,
            input = input,
            boards = boards,
            repositoryFor = { repositoryFor(it) },
            stateStore = stateStore,
            marks = mediaServices?.store?.let { com.valoser.futacha.shared.ui.picker.PostSendMarks(it) },
        )
    }
    // 原作のバックアップ（.ftt）の取り込み：選ぶ→復号→読み替え→確認→今の設定に足す。
    var backupPlan by appDialogs.backupPlanState
    // 復号・読み替えは重い（数十MBになり得る）ので、メインスレッドの外で行い、その間は「読み込み中」を出す（取り消せる）。
    var backupLoading by appDialogs.backupLoadingState
    val pickBackup = com.valoser.futacha.shared.ui.futaber.mht.rememberFutaberMhtPickerLauncher(
        onSelected = { file ->
            backupLoading?.cancel()
            val currentBoards = boards
            val currentNg = ngRules
            val currentPreferences = preferences
            val currentHistoryOrder = tabState.historyOrder
            backupLoading = scope.launch {
                val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                try {
                    val plan = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                        val ensureActive = { job?.ensureActive(); Unit }
                        // The picked bytes are not used again: decrypted where they are, so the file is held once.
                        ftutterDecryptBackup(file.bytes, ensureActive = ensureActive, consumeInput = true)?.let { xml ->
                            ftutterBackupPlan(
                                parseFtutterPreferencesXml(xml, ensureActive), currentBoards, currentNg, currentPreferences,
                                kotlin.time.Clock.System.now().toEpochMilliseconds(), ensureActive, currentHistoryOrder
                            )
                        }
                    }
                    if (plan == null) notice = "ふたったーのバックアップとして読めませんでした" else backupPlan = plan
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (tooBig: com.valoser.futacha.shared.util.NotEnoughMemoryException) {
                    com.valoser.futacha.shared.util.Logger.w("Ftutter", "A backup of ${tooBig.neededBytes} bytes did not fit in memory")
                    notice = com.valoser.futacha.shared.util.NOT_ENOUGH_MEMORY_MESSAGE
                } catch (_: OutOfMemoryError) {
                    notice = com.valoser.futacha.shared.util.NOT_ENOUGH_MEMORY_MESSAGE
                } catch (error: Throwable) {
                    com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to read a backup", error)
                    notice = "ふたったーのバックアップとして読めませんでした"
                } finally {
                    if (backupLoading === job) backupLoading = null
                }
            }
        },
        onError = { notice = it }
    )
    fun applyBackup(plan: FtutterBackupPlan) {
        applyFtutterBackup(
            plan = plan,
            editPreferenceNow = editPreferenceNow,
            importPreferences = importPreferences,
            mediaServices = mediaServices,
            noticeRef = StateRef({ notice }, { notice = it }),
            preferences = preferences,
            savePreference = savePreference,
            scope = lastingWork,
            stateStore = stateStore,
            tabStore = tabStore,
            boards = boards,
            history = history,
        )
    }
    val sharedTabEntries = remember(sharedTabs) { sharedTabs.associate { it.canonicalUrl to it.toFtutterHistoryEntry() } }
    val tabSettings = remember(preferences) { parseFtutterTabSettings(preferences) }
    val historyByUrl = rememberFtutterHistoryByUrl(history, boards)
    // The original's 「履歴の保存数（保護したタブは除く）」 limits what this mode shows (plan B7a, Q3): the shared tabs are
    // not closed by it (the shared tab limit trims them).
    val historyOrder = remember(historyByUrl) { historyByUrl.keys.toList() }
    val historyLimit = remember(preferences) { ftutterHistoryLimit(preferences) }
    androidx.compose.runtime.SideEffect {
        tabState.historyOrder = historyOrder
        tabState.limit = historyLimit
    }
    val readCounts = remember(preferences) { parseFtutterReadCounts(preferences[FtutterKeys.READ_COUNTS]) }
    val tabUrlSet = remember(tabState.urls) { tabState.urls.toHashSet() }
    fun tabView(url: String) = FtutterTabView(
        url = url,
        entry = historyByUrl[url] ?: sharedTabEntries[url],
        numbers = ftutterTabNumbers(historyByUrl[url] ?: sharedTabEntries[url], readCounts[url]),
        protected = url in tabState.protected,
        isTab = url in tabUrlSet
    )
    // タブのURLからスレッドを開く（戻るとその板のカタログ）。ドロワーの「履歴」から開く時だけ[startAtTop]。
    fun openTabUrl(url: String, startAtTop: Boolean = false) {
        val threadId = ftutterThreadIdFromUrl(url) ?: return
        val board = ftutterBoardForUrl(boards, url)
        if (board == null) {
            notice = "登録していない板です"
            return
        }
        val entry = historyByUrl[url]
        val current = screen as? FtutterScreen.Thread
        if (current?.boardId == board.id && current.ref.threadId == threadId &&
            preferences.ftutterBool(FtutterKeys.REFRESH_ON_TAB_MOVE_THREAD, false)) threadRefreshSignal++
        openThread(board, FtutterThreadRef(board.id, threadId, entry?.title.orEmpty(), entry?.titleImageUrl.orEmpty()), ftutterTabBack(screen, mixId, board.id),
            refreshOnOpen = preferences.ftutterBool(
                FtutterKeys.REFRESH_ON_TAB_MOVE_THREAD, false), startAtTop = startAtTop)
    }
    // 開いているスレッドのタブが閉じられた時：残りがあれば同じ位置のタブへ、無ければ（設定ON）カタログへ1段だけ戻る。
    fun afterClose(before: List<String>) {
        val current = screen as? FtutterScreen.Thread ?: return
        val board = boards.firstOrNull { it.id == current.boardId } ?: return
        val url = ftutterCanonicalThreadUrl(ftutterThreadUrl(board, current.ref.threadId))
        if (url in tabState.urls || url !in before) return
        val next = ftutterNextOpening(before, tabState.urls, url)
        when {
            next != null -> openTabUrl(next)
            tabSettings.backWhenNoTab -> screen = ftutterTabBack(current, mixId, board.id)
        }
    }
    fun closeTabNow(url: String) {
        val before = tabState.urls
        tabState.close(listOf(url))
        afterClose(before)
    }
    var protectedConfirm by appDialogs.protectedConfirmState
    // 1つ閉じる時だけ、保護したタブは確認する。
    fun closeTab(url: String) {
        if (url in tabState.protected) protectedConfirm = url else closeTabNow(url)
    }
    // Closing several: only the tabs this mode shows, and never a protected one (audit M1, Q7).
    fun closeMany(targets: List<String>) {
        val shown = tabState.urls.toHashSet()
        val before = tabState.urls
        tabState.close(targets.filter { it in shown && it !in tabState.protected })
        afterClose(before)
    }
    // The record of closed tabs is shared and kept 24 hours (plan B6): this mode brings back what it closed or showed.
    var closedTabCount by appNavigation.closedTabCountState
    LaunchedEffect(tabStore, sharedTabs, tabState.settledWrites) {
        closedTabCount = try {
            (tabStore?.countClosedTabBatches(FTUTTER_TAB_PROFILE, kotlin.time.Clock.System.now().toEpochMilliseconds()) ?: 0) +
                tabState.legacyClosedCount
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            0
        }
    }
    fun restoreClosed(): String? {
        if (closedTabCount <= 0) return null
        val restoreRequest = stateStore.askHistoryReopen()
        // The write waits its turn: a thread opened meanwhile stays, and the tab comes back without being shown.
        val move = appNavigation.moves.ask()
        tabState.restore { answer ->
            val restored = when (answer) {
                is FtutterTabRestore.Back -> answer
                FtutterTabRestore.Nothing -> { notice = "戻せるタブがありません"; return@restore }
                // The failed write said so itself.
                FtutterTabRestore.NotSaved -> return@restore
            }
            val url = restored.url
            val tab = restored.tab
            if (historyByUrl[url] == null && tab != null) {
                // 履歴に無ければ履歴にも戻す（原作どおり）。題名・サムネイルは閉じた時のタブから。
                // 戻すと頼んだ時より後の削除は、戻さない（その要求は押した時に取った）。
                launchLasting {
                    // Each outcome is logged by the store; the tab comes back whatever was written.
                    val _ = runSuspendCatchingPreservingCancellation { stateStore.prependOrReplaceHistoryEntry(
                        tab.toFtutterHistoryEntry().copy(lastVisitedEpochMillis = kotlin.time.Clock.System.now().toEpochMilliseconds()),
                        restoreRequest
                    ) }
                }
            }
            val _ = appNavigation.moves.showIfLatest(move) { if (screen is FtutterScreen.Thread) openTabUrl(url) }
            notice = "タブを戻しました：" + (tab?.title?.ifBlank { tab.threadNo } ?: historyByUrl[url]?.title?.ifBlank { null } ?: url)
        }
        return "タブを戻しています"
    }
    // 履歴の行を消す：ふたちゃ・ふたばー風の削除と同じく、他モードの履歴（共有ストア。残すと次の起動の統合で戻る）、
    // 自分の書き込みの記録、自動保存した本文も消す（監査A8。以前は共有の履歴だけを消していた）。
    val importedHistoryRepository = remember(mediaServices?.fileSystem) {
        com.valoser.futacha.shared.ui.buildImportedHistoryRepository(mediaServices?.fileSystem)
    }
    fun dismissHistoryRows(entries: List<ThreadHistoryEntry>) {
        if (entries.isEmpty()) return
        lastingWork.launch {
            try {
                when (
                    val deleted = com.valoser.futacha.shared.ui.dismissHistoryEntries(
                        stateStore = stateStore,
                        autoSavedThreadRepository = autoSavedThreadRepository,
                        importedHistoryRepository = importedHistoryRepository,
                        compatibilityStore = mediaServices?.store,
                        entries = entries,
                    )
                ) {
                    com.valoser.futacha.shared.ui.HistoryDeletion.Done -> Unit
                    com.valoser.futacha.shared.ui.HistoryDeletion.NotWritten -> notice = "履歴を削除できませんでした"
                    is com.valoser.futacha.shared.ui.HistoryDeletion.SavedCopiesLeft -> {
                        deleted.failures.forEach { com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to delete the auto-saved copy", it) }
                        notice = com.valoser.futacha.shared.ui.futaber.FUTABER_AUTO_SAVE_DELETE_FAILED_NOTICE
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to delete history", error)
                notice = "履歴を削除できませんでした"
            }
        }
    }
    // 履歴とタブは独立して管理する。履歴の削除では開いているタブを閉じない。
    fun deleteHistoryUrls(urls: Collection<String>) {
        val targets = urls.toSet()
        if (targets.isEmpty()) return
        val entries = ftutterHistoryEntriesFor(history, boards, targets)
        dismissHistoryRows(entries)
    }
    // 「すべて削除」（拡張）：保護したスレッドの履歴は残す。
    fun deleteAllHistory() {
        val entries = ftutterHistoryEntriesExcept(history, boards, tabState.protected)
        dismissHistoryRows(entries)
    }
    // 「タブを全て更新」：履歴の並びは変えない（原作の pushToRireki:false）。落ちたスレには印を付ける。
    // 進み具合（済み・全件）。出ている間は「中止」で止められる（L131）。
    fun refreshAllTabs() {
        refreshAllFtutterTabs(
            boards = boards,
            mockRepository = mockRepository,
            noticeRef = StateRef({ notice }, { notice = it }),
            appNavigation = appNavigation,
            scope = scope,
            stateStore = stateStore,
            tabState = tabState,
            threadMemory = threadMemory,
            threadRepository = threadRepository,
            answers = threadActions.answers,
        )
    }
    // ドロワーはカタログ・スレッドだけ。それ以外の画面へ移ったら閉じた状態に戻す（監査A3：板一覧へ移っても開いたまま残り、
    // 次にカタログへ入るとドロワーが開いた状態で出た）。
    val drawerAvailable = screen is FtutterScreen.Catalog || screen is FtutterScreen.Thread
    // 画面の幅が変わる（回転）と作り直す：古い閉じた位置が開いた位置に近くなり、ドロワーが開いた（M22）。
    val drawerState = rememberFtutterDrawerState(drawerAvailable, androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width)
    // ドロワー「無効」では描かれないので、開く側も戻る側もそれを見る（L23：見えないドロワーが開いた扱いになり、次の戻るが空振りした）。
    val drawerUsable = drawerAvailable && tabSettings.drawerSide != FtutterDrawerSide.NONE
    val drawerShowing = drawerUsable && (drawerState.isOpen || drawerState.targetValue == androidx.compose.material3.DrawerValue.Open)
    // 戻るの順（ftutterBackStep）：ドロワー → 二画面のカタログ側の検索 → 画面を戻る。どの受け手もこの順で決めるので、
    // 受け手を登録した順（後から置いたものが先に受ける）に左右されない。
    fun handleBack(twoPane: Boolean, leave: () -> Unit) {
        when (ftutterBackStep(drawerShowing, twoPane && mixId == null && catalogHolder.paneBack != null)) {
            FtutterBackStep.CLOSE_DRAWER -> scope.launch { drawerState.close() }
            FtutterBackStep.CATALOG_PANE -> catalogHolder.paneBack?.invoke()
            FtutterBackStep.LEAVE -> leave()
        }
    }
    var drawerContent by remember(tabSettings.drawerContent) { mutableStateOf(tabSettings.drawerContent) }
    var tabDialog by appDialogs.tabDialogState
    // ドロワーの「履歴」の行の長押しメニューと、その確認・NGの登録。
    var historyMenu by appDialogs.historyMenuState
    var historyDeleteConfirm by appDialogs.historyDeleteConfirmState
    var historyDelConfirm by appDialogs.historyDelConfirmState
    var historyNgDraft by appDialogs.historyNgDraftState
    val openDrawer: () -> Unit = { if (drawerUsable) scope.launch { drawerState.open() } else notice = FTUTTER_DRAWER_DISABLED_NOTICE }
    val currentThreadUrl = (screen as? FtutterScreen.Thread)?.let { t ->
        boards.firstOrNull { it.id == t.boardId }?.let { ftutterCanonicalThreadUrl(ftutterThreadUrl(it, t.ref.threadId)) }
    }
    val tabStrip: @Composable () -> Unit = {
        if (tabSettings.showTab) {
            FtutterTabStrip(
                tabs = tabState.urls.map { tabView(it) },
                opening = currentThreadUrl,
                listState = tabStripState,
                showStatus = FtutterExtension.TAB_STATUS in extensions,
                settings = tabSettings,
                design = design,
                onOpen = rememberCallback { url: String -> openTabUrl(url) },
                onLongPress = { url -> tabDialog = url to false },
                onSwipeUp = { url -> tabState.toggleProtect(url) },
                onSwipeDown = rememberCallback { url: String -> closeTab(url) },
                onMove = if (preferences.ftutterBool(FtutterKeys.DISABLE_TAB_DRAG, false)) null else { from, to -> tabState.move(from, to) }
            )
        }
    }

    val gesture = remember(preferences) { parseFtutterGestureSettings(preferences) }
    val tablet = remember(preferences) { parseFtutterTabletSettings(preferences) }
    var toolbarEditor by appDialogs.toolbarEditorState
    // スレッドの「前へ・次へ」は隣のタブ（原作のスレッドはタブを横に並べたページ）。
    // 実行しなかった時は理由を返す（L17。メニューから選んだ時だけ知らせる）。
    fun threadGesture(action: FtutterGestureAction, current: FtutterScreen.Thread, board: BoardSummary, twoPane: Boolean): String? {
        val url = ftutterCanonicalThreadUrl(ftutterThreadUrl(board, current.ref.threadId))
        val unavailable = ftutterGestureUnavailableReason(action, isThread = true)
        when (action) {
            FtutterGestureAction.PREVIOUS -> {
                val prev = ftutterAdjacentTab(tabState.urls, url, forward = false)
                when {
                    prev != null -> openTabUrl(prev)
                    // 先頭のタブで「前へ」：二画面でなく、設定（既定ON）ならカタログへ戻る。
                    gesture.backByPreviousInThread && !twoPane -> screen = current.back
                    else -> return unavailable
                }
            }
            FtutterGestureAction.NEXT -> ftutterAdjacentTab(tabState.urls, url, forward = true)?.let { openTabUrl(it) } ?: return unavailable
            FtutterGestureAction.BACK -> screen = if (twoPane) FtutterScreen.Boards else current.back
            FtutterGestureAction.CLOSE_TAB -> closeTab(url)
            FtutterGestureAction.CLOSE_TAB_AND_BACK -> {
                // 閉じて戻る（再監査L27：閉じる処理が隣のタブを開くと、戻らずに隣のタブを見せていた）。保護したタブは
                // 確認を出すだけで、戻らない（従来どおり）。
                // 二画面では従来どおり閉じるだけ（戻る先の画面を積まない）。
                if (twoPane || url in tabState.protected) closeTab(url) else {
                    tabState.close(listOf(url))
                    screen = current.back
                }
            }
            FtutterGestureAction.REOPEN_TAB -> restoreClosed()?.let { notice = it } ?: return unavailable
            FtutterGestureAction.MOST_LEFT -> tabState.urls.firstOrNull()?.let { openTabUrl(it) } ?: return unavailable
            FtutterGestureAction.MOST_RIGHT -> tabState.urls.lastOrNull()?.let { openTabUrl(it) } ?: return unavailable
            // 左隣・右隣のタブ（追加）：先頭・末尾ではカタログへ戻らず、何もしない。
            FtutterGestureAction.LEFT_TAB, FtutterGestureAction.RIGHT_TAB ->
                ftutterAdjacentTab(tabState.urls, url, forward = action == FtutterGestureAction.RIGHT_TAB)?.let { openTabUrl(it) } ?: return unavailable
            FtutterGestureAction.REFRESH_ALL_TABS -> refreshAllTabs()
            FtutterGestureAction.OPEN_DRAWER -> if (drawerUsable) openDrawer() else return unavailable
            else -> Unit
        }
        return null
    }
    // カタログの「前へ・次へ」はお気に入りの隣の板（原作のカタログはお気に入りの板を横に並べたページ）。
    fun catalogGesture(action: FtutterGestureAction, board: BoardSummary): String? {
        val favorites = boards.filter { it.pinned }.map { it.id }
        val unavailable = ftutterGestureUnavailableReason(action, isThread = false, hasFavorites = favorites.isNotEmpty())
        when (action) {
            FtutterGestureAction.PREVIOUS, FtutterGestureAction.NEXT -> {
                when (val step = ftutterBoardStep(favorites, board.id, action == FtutterGestureAction.NEXT, gesture.backByPreviousInCatalog)) {
                    is FtutterBoardStep.To -> boards.firstOrNull { it.id == step.boardId }?.let { openCatalog(it, tabMove = true) }
                    FtutterBoardStep.Back -> screen = FtutterScreen.Boards
                    FtutterBoardStep.Stay -> return unavailable
                }
            }
            FtutterGestureAction.BACK -> screen = FtutterScreen.Boards
            // カタログで「タブを閉じる」は、最後に開いたスレッドのタブを閉じる（画面は移らない）。
            FtutterGestureAction.CLOSE_TAB, FtutterGestureAction.CLOSE_TAB_AND_BACK ->
                preferences[FtutterKeys.OPENING]?.let(::ftutterCanonicalThreadUrl)?.takeIf { it in tabState.urls }?.let { closeTab(it) }
                    ?: return unavailable
            FtutterGestureAction.REOPEN_TAB -> restoreClosed()?.let { notice = it } ?: return unavailable
            FtutterGestureAction.MOST_LEFT -> tabState.urls.firstOrNull()?.let { openTabUrl(it) } ?: return unavailable
            FtutterGestureAction.MOST_RIGHT -> tabState.urls.lastOrNull()?.let { openTabUrl(it) } ?: return unavailable
            // カタログでは、最後に開いたスレッドのタブの隣（そのタブが無ければ何もしない）。
            FtutterGestureAction.LEFT_TAB, FtutterGestureAction.RIGHT_TAB ->
                ftutterAdjacentTab(tabState.urls, preferences[FtutterKeys.OPENING]?.let(::ftutterCanonicalThreadUrl), forward = action == FtutterGestureAction.RIGHT_TAB)
                    ?.let { openTabUrl(it) } ?: return unavailable
            FtutterGestureAction.REFRESH_ALL_TABS -> refreshAllTabs()
            FtutterGestureAction.OPEN_DRAWER -> if (drawerUsable) openDrawer() else return unavailable
            else -> Unit
        }
        return null
    }

    // スレへのdel（スレの本文＝No.がスレ番号）。確認は呼ぶ側で出す。
    fun sendThreadDel(board: BoardSummary, threadId: String) {
        lastingWork.launch {
            val result = com.valoser.futacha.shared.ui.board.thread.performThreadAction {
                com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard(board.url)
                repositoryFor(board).requestDeletion(ftutterNetworkUrl(board.url), threadId, threadId, com.valoser.futacha.shared.ui.board.thread.DEFAULT_DEL_REASON_CODE)
            }
            notice = when (result) {
                is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Success -> "登録しました"
                is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Failure ->
                    com.valoser.futacha.shared.ui.board.thread.buildThreadActionFailureMessage("delに失敗しました", result.error)
            }
        }
    }

    @Composable
    fun CatalogPane(board: BoardSummary, current: FtutterScreen, columnsOverride: Int?, strip: @Composable () -> Unit) {
        FtutterCatalogPane(
            board = board,
            current = current,
            columnsOverride = columnsOverride,
            strip = strip,
            boards = boards,
            catalogGesture = rememberCallback { action: FtutterGestureAction, board: BoardSummary -> catalogGesture(action, board) },
            catalogHolder = catalogHolder,
            commonNgOn = commonNgOn,
            compatNgRules = compatNgRules,
            deleteHistoryUrls = rememberCallback { urls: Collection<String> -> deleteHistoryUrls(urls) },
            dismissHistoryRows = rememberCallback { entries: List<ThreadHistoryEntry> -> dismissHistoryRows(entries) },
            editPreference = editPreferenceAnswering,
            extensions = extensions,
            gesture = gesture,
            history = history,
            historyByUrl = historyByUrl,
            httpClient = httpClient,
            appNavigation = appNavigation,
            latestBoardsState = latestBoardsState,
            launchLasting = rememberCallback { block: suspend () -> Unit -> launchLasting(block) },
            mediaServices = mediaServices,
            mockRepository = mockRepository,
            ngRules = ngRules,
            noticeRef = StateRef({ notice }, { notice = it }),
            openCatalogFn = rememberCallback { board: BoardSummary, tabMove: Boolean -> openCatalog(board, tabMove) },
            openDrawer = openDrawer,
            openThreadFn = rememberCallback { board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean, startAtTop: Boolean -> openThread(board, ref, back, refreshOnOpen, startAtTop) },
            openThreadUrl = rememberCallback { url: String, back: FtutterScreen -> openThreadUrl(url, back) },
            appDialogs = appDialogs,
            preferences = preferences,
            repository = repository,
            saveNgRules = saveNgRules,
            savePreference = savePreference,
            scope = scope,
            sendThreadDel = rememberCallback { board: BoardSummary, threadId: String -> sendThreadDel(board, threadId) },
            sharedCatalogNgWordsRef = StateRef({ sharedCatalogNgWords }),
            stateStore = stateStore,
            tabSettings = tabSettings,
            tabState = tabState,
            tabUrlSet = tabUrlSet,
        )
    }

    @Composable
    fun ThreadPane(board: BoardSummary, current: FtutterScreen.Thread, strip: @Composable () -> Unit, twoPane: Boolean) {
        FtutterThreadPane(
            board = board,
            current = current,
            strip = strip,
            twoPane = twoPane,
            savePreferencesTogether = savePreferencesTogether,
            boards = boards,
            compatNgRules = compatNgRules,
            countStat = rememberCallback { key: String -> countStat(key) },
            deleteKey = deleteKey,
            design = design,
            editPreference = editPreference,
            extensions = extensions,
            gesture = gesture,
            handleBack = rememberCallback { twoPane: Boolean, leave: () -> Unit -> handleBack(twoPane, leave) },
            history = history,
            httpClient = httpClient,
            manualMarks = manualMarks,
            mediaServices = mediaServices,
            mockRepository = mockRepository,
            ngRules = ngRules,
            noticeRef = StateRef({ notice }, { notice = it }),
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            openDrawer = openDrawer,
            openThreadUrl = rememberCallback { url: String, back: FtutterScreen -> openThreadUrl(url, back) },
            appDialogs = appDialogs,
            preferences = preferences,
            saveNgRules = saveNgRules,
            savePreference = savePreference,
            scope = scope,
            appNavigation = appNavigation,
            selfPostMapRef = StateRef({ selfPostMap }),
            sharedNgHeadersRef = StateRef({ sharedNgHeaders }),
            sharedNgWordsRef = StateRef({ sharedNgWords }),
            stateStore = stateStore,
            tabSettings = tabSettings,
            tabWriter = tabWriter,
            threadActions = threadActions,
            threadGesture = rememberCallback { action: FtutterGestureAction, current: FtutterScreen.Thread, board: BoardSummary, twoPane: Boolean -> threadGesture(action, current, board, twoPane) },
            threadMemory = threadMemory,
            threadRepository = threadRepository,
        )
    }

    FtutterTheme(mainColor = design.mainColor, brightness = design.brightness, overrides = design.overrides, disableStretch = design.disableStretchAnimation,
        fontFamily = LocalFtutterFont.current, preferences = preferences) {
        val colors = LocalFtutterColors.current
        // iOSのホームバーの帯（Composeが描かない下端）を、下のツールバーと同じ色にする（ふたばー風と同じ仕組み。iOS以外は何もしない）。
        val historyUrls = remember(historyByUrl, tabState.protected, historyLimit) {
            ftutterLimitedHistoryUrls(historyByUrl.keys.toList(), tabState.protected, historyLimit)
        }
        FtutterMainFrame(
            // Not memoized: it calls a local composable function, and a remembered lambda would keep calling the first
            // composition's one with the values it captured then (12-12: FtutterModeInstrumentedTest lost the window focus).
            CatalogPaneFn = @DontMemoize { board, current, columnsOverride, strip -> CatalogPane(board, current, columnsOverride, strip) },
            ThreadPaneFn = @DontMemoize { board, current, strip, twoPane -> ThreadPane(board, current, strip, twoPane) },
            appDialogs = appDialogs,
            appVersion = appVersion,
            boards = boards,
            bulkAddBoards = bulkAddBoards,
            catalogHolder = catalogHolder,
            closeTabFn = rememberCallback { url: String -> closeTab(url) },
            appNavigation = appNavigation,
            colors = colors,
            commonNgOn = commonNgOn,
            confirmMixMembers = confirmMixMembers,
            deleteAllHistoryFn = rememberCallback { -> deleteAllHistory() },
            deleteHistoryUrlsFn = rememberCallback { urls: Collection<String> -> deleteHistoryUrls(urls) },
            deleteKey = deleteKey,
            design = design,
            drawerContentRef = StateRef({ drawerContent }, { drawerContent = it }),
            drawerState = drawerState,
            editBoards = editBoards,
            saveBoards = saveBoards,
            editPreference = editPreference,
            extensions = extensions,
            handleBack = rememberCallback { twoPane: Boolean, leave: () -> Unit -> handleBack(twoPane, leave) },
            history = history,
            historyByUrl = historyByUrl,
            historyUrls = historyUrls,
            httpClient = httpClient,
            mediaServices = mediaServices,
            mixIdRef = StateRef({ mixId }, { mixId = it }),
            mixStateHolder = mixStateHolder,
            ngRules = ngRules,
            noticeRef = StateRef({ notice }, { notice = it }),
            onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
            openCatalogFn = rememberCallback { board: BoardSummary, tabMove: Boolean -> openCatalog(board, tabMove) },
            openTabUrlFn = rememberCallback { url: String, startAtTop: Boolean -> openTabUrl(url, startAtTop) },
            openThreadFn = rememberCallback { board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean, startAtTop: Boolean -> openThread(board, ref, back, refreshOnOpen, startAtTop) },
            openUrl = openUrl,
            pickBackup = pickBackup,
            preferences = preferences,
            readCounts = readCounts,
            repository = repository,
            restoreClosedFn = rememberCallback { -> restoreClosed() },
            saveNgRules = saveNgRules,
            savePreference = savePreference,
            savePreferencesTogether = savePreferencesTogether,
            scope = scope,
            sharedCatalogNgWordsRef = StateRef({ sharedCatalogNgWords }),
            sharedTabEntries = sharedTabEntries,
            stateStore = stateStore,
            tabSettings = tabSettings,
            tabState = tabState,
            tabStrip = tabStrip,
            tablet = tablet,
        )
        // ドロワーが開いている間の戻るは、ドロワーを閉じる。開いた時に登録し直すので、先に置いたカタログ・スレッドの
        // 戻るより先に受ける（ふたばー風の2026-10-07監査A10と同じ直し方。以前は最初に1度だけ登録していて負けていた）。
        if (drawerShowing) BackHandler(enabled = true) { scope.launch { drawerState.close() } }
        tabDialog?.let { (url, fromDrawer) ->
            FtutterTabDialog(
                protected = url in tabState.protected,
                fromDrawer = fromDrawer,
                onDismiss = { tabDialog = null },
                onAction = { action ->
                    tabDialog = null
                    when (action) {
                        FtutterTabAction.CLOSE -> closeTab(url)
                        FtutterTabAction.PROTECT -> tabState.toggleProtect(url)
                        FtutterTabAction.REFRESH_ALL -> refreshAllTabs()
                        FtutterTabAction.CLOSE_FALLEN, FtutterTabAction.CLOSE_AFTER, FtutterTabAction.CLOSE_ALL -> {
                            closeMany(ftutterSharedDrawerCloseTargets(action, url,
                                if (fromDrawer) drawerContent else FtutterDrawerContent.TABS,
                                historyUrls, tabState.urls, emptyList(), sharedTabEntries + historyByUrl))
                        }
                    }
                }
            )
        }
        historyMenu?.let { url ->
            FtutterThumbDialog(
                hasHistory = historyByUrl[url] != null,
                pictureNg = null,
                onDismiss = { historyMenu = null },
                onAction = { action ->
                    historyMenu = null
                    val board = ftutterBoardForUrl(boards, url)
                    val title = historyByUrl[url]?.title.orEmpty()
                    when (action) {
                        FtutterThumbAction.HIDE -> {
                            var hidden: String? = null
                            editPreferenceAnswering(FtutterKeys.HIDDEN_THREADS, { stored ->
                                val read = readFtutterHiddenThreads(stored)
                                val (next, dropped) = ftutterHiddenThreadsWith(read.items, url)
                                hidden = ftutterHiddenNotice(dropped)
                                com.valoser.futacha.shared.classic.StoredRewrite.from(read, encodeFtutterList(next))
                            }) { answer -> if (answer == FtutterStoredWrite.Written) hidden?.let { notice = it } }
                        }
                        FtutterThumbAction.DELETE_HISTORY -> historyDeleteConfirm = url
                        FtutterThumbAction.ADD_TAB -> { tabState.push(url); notice = "タブに追加しました" }
                        FtutterThumbAction.DEL -> if (board == null) notice = "登録していない板です" else historyDelConfirm = url
                        FtutterThumbAction.NG_PICTURE -> Unit // not offered here: a history row keeps no address of the picture itself
                        FtutterThumbAction.PICKUP, FtutterThumbAction.NG_TITLE -> historyNgDraft = FtutterNgRule(
                            title,
                            if (action == FtutterThumbAction.PICKUP) FtutterNgType.PICKUP.stored else FtutterNgType.TITLE.stored,
                            ita = board?.let { FtutterNgBoard(it.name, it.url) }
                        )
                    }
                }
            )
        }
        historyDeleteConfirm?.let { url ->
            FtutterHistoryDeleteConfirm(historyByUrl[url]?.title.orEmpty(), onDismiss = { historyDeleteConfirm = null }) {
                historyDeleteConfirm = null
                deleteHistoryUrls(listOf(url))
            }
        }
        historyDelConfirm?.let { url ->
            FtutterConfirmDialog(
                title = "delを送りますか？",
                message = "${historyByUrl[url]?.title.orEmpty()}\n掲示板の管理側へ削除依頼（del）を送ります。",
                confirmLabel = "送る",
                onDismiss = { historyDelConfirm = null }
            ) {
                historyDelConfirm = null
                val board = ftutterBoardForUrl(boards, url)
                val threadId = ftutterThreadIdFromUrl(url)
                if (board != null && threadId != null) sendThreadDel(board, threadId)
            }
        }
        historyNgDraft?.let { draft ->
            FtutterNgDialog(
                initial = draft,
                boards = boards,
                existing = ngRules,
                onDismiss = { historyNgDraft = null },
                onRejected = { notice = it },
                onSave = { rule ->
                    historyNgDraft = null
                    saveNgRules({ it + rule }, null)
                }
            )
        }
        protectedConfirm?.let { url ->
            FtutterProtectedCloseDialog(
                onCancel = { protectedConfirm = null },
                onConfirm = { protectedConfirm = null; closeTabNow(url) }
            )
        }
        toolbarEditor?.let { kind ->
            FtutterOrderEditorHost(kind, preferences, savePreferencesTogether, onClose = { toolbarEditor = null })
        }
        if (backupLoading != null) {
            FutachaAppLockAwareWindow { androidx.compose.material3.AlertDialog(
                onDismissRequest = {},
                modifier = Modifier.testTag("ftutter-backup-loading"),
                title = { Text("読み込み中…") },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator()
                        Text("ふたったーのバックアップを読み込んでいます", modifier = Modifier.padding(start = 16.dp))
                    }
                },
                confirmButton = {},
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { backupLoading?.cancel(); backupLoading = null },
                        modifier = Modifier.testTag("ftutter-backup-loading-cancel")) { Text("キャンセル") }
                }
            ) }
        }
        backupPlan?.let { plan ->
            FutachaAppLockAwareWindow { androidx.compose.material3.AlertDialog(
                onDismissRequest = { backupPlan = null },
                modifier = Modifier.testTag("ftutter-backup-confirm"),
                title = { Text("ふたったーのバックアップを取り込みますか？") },
                // 監査L14：取り込んだ履歴は今の履歴の上に並ぶ（確認文と実際を合わせた）。
                text = { Text("${plan.summary}\n\n今の設定・板・履歴は残し、足りないものを足します（同じ設定は取り込んだ値になります）。取り込んだ履歴は、今の履歴の上に並びます。",
                    modifier = Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { backupPlan = null; applyBackup(plan) },
                        modifier = Modifier.testTag("ftutter-backup-confirm-ok")) { Text("取り込む") }
                },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { backupPlan = null }) { Text("キャンセル") } }
            ) }
        }
        FtutterPostRequestHost(
            appVersion = appVersion,
            boards = boards,
            catalogHolder = catalogHolder,
            countStat = rememberCallback { key: String -> countStat(key) },
            deleteKey = deleteKey,
            editPreference = editPreference,
            editPreferenceNow = editPreferenceNow,
            extensions = extensions,
            appDialogs = appDialogs,
            httpClient = httpClient,
            mediaServices = mediaServices,
            noticeRef = StateRef({ notice }, { notice = it }),
            openThreadFn = rememberCallback { board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean, startAtTop: Boolean -> openThread(board, ref, back, refreshOnOpen, startAtTop) },
            pickerPreferenceRef = StateRef({ pickerPreference }),
            preferences = preferences,
            preferredFileManagerRef = StateRef({ preferredFileManager }),
            repository = repository,
            savePreference = savePreference,
            scope = scope,
            lastingWork = lastingWork,
            sendPost = { target, input -> sendPost(target, input) },
            appNavigation = appNavigation,
        )
    }
}

/** タブの状態（メモリにも持ち、保存が追いつく前の続けての操作でも崩れないようにする）。閉じたタブはメモリだけ。 */
/** 落ちたスレの印（共有の履歴の`isAutoRefreshDisabled`。ふたばー風の「スレ落ちしたタブ」と同じ）。 */
internal suspend fun markFallen(stateStore: AppStateStore, boardId: String, threadId: String) {
    try {
        stateStore.updateHistory { list ->
            list.map { if (it.threadId == threadId && it.boardId == boardId) ftutterHistoryEntryMarkFallen(it) else it }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to mark a fallen thread", error)
    }
}

/** 原作の上部バー：端まで続く平らな帯。 */
@Composable
internal fun FtutterTopBar(
    title: String,
    /** 原作のスレッドの上部バー（H8）：題名の下の小さな2行目。ある時は題名とまとめて中央に小さく出す。 */
    subtitle: String? = null,
    /** 原作の形の更新の失敗：題名の代わりに「！」だけを出す。値は読み上げの理由。 */
    failed: String? = null,
    onBack: (() -> Unit)? = null,
    /** 設定「左上にドロワーを開くボタンを表示」がONの時に渡す。 */
    onOpenDrawer: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {}
) {
    val colors = LocalFtutterColors.current
    Row(
        Modifier.fillMaxWidth().background(colors.toolBar).statusBarsPadding().height(56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onOpenDrawer != null) {
            IconButton(onClick = onOpenDrawer, modifier = Modifier.testTag("ftutter-topbar-drawer")) {
                Icon(Icons.Rounded.Menu, contentDescription = "ドロワーを開く", tint = colors.onToolBar)
            }
        }
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("ftutter-back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "戻る", tint = colors.onToolBar)
            }
        } else {
            Box(Modifier.padding(start = 16.dp))
        }
        if (failed != null) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Error, contentDescription = failed, tint = colors.onToolBar,
                    modifier = Modifier.testTag("ftutter-thread-title-failed"))
            }
        } else if (subtitle != null) {
            Column(Modifier.weight(1f).padding(horizontal = 4.dp).testTag("ftutter-thread-title"), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = colors.onToolBar, fontSize = 15.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(subtitle, color = colors.onToolBar, fontSize = 12.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        } else Text(
            title,
            color = colors.onToolBar,
            fontSize = 22.sp,
            maxLines = 1,
            modifier = Modifier.weight(1f).padding(start = 8.dp)
        )
        actions()
    }
}

/** 既読の件数を覚えておくスレッドの数（原作の履歴の上限200に合わせる）。 */
/**
 * 他モードの「del＋レスNG」（URL範囲のレス番号NG）。ルールが変わった時だけ作る（L25：設定の保存で画面が組み直されるたびに、
 * URLの正規化つきの走査と新しいリストが作られ、受け手の再合成も省けなかった）。
 */
@Composable
internal fun rememberFtutterReportedPostNgRules(compatNgRules: List<ClassicNgRule>): List<ClassicNgRule> =
    remember(compatNgRules) {
        compatNgRules.filter {
            it.kind == com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_POST_NO &&
                com.valoser.futacha.shared.classic.classicPostNgScopeBoardKey(it.scopeKey) != null
        }
    }

/** 既読の記録を優先して残すスレ：今のタブと保護したスレ（L129）。 */
internal fun ftutterReadRecordsToKeep(preferences: Map<String, String>): Set<String> =
    parseFtutterTabs(preferences).urls.toHashSet().apply { addAll(parseFtutterProtected(preferences)) }

/** 下に出す通知。同じ文でも、出すたびに[serial]が増える（監査L7）。 */
internal class FtutterNoticeHolder {
    private var text by mutableStateOf<String?>(null)
    var serial by mutableIntStateOf(0)
        private set

    operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): String? = text

    operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String?) {
        text = value
        if (value != null) serial++
    }

    /** Hides the notice [FTUTTER_NOTICE_MILLIS] after it was last set (again), as the screen and the drawer both did. */
    @Composable
    fun HidesAfterShown() {
        com.valoser.futacha.shared.ui.board.HideNoticeAfter(serial, FTUTTER_NOTICE_MILLIS, { text != null }) { text = null }
    }
}

/** How long a notice of this mode stays (the screen's and the drawer's). */
internal const val FTUTTER_NOTICE_MILLIS = 4_000L

internal const val FTUTTER_BOARDS_NOT_SAVED_NOTICE = "板の変更を保存できませんでした"
