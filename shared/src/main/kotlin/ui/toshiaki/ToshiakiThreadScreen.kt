@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.rememberUnmeteredNetwork
import com.valoser.futacha.shared.util.neighborOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.ui.TabStripScale
import com.valoser.futacha.shared.util.CuttableSavedText
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import coil3.compose.LocalPlatformContext
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicBoardDefaultText
import com.valoser.futacha.shared.classic.classicBoardDefaultNamePreferenceKey
import com.valoser.futacha.shared.classic.classicBoardDefaultSubjectPreferenceKey
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHeaderExtractionKind
import com.valoser.futacha.shared.classic.ClassicHeaderTapTarget
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicOwnPostPreferencePrefix
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.classic.ClassicThreadNgFilterCacheHolder
import com.valoser.futacha.shared.classic.classicHeaderTapTarget
import com.valoser.futacha.shared.classic.classicHeaderText
import com.valoser.futacha.shared.classic.classicPosterIdentityProgressByPost
import com.valoser.futacha.shared.classic.ClassicPosterIdentityProgress
import com.valoser.futacha.shared.classic.classicThreadFooterLabel
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.audio.TextSpeaker
import com.valoser.futacha.shared.audio.createTextSpeaker
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.util.ThreadDrawerBackGestureHandler
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
internal fun ToshiakiThreadScreen(
    data: ToshiakiThreadScreenData,
    actions: ToshiakiThreadScreenActions,
    parts: ToshiakiThreadScreenParts,
) {
    ToshiakiThreadScreenContent(
        stateStore = parts.stateStore,
        tab = data.tab,
        tabProtected = data.tabProtected,
        tabs = data.tabs,
        isDrawerOpen = data.isDrawerOpen,
        onDrawerGestureAvailabilityChanged = actions.onDrawerGestureAvailabilityChanged,
        repository = parts.repository,
        httpClient = parts.httpClient,
        cookieRepository = parts.cookieRepository,
        toolbarRefreshToken = data.toolbarRefreshToken,
        initialToolbarItems = data.initialToolbarItems,
        threadRefreshToken = data.threadRefreshToken,
        postRefreshRequested = actions.postRefreshRequested,
        onPostRefreshed = actions.onPostRefreshed,
        reloadOnOpenSuppressed = data.reloadOnOpenSuppressed,
        openingVisit = data.openingVisit,
        archiveBaseUrl = data.archiveBaseUrl,
        archiveSearchHistory = data.archiveSearchHistory,
        archiveSearchNoticeHidden = data.archiveSearchNoticeHidden,
        localHistory = data.localHistory,
        fileSystem = parts.fileSystem,
        longRunningScope = parts.longRunningScope,
        pageSaves = parts.pageSaves,
        onSaveNotice = actions.onSaveNotice,
        store = parts.store,
        preferences = data.preferences,
        ngRules = data.ngRules,
        commonNgRules = data.commonNgRules,
        onOpenCommonNg = actions.onOpenCommonNg,
        selectorOpen = data.selectorOpen,
        selectorPresentation = data.selectorPresentation,
        platformAiCommand = data.platformAiCommand,
        onPlatformAiCommandConsumed = actions.onPlatformAiCommandConsumed,
        scrollToBottomRequest = data.scrollToBottomRequest,
        onToggleSelector = actions.onToggleSelector,
        onSelectTab = actions.onSelectTab,
        onPersistScrollAnchor = actions.onPersistScrollAnchor,
        onScrollAnchorObserved = actions.onScrollAnchorObserved,
        onCloseTab = actions.onCloseTab,
        onOpenDrawer = actions.onOpenDrawer,
        onCloseDrawer = actions.onCloseDrawer,
        onCheckUpdates = actions.onCheckUpdates,
        onOpenSettings = actions.onOpenSettings,
        onOpenDisplayOptions = actions.onOpenDisplayOptions,
        onOpenHelp = actions.onOpenHelp,
        onToolbarEdit = actions.onToolbarEdit,
        onOpenPost = actions.onOpenPost,
        onOpenPostWithText = actions.onOpenPostWithText,
        onQuickReply = actions.onQuickReply,
        onOpenGallery = actions.onOpenGallery,
        onOpenViewer = actions.onOpenViewer,
        onOpenSingleViewer = actions.onOpenSingleViewer,
        onOpenInlineUrl = actions.onOpenInlineUrl,
        canUndoClose = data.canUndoClose,
        onUndoClose = actions.onUndoClose,
        onArchiveReportEnqueued = actions.onArchiveReportEnqueued,
        onOpenArchiveItem = actions.onOpenArchiveItem,
        onBack = actions.onBack,
    )
}

/** [ToshiakiThreadScreen]'s screen, its arguments taken out of the holders (the body is as it was before 7-2). */
@Composable
private fun ToshiakiThreadScreenContent(
    stateStore: AppStateStore?,
    tab: ClassicTab,
    tabProtected: Boolean,
    tabs: List<ClassicTab>,
    isDrawerOpen: Boolean = false,
    onDrawerGestureAvailabilityChanged: (Boolean) -> Unit,
    repository: BoardRepository?,
    httpClient: FutachaHttp?,
    cookieRepository: CookieRepository?,
    toolbarRefreshToken: Long = 0L,
    initialToolbarItems: List<ClassicToolbarItem>? = null,
    threadRefreshToken: Long = 0L,
    postRefreshRequested: () -> Boolean = { false },
    onPostRefreshed: () -> Unit = {},
    /** Shown again after one of this thread's own child screens closed: "スレッドを開いた時に更新" does not apply. */
    reloadOnOpenSuppressed: Boolean = false,
    openingVisit: com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit,
    archiveBaseUrl: String?,
    archiveSearchHistory: List<String>,
    archiveSearchNoticeHidden: Boolean,
    localHistory: List<ClassicHistoryEntry>,
    fileSystem: FileSystem?,
    longRunningScope: com.valoser.futacha.shared.ui.LastingWork,
    /** The thread save running in the workspace, shown again when its thread comes back (L48). */
    pageSaves: ToshiakiPageSaves,
    onSaveNotice: (String) -> Unit,
    store: ClassicStore,
    preferences: Map<String, String>,
    ngRules: List<ClassicNgRule>,
    /** The common NG lists as filter-only rules (empty unless applied); never listed or counted. */
    commonNgRules: List<ClassicNgRule> = emptyList(),
    /** Opens the common NG lists; null (no shared store) leaves the NG menu as it is. */
    onOpenCommonNg: (() -> Unit)? = null,
    selectorOpen: Boolean,
    selectorPresentation: SelectorPresentation,
    platformAiCommand: FutachaAiCommand? = null,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    scrollToBottomRequest: Long?,
    onToggleSelector: () -> Unit,
    onSelectTab: (ClassicTab) -> Unit,
    onPersistScrollAnchor: (String, ScrollAnchor) -> Unit,
    onScrollAnchorObserved: (String, ScrollAnchor) -> Unit,
    onCloseTab: (ClassicTab) -> Unit,
    onOpenDrawer: () -> Unit,
    onCloseDrawer: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDisplayOptions: () -> Unit,
    onOpenHelp: () -> Unit,
    onToolbarEdit: () -> Unit,
    onOpenPost: () -> Unit,
    onOpenPostWithText: (String, com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement) -> Unit,
    onQuickReply: (String) -> Unit,
    onOpenGallery: () -> Unit,
    onOpenViewer: (Int, String?) -> Unit,
    onOpenSingleViewer: (String, String, Int) -> Unit,
    onOpenInlineUrl: (String) -> Boolean,
    canUndoClose: Boolean,
    onUndoClose: () -> Unit,
    onArchiveReportEnqueued: (Int) -> Unit,
    onOpenArchiveItem: (ArchiveSearchItem) -> Unit,
    onBack: () -> Unit
) {
    val deleteKeyBoardUrl = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl(tab.canonicalUrl)?.canonicalBoardUrl.orEmpty()
    val storedPostDeleteKey = rememberCompatPostDeleteKey(preferences, stateStore, deleteKeyBoardUrl)
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    // Do not seed LazyListState from the persisted anchor while the thread is
    // still empty. Compose clamps that provisional index to zero when the
    // first snapshot arrives, which made restoration intermittent. The
    // restore effect below waits until visiblePosts exists and then applies a
    // stable post-number based anchor.
    val listState = rememberLazyListState()
    // ThreadViewPager follows the finger and commits to the adjacent page only
    // after a horizontal threshold. Keep this gesture on the pager surface so
    // vertical LazyColumn scrolling and post actions remain independent.
    val pagerOffset = remember(tab.key) { Animatable(0f) }
    val pager = remember(tab.key) { ToshiakiThreadPagerState() }
    val tapPager = remember(tab.key) { ToshiakiTapPager() }
    val previousTab = tabs.neighborOf(-1) { it.key == tab.key }
    val nextTab = tabs.neighborOf(1) { it.key == tab.key }
    val latestPreviousTab = rememberUpdatedState(previousTab)
    val latestNextTab = rememberUpdatedState(nextTab)
    // Observe only the swipe direction: reading the animated offset here re-ran
    // this whole screen body on every drag and settle frame.
    val pagerShowsNext by remember(pagerOffset) { derivedStateOf { pagerOffset.value < 0f } }
    val pagerNeighbor = if (pagerShowsNext) nextTab else previousTab
    // The neighbour is drawn only while the page is moved (re-audit M24: at rest the previous tab's whole thread was
    // drawn off screen, with its loading, NG and image matching). Its snapshot is still read ahead below.
    val pagerMoving by remember(pagerOffset) { derivedStateOf { pagerOffset.value != 0f } }
    // Keep a deliberate dead zone before the pager captures a gesture. The
    // reference app does not change tabs from a tiny/diagonal reading drag.
    val pagerTouchSlopPx = with(LocalDensity.current) { 16.dp.toPx() }
    // Both neighbours are kept once read: turning the swipe the other way and back does not read and normalise the
    // whole thread again (re-audit L18).
    val neighborSnapshots = remember(tab.key) { mutableStateMapOf<String, ClassicThreadSnapshot?>() }
    val pagerNeighborSnapshot = pagerNeighbor?.key?.let { neighborSnapshots[it] }
    LaunchedEffect(pagerNeighbor?.key) {
        val neighbor = pagerNeighbor ?: return@LaunchedEffect
        if (neighbor.key in neighborSnapshots) return@LaunchedEffect
        try {
            neighborSnapshots[neighbor.key] = store.loadThreadSnapshot(neighbor.key)?.let { snapshot ->
                withContext(AppDispatchers.parsing) { normalizeCompatThreadSnapshot(snapshot) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatibilityThread", "Failed to load neighboring tab", failure)
        }
    }
    val threadFontSize = preferences.classicPreferenceValue("thread", "threadFontSize", "フォントサイズ")
        ?.toIntOrNull()?.coerceIn(10, 30) ?: 14
    val threadHeaderFontSize = preferences.classicPreferenceValue("thread", "threadHeaderFontSize", "レスの見出しの文字サイズ")
        ?.toIntOrNull()?.coerceIn(8, 16)
    val threadTitleFontSize = preferences.classicPreferenceValue("thread", "threadTitleFontSize", "スレッドのタイトルの文字サイズ")
        ?.toIntOrNull()?.coerceIn(12, 20)
    val threadPostSpacing = preferences.classicPreferenceValue("thread", "threadPostSpacing", "レス間の余白")
        ?.toIntOrNull()?.coerceIn(0, 20)
    val threadPressHighlight = preferences.classicPreferenceValue("thread", TOSHIAKI_THREAD_PRESS_HIGHLIGHT_KEY, "レスを押した時に色を付ける") != "OFF"
    val threadOwnPostLine = preferences.classicPreferenceValue("thread", TOSHIAKI_THREAD_OWN_POST_LINE_KEY, "自分の書き込みに左の線を引く") == "ON"
    SideEffect {
        ToshiakiPostLayoutState.pressHighlight = threadPressHighlight
        ToshiakiPostLayoutState.ownPostLine = threadOwnPostLine
        ToshiakiPostLayoutState.headerFontSp = threadHeaderFontSize
        ToshiakiPostLayoutState.extraSpacingDp = threadPostSpacing
    }
    val threadThumbnailSize = preferences.classicPreferenceValue("thread", "threadThumbSize", "サムネイルサイズ")
        ?.toIntOrNull()?.coerceIn(150, 1200) ?: 250
    val threadUpsThumbnailSize = preferences.classicPreferenceValue(
        "thread", "threadUpsThumbSize", "あぷ小サムネイルサイズ"
    )?.toIntOrNull()?.coerceIn(150, 1200) ?: threadThumbnailSize
    val threadUpsThumbMethod = preferences.classicPreferenceValue(
        "thread", "threadUpsThumbMethod", "あぷ小のサムネイルの読み込み", "あぷ小の読み込み"
    ) ?: TOSHIAKI_DEFAULT_APU_SMALL_THUMB_METHOD
    val treeDisplayEnabled = preferences.toshiakiThreadTreeEnabled()
    val showDeletedPosts = preferences.classicPreferenceValue("thread", "threadAdminDeleteShow", "削除されたレスを表示") == "ON"
    val hideDeletedRows = preferences.classicPreferenceValue("thread", "threadAdminDeleteShow", "削除されたレスを表示") == "HIDE"
    val threadNgChain = toshiakiNgChainEnabled(preferences)
    val threadNgEnabled = preferences.classicPreferenceValue("thread", "threadNg", "NG機能") != "OFF"
    val threadPrivacyEnabled = preferences.toshiakiPrivacyEnabled()
    val saidaneExtractThreshold = preferences.classicPreferenceValue("thread", "threadExtractSoudaneNum", "そうだねが多いレス")
        ?.toIntOrNull() ?: 3
    val quoteExtractThreshold = preferences.classicPreferenceValue("thread", "threadExtractQuoteNum", "返信が多いレス")
        ?.toIntOrNull() ?: 3
    val hideDefaultNameAndSubject = preferences.classicPreferenceValue(
        "thread", "threadHideDefaultNameAndSubject", "既定名・題名を非表示"
    ) == "ON"
    val persistedBoardDefaultText = remember(preferences, tab.boardKey) {
        ClassicBoardDefaultText(
            defaultSubject = preferences[classicBoardDefaultSubjectPreferenceKey(tab.boardKey)]
                ?.takeIf(String::isNotBlank) ?: "無題",
            defaultName = preferences[classicBoardDefaultNamePreferenceKey(tab.boardKey)]
                ?.takeIf(String::isNotBlank) ?: "名無し"
        )
    }
    var boardDefaultText by remember(tab.boardKey) { mutableStateOf(persistedBoardDefaultText) }
    LaunchedEffect(persistedBoardDefaultText) {
        boardDefaultText = persistedBoardDefaultText
    }
    val simpleQuoteCount = preferences.classicPreferenceValue(
        "thread", "threadHeaderQuoteSimple", "返信数を簡易表示"
    ) == "ON"
    val saidaneDisplayMode = preferences.classicPreferenceValue(
        "thread", "threadHeaderSoudaneDisplay", "そうだねの表示方法"
    )?.let { toshiakiPreferenceDisplayValue("threadHeaderSoudaneDisplay", it) } ?: "通常"
    val threadPullRefreshEnabled = preferences.classicPreferenceValue(
        "thread", "threadPullToRefresh", "スクロール更新"
    ) != "OFF"
    val designLoading = preferences.classicPreferenceValue(
        "design", "designLoading", "ローディング"
    ) ?: "デフォルト"
    val threadVolumeKeyAction = preferences.classicPreferenceValue(
        "control", "controlThreadVolumeKey", "スレッドのボリュームキー"
    )?.let { toshiakiPreferenceDisplayValue("controlThreadVolumeKey", it) } ?: "何もしない"
    val threadPrivacyAlpha = parseCompatPercent(
        preferences.classicPreferenceValue("thread", "commonPrivacyAlpha", "プライバシー透明度")
    )
    val privacyBlurMode = ToshiakiPrivacyBlur.of(preferences.classicPreferenceValue("thread", TOSHIAKI_PRIVACY_BLUR_KEY, "プライバシーのぼかし"))
    SideEffect { ToshiakiPrivacyBlurState.mode = privacyBlurMode }
    val openDrawerOnPostTap = preferences.classicPreferenceValue(
        "control", "controlTouchOpenDrawer", "レスをタッチしてドロワー"
    ) == "ON"
    val touchScrollEnabled = preferences.classicPreferenceValue(
        "control", "controlTouchScroll", "タッチスクロール"
    ) == "ON"
    // ふたちゃ拡張（既定OFF）：左端からのスワイプでドロワーではなく前の画面へ戻る（1447421636）。
    val edgeSwipeGoesBack = preferences.classicPreferenceValue(
        "control", TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY, "左端からのスワイプで戻る"
    ) == "ON"
    val closeThreadReturnsToPrevious = preferences.classicPreferenceValue(
        "control", "controlThreadCloseBack", "スレッドを閉じたら前画面に戻る"
    ) == "ON"
    val selectorLongTapAction = preferences.classicPreferenceValue(
        "control", "controlTabSelectorLongTap", "タブ一覧のロングタップ"
    )?.let { toshiakiPreferenceDisplayValue("controlTabSelectorLongTap", it) } ?: "選択メニュー"
    val selectorScale = TabStripScale.of(preferences.classicPreferenceValue("design", TOSHIAKI_TAB_SELECTOR_SCALE_KEY))
    val autoScrollPixel = preferences.classicPreferenceValue("thread", "autoScrollPixel", "自動スクロール量")
        ?.filter(Char::isDigit)?.toIntOrNull()?.coerceIn(1, 30) ?: 5
    val autoScrollSpeedMillis = preferences.classicPreferenceValue("thread", "autoScrollSpeed", "自動スクロール速度")
        ?.filter(Char::isDigit)?.toLongOrNull()?.coerceIn(10L, 200L) ?: 50L
    val manuallyMarkedNos = remember(preferences[com.valoser.futacha.shared.classic.MANUAL_POST_MARKS_KEY], tab.canonicalUrl) {
        com.valoser.futacha.shared.classic.decodeManualPostMarks(preferences[com.valoser.futacha.shared.classic.MANUAL_POST_MARKS_KEY])
            .filter { it.threadUrl == com.valoser.futacha.shared.classic.manualMarkThreadUrl(tab.canonicalUrl) }.mapTo(mutableSetOf()) { it.postNo }
    }
    val ownPostNosOfTab = remember(preferences, tab.key) {
        val prefix = classicOwnPostPreferencePrefix(tab.key)
        preferences.asSequence()
            .filter { (key, value) -> key.startsWith(prefix) && value == "1" }
            .map { (key, _) -> key.removePrefix(prefix) }
            .toSet()
    }
    // D-B8: the own posts the other modes recorded (AppState) count too, and this mode's go to AppState.
    val sharedSelfBoards by (stateStore?.observedBoards ?: remember { kotlinx.coroutines.flow.flowOf(emptyList<com.valoser.futacha.shared.model.BoardSummary>()) }).collectAsStateWithLifecycle(emptyList())
    val sharedSelfPosts by (stateStore?.observedSelfPostIdentifiersByThread ?: remember { kotlinx.coroutines.flow.flowOf(emptyMap<String, List<String>>()) }).collectAsStateWithLifecycle(emptyMap())
    val sharedOwnPostNos = remember(sharedSelfBoards, sharedSelfPosts, tab.originalUrl, tab.threadNo) {
        toshiakiSharedSelfPostNos(sharedSelfBoards, sharedSelfPosts, BoardUrlResolver.resolveBoardBaseUrl(tab.originalUrl), tab.threadNo)
    }
    val ownPostNos = remember(ownPostNosOfTab, sharedOwnPostNos) { ownPostNosOfTab + sharedOwnPostNos }
    val latestOwnPostNos = rememberUpdatedState(ownPostNos)
    // A-071: own posts that gained replies in the last refresh ("+N" in their header until the next refresh) and the red
    // 「返信あり」 notice for them.
    val opening = remember(tab.key) { ToshiakiThreadOpeningState() }
    LaunchedEffect(ownPostNosOfTab, sharedOwnPostNos, sharedSelfBoards, stateStore) {
        val store = stateStore ?: return@LaunchedEffect
        val board = toshiakiSharedSelfPostBoard(sharedSelfBoards, BoardUrlResolver.resolveBoardBaseUrl(tab.originalUrl)) ?: return@LaunchedEffect
        toshiakiSelfPostNosToShare(ownPostNosOfTab, sharedOwnPostNos).forEach { no ->
            lastingWork.async { store.addSelfPostIdentifier(tab.threadNo, no, board.id) }.await()
        }
    }
    val snapshotState = opening.snapshotState
    var snapshot by snapshotState
    LaunchedEffect(openingVisit, stateStore) {
        if (openingVisit.tracker == null) {
            // A history that cannot be read now leaves the opening's summary out; it is no thread seen for the first time.
            val history = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { stateStore?.observedHistory?.first() }
                .onFailure { Logger.e("ToshiakiThreadScreen", "The history could not be read for the opening's summary", it) }
                .getOrElse { return@LaunchedEffect }
            val entry = history?.firstOrNull {
                com.valoser.futacha.shared.ui.board.thread.matchesViewedThread(it, tab.boardKey, tab.threadNo, BoardUrlResolver.resolveBoardBaseUrl(tab.originalUrl))
            }
            openingVisit.initialize(entry?.lastViewedSnapshot?.postCount) { entry?.lastViewedSnapshot?.lastPostId }
        }
    }
    val openingTracker = openingVisit.tracker
    var openingLiveSnapshot by opening.openingLiveSnapshotState
    var openingLivePage by opening.openingLivePageState
    com.valoser.futacha.shared.ui.board.thread.ThreadViewedObservationEffect(
        stateStore, tab.boardKey, tab.threadNo, openingLivePage,
        live = openingTracker != null && openingLiveSnapshot != null && snapshot === openingLiveSnapshot,
        boardUrl = BoardUrlResolver.resolveBoardBaseUrl(tab.originalUrl)
    )
    var openingNotice by opening.openingNoticeState
    var aiRetry by opening.aiRetryState
    var visiblePosts by opening.visiblePostsState
    // Rows before the first post in the list (the deleted-posts notice header). Every raw list
    // index below is postIndex + threadHeaderCount.
    val threadHeaderCount = remember(snapshot?.deletedNotice) {
        if (toshiakiThreadNoticeForDisplay(snapshot?.deletedNotice) != null) 1 else 0
    }
    val summaryOn = stateStore?.isThreadSummaryModeEnabled?.collectAsStateWithLifecycle(false)?.value ?: false
    val aiFilterOn = stateStore?.isAiPostFilterEnabled?.collectAsStateWithLifecycle(false)?.value ?: false
    val threadAi = rememberCompatThreadAi(stateStore, snapshot, tab.title, ownPostNos, aiRetry, listState, visiblePosts,
        shownPosts = rememberToshiakiSummaryPosts(opening.hiding, tab.key, summaryOn), withheld = opening.hiding.rememberWithheld(aiFilterOn))
    com.valoser.futacha.shared.ui.board.OpenAiLimitNotice(threadAi.moderationEnabled)
    var speechSnapshot by opening.speechSnapshotState
    val deletionSummary = remember(snapshot) { snapshot?.let(::toshiakiThreadDeletionSummary) }
    val undoRefreshSnapshotState = opening.undoRefreshSnapshotState
    var undoRefreshSnapshot by undoRefreshSnapshotState
    val newReplyNoticeState = opening.newReplyNoticeState
    var newReplyNotice by newReplyNoticeState
    val manualRefreshNoticeState = opening.manualRefreshNoticeState
    var manualRefreshNotice by manualRefreshNoticeState
    val loadMutex = remember(tab.key) { Mutex() }
    val errorState = opening.errorState
    var error by errorState
    // The notice gives way to an error in the middle of the screen; its 5 seconds only run while it is shown.
    val openingNoticeShown = openingNotice != null && error == null
    with(opening.openingNoticeState) { EndsAfter(running = openingNoticeShown) { 5_000 } }
    // audit2 S17C-02: 削除, del, そうだね and NG registration outlive this screen (they ran in its scope, so Back right
    // after 送信 cancelled them part way); their result goes to this screen while it is shown, else to a notice.
    val latestOnSaveNotice by rememberUpdatedState(onSaveNotice)
    val outlivingWork = remember(tab.key, longRunningScope) {
        ToshiakiThreadOutlivingWork(longRunningScope, showOnScreen = { error = it }, showNotice = { latestOnSaveNotice(it) })
    }
    DisposableEffect(outlivingWork) {
        outlivingWork.screenShown = true
        onDispose { outlivingWork.screenShown = false }
    }
    fun launchThreadStoreSafely(
        operation: String,
        userMessage: String = TOSHIAKI_THREAD_STORE_FAILURE_MESSAGE,
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit
    ) {
        outlivingWork.launchStore(operation, userMessage, block)
    }
    val searchActiveState = rememberSaveable(tab.key) { mutableStateOf(false) }
    var searchActive by searchActiveState
    val searchActiveRef = StateRef({ searchActive }, { searchActive = it })
    var searchQuery by rememberSaveable(tab.key, stateSaver = CuttableSavedText) { mutableStateOf("") }
    val searchQueryRef = StateRef({ searchQuery }, { searchQuery = it })
    var searchMatchIndex by rememberSaveable(tab.key) { mutableIntStateOf(0) }
    val searchMatchIndexRef = StateRef({ searchMatchIndex }, { searchMatchIndex = it })
    // Not saved, so a restored screen jumps to its saved hit once.
    val searchJumpTracker = remember(tab.key) { ToshiakiSearchJumpTracker() }
    val searchBackDismissStagesState = rememberSaveable(tab.key) { mutableIntStateOf(2) }
    var searchBackDismissStages by searchBackDismissStagesState
    val searchBackDismissStagesRef = StateRef({ searchBackDismissStages }, { searchBackDismissStages = it })
    // These are observations of the current IME window, not user state.  Do
    // not restore them with the search query: after state restoration the old
    // `true` value was mistaken for a real keyboard-dismiss transition and
    // consumed one of the reference app-compatible Back stages before the user pressed
    // Back at all.
    val search = remember(tab.key) { ToshiakiThreadSearchState() }
    val dialogs = remember(tab.key) { ToshiakiThreadDialogState() }
    val quoteStackState = dialogs.quoteStackState
    var quoteStack by quoteStackState
    // The old reference app opens a full-width PopupWindow for a tapped >> reference.  Keep
    // this separate from the extraction stack: a quote preview is transient and
    // must not become a new navigation level or alter the tab history.
    val replyPopupPostsState = dialogs.replyPopupPostsState
    var replyPopupPosts by replyPopupPostsState
    val replyPopupAnchorYState = dialogs.replyPopupAnchorYState
    var replyPopupAnchorY by replyPopupAnchorYState
    // LazyListInfo offsets are viewport-relative; PopupWindow coordinates are
    // window-relative in the reference app. Keep the Scaffold content inset.
    val threadContentTopPxState = dialogs.threadContentTopPxState
    var threadContentTopPx by threadContentTopPxState
    val contextPostState = dialogs.contextPostState
    var contextPost by contextPostState
    val delPostState = dialogs.delPostState
    var delPost by delPostState
    val selectionStateHolder = remember(tab.key) { mutableStateOf<ToshiakiPostSelectionState?>(null) }
    var selectionState by selectionStateHolder
    val ngPostState = dialogs.ngPostState
    var ngPost by ngPostState
    val deletePostState = dialogs.deletePostState
    var deletePost by deletePostState
    val deletePasswordState = dialogs.deletePasswordState
    var deletePassword by deletePasswordState
    val deleteImageOnlyState = dialogs.deleteImageOnlyState
    var deleteImageOnly by deleteImageOnlyState
    val extractionMenuOpenState = dialogs.extractionMenuOpenState
    var extractionMenuOpen by extractionMenuOpenState
    val extractionKeywordOpenState = dialogs.extractionKeywordOpenState
    var extractionKeywordOpen by extractionKeywordOpenState
    val extractionKeywordState = dialogs.extractionKeywordState
    var extractionKeyword by extractionKeywordState
    var headerExtractionPost by dialogs.headerExtractionPostState
    // Computed off the main thread by the long press that opens the dialog.
    var headerExtractionKinds by dialogs.headerExtractionKindsState
    val mediaContextPostState = dialogs.mediaContextPostState
    var mediaContextPost by mediaContextPostState
    val imageNgRegistrationState = dialogs.imageNgRegistrationState
    var imageNgRegistration by imageNgRegistrationState
    val thumbnailReloadTokensState = dialogs.thumbnailReloadTokensState
    var thumbnailReloadTokens by thumbnailReloadTokensState
    val ascii2dRegisterPostState = dialogs.ascii2dRegisterPostState
    var ascii2dRegisterPost by ascii2dRegisterPostState
    val ascii2dRegistrationUrlState = dialogs.ascii2dRegistrationUrlState
    var ascii2dRegistrationUrl by ascii2dRegistrationUrlState
    val archiveSearchOpenState = dialogs.archiveSearchOpenState
    var archiveSearchOpen by archiveSearchOpenState
    val toolbarItems = rememberCompatThreadToolbarItems(
        tab.key, initialToolbarItems, toolbarRefreshToken, store
    )
    val otherMenuRouteState = remember { mutableStateOf<ClassicOtherMenuRoute?>(null) }
    var otherMenuRoute by otherMenuRouteState
    val scrollDialogOpenState = dialogs.scrollDialogOpenState
    var scrollDialogOpen by scrollDialogOpenState
    val managedNgKindsState = remember { mutableStateOf<Set<ClassicNgKind>?>(null) }
    var managedNgKinds by managedNgKindsState
    // L48: the save belongs to the workspace and goes on when this screen goes; its progress and 中止 come back with it.
    val runningPageSave = pageSaves.running?.takeIf { it.tabKey == tab.key }
    val savingPage = runningPageSave != null
    val auxiliaryPageSaveProgressFlow = remember(tab.key) { kotlinx.coroutines.flow.MutableStateFlow<SaveProgress?>(null) }
    val auxiliaryPageSaveProgress by (runningPageSave?.auxiliary ?: auxiliaryPageSaveProgressFlow).collectAsStateWithLifecycle()
    val pageSave = remember(tab.key) { ToshiakiPageSaveState() }
    var mhtSaveFull by pageSave.mhtSaveFullState
    // What the MHT save was asked to save, fixed when it was asked: a reload of the thread while the file is written must not change it.
    var mhtSaveRequest by pageSave.mhtSaveRequestState
    val readAloud = remember(tab.key) {
        ToshiakiReadAloudState(
            speechFollowInitial = preferences["compat.speech.follow"] != "OFF",
            speechThumbnailsInitial = preferences["compat.speech.thumbnails"] == "ON",
            readAloudThreadGoneInitial = tab.isDead,
        )
    }
    val readingAloudState = readAloud.readingAloudState
    var readingAloud by readingAloudState
    var readAloudDialogOpen by readAloud.readAloudDialogOpenState
    var speechFollow by readAloud.speechFollowState
    var speechThumbnails by readAloud.speechThumbnailsState
    var readAloudDisplayPost by readAloud.readAloudDisplayPostState
    var readAloudStatus by readAloud.readAloudStatusState
    var readAloudJob by readAloud.readAloudJobState
    var readAloudCursor by readAloud.readAloudCursorState
    // Paused while waiting for new replies after the last one was spoken (cursor == post count).
    var readAloudPausedAtEnd by readAloud.readAloudPausedAtEndState
    var readAloudCharacterOffset by readAloud.readAloudCharacterOffsetState
    // A refresh can discover 404/410 while this composable still renders the
    // last local snapshot. Keep an immediate signal for the read-aloud loop;
    // waiting for the parent tab Flow to recompose would allow another poll.
    val autoScrollingState = readAloud.autoScrollingState
    var autoScrolling by autoScrollingState
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val openInBrowser = com.valoser.futacha.shared.ui.rememberBrowserOpener()
    val openUrl: (String) -> Unit = { url ->
        if (!onOpenInlineUrl(url)) openInBrowser(url)
    }
    val share = rememberCompatShareLauncher()
    val platformContext = LocalPlatformContext.current
    val compatWifiConnected = rememberUnmeteredNetwork()

    fun sendPostReport(post: ClassicPostSnapshot, alsoNg: Boolean = false) {
        sendToshiakiPostReport(
            post = post,
            alsoNg = alsoNg,
            outlivingWork = outlivingWork,
            repository = repository,
            store = store,
            tab = tab,
        )
    }
    // Creating Android's TextToSpeech binds to the engine service.  The old
    // eager construction happened every time a thread screen was recreated,
    // even when the user never used read-aloud, and could stall the first
    // frames of a thread transition.  Keep it lazy and create it only when
    // the read-aloud command is actually invoked.
    var textSpeaker by remember(platformContext) { mutableStateOf<TextSpeaker?>(null) }
    // Like the other image saves (M28/M29): runs in the workspace and reports until closed (L141).
    val choosePhotoSaveDestination = com.valoser.futacha.shared.ui.board.rememberPhotoSaveDestination(
        httpClient, fileSystem, preferences, store, saveScope = longRunningScope) { onSaveNotice(it) }
    val mediaSaver = remember(httpClient, fileSystem) {
        if (httpClient != null && fileSystem != null) SingleMediaSaveService(httpClient, fileSystem) else null
    }
    val pageSaver = remember(httpClient, fileSystem) {
        if (httpClient != null && fileSystem != null) ThreadSaveService(httpClient, fileSystem) else null
    }
    val pageSaveProgress = (runningPageSave?.page ?: pageSaver?.saveProgress)?.collectAsStateWithLifecycle()?.value
    val visiblePageSaveProgress = auxiliaryPageSaveProgress ?: pageSaveProgress
    val imageZipSaver = remember(httpClient, fileSystem) {
        if (httpClient != null && fileSystem != null) ImageZipSaveService(httpClient, fileSystem) else null
    }
    /** A configured search target whose result address is built here: shown at once, ending the search under way. */
    fun searchUrlTarget(post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget) {
        searchToshiakiUrlTargetImage(target, resolveCompatViewerMediaUrl(post), opening.imageSearches) { error = it }
    }
    fun searchAscii2d(post: ClassicPostSnapshot) {
        searchToshiakiAscii2d(
            post = post,
            dialogs = dialogs,
            opening = opening,
            httpClient = httpClient,
            preferences = preferences,
            scope = scope,
        )
    }
    fun searchGoogle(
        post: ClassicPostSnapshot,
        mode: ToshiakiGoogleImageSearchMode = ToshiakiGoogleImageSearchMode.LEGACY
    ) {
        toshiakiSearchGoogle(
            post = post,
            mode = mode,
            httpClient = httpClient,
            opening = opening,
            scope = scope,
        )
    }
    fun searchFileTarget(post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget) {
        searchToshiakiFileTarget(
            post = post,
            target = target,
            opening = opening,
            httpClient = httpClient,
            scope = scope,
        )
    }
    ToshiakiTextSpeakerDisposal(textSpeaker)
    val speechRuntime = com.valoser.futacha.shared.audio.LocalSpeechRuntime.current
    val speechSettings = com.valoser.futacha.shared.audio.speechSettingsFromPreferences(preferences)
    SideEffect { textSpeaker?.configure(speechSettings) }
    DisposableEffect(tab.key) { onDispose { readAloudJob?.cancel() } }

    fun ensureTextSpeaker(): TextSpeaker = textSpeaker ?: createTextSpeaker(platformContext, speechRuntime).also {
        it.configure(speechSettings)
        textSpeaker = it
    }

    val withSaveDestination = rememberCompatManualSaveDestinationLauncher(store, preferences) {
        error = it.toCompatUserMessage("保存先の設定を記録できませんでした")
    }
    fun saveCompatPageNow(mode: String, selectedLocation: SaveLocation?) {
        toshiakiSaveCompatPageNow(
            mode = mode,
            selectedLocation = selectedLocation,
            auxiliaryPageSaveProgressFlow = auxiliaryPageSaveProgressFlow,
            fileSystem = fileSystem,
            httpClient = httpClient,
            imageZipSaver = imageZipSaver,
            longRunningScope = longRunningScope,
            mediaSaver = mediaSaver,
            onSaveNotice = onSaveNotice,
            opening = opening,
            pageSave = pageSave,
            pageSaver = pageSaver,
            pageSaves = pageSaves,
            tab = tab,
        )
    }
    fun saveCompatPage(mode: String) {
        toshiakiSaveCompatPage(
            mode = mode,
            fileSystem = fileSystem,
            httpClient = httpClient,
            opening = opening,
            pageSave = pageSave,
            saveCompatPageNowFn = { mode, selectedLocation -> saveCompatPageNow(mode, selectedLocation) },
            savingPage = savingPage,
            tab = tab,
            withSaveDestination = withSaveDestination,
        )
    }
    suspend fun loadThreadLocked(
        manual: Boolean,
        refreshOnActivation: Boolean,
        bypassCache: Boolean
    ) {
        loadToshiakiThreadLocked(
            manual = manual,
            refreshOnActivation = refreshOnActivation,
            bypassCache = bypassCache,
            archiveBaseUrl = archiveBaseUrl,
            lasting = lastingWork,
            boardDefaultTextRef = StateRef({ boardDefaultText }, { boardDefaultText = it }),
            opening = opening,
            httpClient = httpClient,
            latestOwnPostNos = latestOwnPostNos,
            loadMutex = loadMutex,
            onArchiveReportEnqueued = onArchiveReportEnqueued,
            preferences = preferences,
            readAloud = readAloud,
            repository = repository,
            store = store,
            tab = tab,
            tabs = tabs,
        )
    }
    suspend fun load(
        manual: Boolean,
        refreshOnActivation: Boolean = false,
        bypassCache: Boolean = false
    ) {
        // Checked before queueing on the mutex: inside it the previous load has
        // already finished, so repeated taps would each run a full (up to 75 s)
        // load one after another. Forced post-deletion and AI reloads must wait for
        // the current request and then fetch fresh data, rather than being dropped.
        if (manual && !bypassCache && snapshot != null && loadMutex.isLocked) {
            error = "読み込み中です"
            return
        }
        loadThreadLocked(manual, refreshOnActivation, bypassCache)
    }

    fun cancelReadAloud(message: String?, keepModel: Boolean) {
        if (keepModel) textSpeaker?.interrupt() else textSpeaker?.stop()
        readAloudJob?.cancel()
        readAloudJob = null
        readingAloud = false
        readAloudDialogOpen = false
        readAloudDisplayPost = null
        readAloudStatus = null
        if (message != null) error = message
    }

    fun stopReadAloud(message: String? = null) = cancelReadAloud(message, keepModel = false)

    /**
     * The user's 「停止」 (not 「一時停止」): forgets where it stopped, so the next 「読み上げ」 starts from the
     * reply on screen instead of the one it stopped at (ふたちゃスレ 1447418590, 2026-11-13).
     */
    fun stopReadAloudByUser(message: String? = null) {
        stopReadAloud(message)
        readAloudPausedAtEnd = false
        readAloudCursor = toshiakiReadAloudCursorAfterStop()
        readAloudCharacterOffset = 0
    }

    fun visibleReadAloudIndex(): Int = resolveCompatReadAloudVisibleIndex(
        speechSnapshot.posts, visiblePosts, listState.firstVisibleItemIndex - threadHeaderCount
    )

    fun startReadAloud(startPostIndex: Int = if (readAloudCursor < 0) visibleReadAloudIndex() else readAloudCursor) {
        startToshiakiReadAloud(
            startPostIndex = startPostIndex,
            ensureTextSpeaker = { ensureTextSpeaker() },
            opening = opening,
            loadFn = { manual, refreshOnActivation, bypassCache -> load(manual, refreshOnActivation, bypassCache) },
            readAloud = readAloud,
            scope = scope,
            textSpeakerRef = StateRef({ textSpeaker }, { textSpeaker = it }),
        )
    }

    fun seekReadAloudCursor(index: Int, autoPlay: Boolean = readingAloud || readAloudJob?.isActive == true) {
        seekToshiakiReadAloudCursor(
            index = index,
            autoPlay = autoPlay,
            cancelReadAloudFn = { message, keepModel -> cancelReadAloud(message, keepModel) },
            listState = listState,
            readAloud = readAloud,
            scope = scope,
            opening = opening,
            startReadAloudFn = { startReadAloud(it) },
            threadHeaderCount = threadHeaderCount,
            visibleReadAloudIndex = { visibleReadAloudIndex() },
        )
    }
    fun moveReadAloudCursor(delta: Int) = seekReadAloudCursor(readAloudCursor + delta, autoPlay = true)
    fun markReadAloudPaused() {
        val postCount = speechSnapshot.posts.size
        readAloudPausedAtEnd = postCount > 0 && readAloudCursor >= postCount
    }
    fun pauseReadAloud() {
        val post = readAloudDisplayPost
        markReadAloudPaused()
        cancelReadAloud(null, keepModel = true)
        readAloudDisplayPost = post
        readAloudStatus = "一時停止中"
        readAloudDialogOpen = true
    }
    // 9-4: the media session's buttons reach this thread while it reads or is paused.
    ToshiakiThreadReadAloudMediaEffect(
        moveReadAloudCursor = { moveReadAloudCursor(it) },
        pauseReadAloud = { pauseReadAloud() },
        readAloud = readAloud,
        opening = opening,
        startReadAloudFn = { startReadAloud(it) },
        stopReadAloudByUserFn = { stopReadAloudByUser(it) },
        tab = tab,
        visibleReadAloudIndex = { visibleReadAloudIndex() },
    )
    val appUnlocked = com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current
    LaunchedEffect(appUnlocked) { if (!appUnlocked) stopReadAloud() }
    val speechAppLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current
    LaunchedEffect(speechAppLock) {
        // App-lock changes must stop speech even while UI recomposition is paused.
        // The app lock stops a reading in the background too (the screen's frames are paused there).
        @Suppress("CollectWhileStopped")
        speechAppLock?.sessionUnlocked?.collect { unlocked -> if (!unlocked) stopReadAloud() }
    }
    val viewerHiddenImages = remember(ngRules, tab.key) {
        ngRules.asSequence()
            .filter { it.kind == ClassicNgKind.THREAD_IMAGE && it.appliesToThreadImage(tab.boardKey, tab.key) }
            .mapTo(mutableSetOf(), ClassicNgRule::normalizedValue)
    }
    val imageNgPhashThreshold = preferences.classicPreferenceValue(
        "thread", "threadImageNgPhashThreshold", "画像NG類似度閾値"
    )?.filter(Char::isDigit)?.toIntOrNull()
        ?.coerceIn(ClassicImagePhash.MIN_THRESHOLD, ClassicImagePhash.MAX_THRESHOLD)
        ?: ClassicImagePhash.DEFAULT_THRESHOLD
    val imageNgPhashRules = remember(ngRules, tab.key) {
        ngRules.filter { it.kind == ClassicNgKind.THREAD_IMAGE_PHASH && it.appliesToThreadImage(tab.boardKey, tab.key) }
    }
    val viewerPosts = remember(tab.key) { ToshiakiThreadViewerPostsState() }
    ToshiakiThreadPicturesEffect(
        opening.hiding,
        com.valoser.futacha.shared.classic.PictureNgInput(snapshot?.posts.orEmpty(), imageNgPhashRules, imageNgPhashThreshold),
        snapshot?.posts.orEmpty(), httpClient, store
    )
    val phashHiddenPostNos = opening.hiding.hiddenByPicture
    var viewerMediaPosts by viewerPosts.viewerMediaPostsState
    ToshiakiViewerPostsEffect(
        compatWifiConnected = compatWifiConnected,
        hideDeletedRows = hideDeletedRows,
        phashHiddenPostNos = phashHiddenPostNos,
        showDeletedPosts = showDeletedPosts,
        opening = opening,
        threadUpsThumbMethod = threadUpsThumbMethod,
        viewerHiddenImages = viewerHiddenImages,
        viewerPosts = viewerPosts,
    )

    var scrollRestoreCompleted by viewerPosts.scrollRestoreCompletedState
    val threadNgFilterCache = remember(tab.key) { ClassicThreadNgFilterCacheHolder() }
    ToshiakiVisiblePostsEffect(
        commonNgRules = commonNgRules,
        hideDeletedRows = hideDeletedRows,
        listState = listState,
        ngRules = ngRules,
        opening = opening,
        openingTracker = openingTracker,
        ownPostNos = ownPostNos,
        phashHiddenPostNos = phashHiddenPostNos,
        preferences = preferences,
        viewerPosts = viewerPosts,
        showDeletedPosts = showDeletedPosts,
        tab = tab,
        threadAi = threadAi,
        threadHeaderCount = threadHeaderCount,
        threadNgChain = threadNgChain,
        threadNgEnabled = threadNgEnabled,
        threadNgFilterCache = threadNgFilterCache,
        treeDisplayEnabled = treeDisplayEnabled,
    )

    fun buildCurrentScrollAnchor(
        posts: List<ClassicPostSnapshot>,
        currentSnapshot: ClassicThreadSnapshot?
    ): ScrollAnchor {
        return toshiakiBuildCurrentScrollAnchor(
            posts = posts,
            currentSnapshot = currentSnapshot,
            listState = listState,
            tab = tab,
        )
    }

    suspend fun persistScrollAnchor(anchor: ScrollAnchor) {
        toshiakiPersistScrollAnchor(
            anchor = anchor,
            store = store,
            tab = tab,
        )
    }

    fun persistCurrentScrollAndSelect(target: ClassicTab) {
        persistToshiakiScrollAndSelect(
            target = target,
            buildCurrentScrollAnchor = { posts, currentSnapshot -> buildCurrentScrollAnchor(posts, currentSnapshot) },
            onSelectTab = onSelectTab,
            persistScrollAnchor = { persistScrollAnchor(it) },
            scope = scope,
            viewerPosts = viewerPosts,
            opening = opening,
        )
    }

    fun settlePagerSwipe(finalGestureOffset: Float = pagerOffset.value) {
        settleToshiakiPagerSwipe(
            finalGestureOffset = finalGestureOffset,
            latestNextTab = latestNextTab,
            latestPreviousTab = latestPreviousTab,
            pager = pager,
            pagerOffset = pagerOffset,
            persistCurrentScrollAndSelect = { persistCurrentScrollAndSelect(it) },
            scope = scope,
        )
    }

    val latestSettlePagerSwipe = rememberUpdatedState<(Float) -> Unit> { settlePagerSwipe(it) }

    // Restore only after the filtered list has been installed. The old code
    // attempted this from the network/cache loader, before LazyColumn had any
    // items, and the initial (0, 0) observation could then overwrite it.
    ToshiakiScrollRestoreEffect(
        opening = opening,
        listState = listState,
        viewerPosts = viewerPosts,
        tab = tab,
        threadHeaderCount = threadHeaderCount,
    )
    val latestVisiblePosts by rememberUpdatedState(visiblePosts)
    val latestSnapshot by rememberUpdatedState(snapshot)
    val latestScrollRestoreCompleted by rememberUpdatedState(scrollRestoreCompleted)
    val latestOnPersistScrollAnchor by rememberUpdatedState(onPersistScrollAnchor)
    DisposableEffect(tab.key, listState) {
        onDispose {
            if (latestScrollRestoreCompleted && latestVisiblePosts.isNotEmpty()) {
                // The screen-local rememberCoroutineScope is cancelled as
                // soon as this destination leaves the composition. Delegate
                // the final write to the parent workspace scope instead.
                latestOnPersistScrollAnchor(
                    tab.key,
                    buildCurrentScrollAnchor(latestVisiblePosts, latestSnapshot)
                )
            }
        }
    }

    fun launchThreadViewer(index: Int, mediaIdentity: String) {
        toshiakiLaunchThreadViewer(
            index = index,
            mediaIdentity = mediaIdentity,
            listState = listState,
            onOpenViewer = onOpenViewer,
            opening = opening,
            persistScrollAnchorFn = { persistScrollAnchor(it) },
            scope = scope,
            tab = tab,
            threadHeaderCount = threadHeaderCount,
        )
    }

    fun openViewerFromThread(post: ClassicPostSnapshot): Boolean {
        val mediaIdentity = toshiakiMediaIdentity(post)
        val index = viewerMediaPosts.indexOfFirst { toshiakiMediaIdentity(it) == mediaIdentity }
        if (index < 0) return false
        launchThreadViewer(index, mediaIdentity)
        return true
    }

    fun openViewerFromMediaUrl(url: String, fallbackPost: ClassicPostSnapshot): Boolean {
        return toshiakiOpenViewerFromMediaUrl(
            url = url,
            fallbackPost = fallbackPost,
            launchThreadViewerFn = { index, mediaIdentity -> launchThreadViewer(index, mediaIdentity) },
            listState = listState,
            onOpenSingleViewer = onOpenSingleViewer,
            openViewerFromThreadFn = { openViewerFromThread(it) },
            opening = opening,
            persistScrollAnchorFn = { persistScrollAnchor(it) },
            scope = scope,
            tab = tab,
            threadHeaderCount = threadHeaderCount,
            threadUpsThumbMethod = threadUpsThumbMethod,
            viewerPosts = viewerPosts,
        )
    }
    val posterIdentityProgressState = remember(tab.key) {
        mutableStateOf<Map<String, List<ClassicPosterIdentityProgress>>>(emptyMap())
    }
    var posterIdentityProgress by posterIdentityProgressState
    LaunchedEffect(snapshot?.revision) {
        val posts = snapshot?.posts.orEmpty()
        posterIdentityProgress = if (posts.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT) {
            classicPosterIdentityProgressByPost(posts)
        } else {
            withContext(AppDispatchers.parsing) {
                classicPosterIdentityProgressByPost(posts)
            }
        }
    }
    val newReplyMarkerPostNo = remember(visiblePosts, newReplyNotice) {
        newReplyNotice?.let { notice ->
            visiblePosts.firstOrNull { it.position >= notice.firstNewPostPosition }?.postNo
        }
    }
    val threadFooterLabel = remember(snapshot, tab.isDead) {
        classicThreadFooterLabel(snapshot, tab.isDead)
    }
    // Raw index of the last row (header + posts + footer): every user scrolls the LazyColumn.
    val threadListLastIndex = toshiakiThreadLastListIndex(visiblePosts.size, threadHeaderCount, threadFooterLabel != null)
    suspend fun scrollToNewRepliesOrBottom() {
        toshiakiScrollToNewRepliesOrBottom(
            listState = listState,
            opening = opening,
            threadFooterLabel = threadFooterLabel,
            threadHeaderCount = threadHeaderCount,
            threadListLastIndex = threadListLastIndex,
        )
    }
    val volumeKeyOwner = remember(tab.key) { Any() }
    val volumeKeys = com.valoser.futacha.shared.mode.volumeKeyBus()
    ToshiakiThreadVolumeKeyEffect(
        listState = listState,
        nextTab = nextTab,
        persistCurrentScrollAndSelect = { persistCurrentScrollAndSelect(it) },
        previousTab = previousTab,
        scope = scope,
        tab = tab,
        tabs = tabs,
        threadListLastIndex = threadListLastIndex,
        threadVolumeKeyAction = threadVolumeKeyAction,
        volumeKeyOwner = volumeKeyOwner,
        volumeKeys = volumeKeys,
    )
    var searchHits by remember(tab.key) {
        mutableStateOf<List<ToshiakiThreadSearchHit>>(emptyList())
    }
    LaunchedEffect(visiblePosts, searchQuery) {
        searchHits = emptyList()
        val hits = if (visiblePosts.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT) {
            findCompatThreadSearchHits(visiblePosts, searchQuery)
        } else {
            withContext(AppDispatchers.parsing) {
                findCompatThreadSearchHits(visiblePosts, searchQuery)
            }
        }
        searchJumpTracker.hitsQuery = searchQuery
        searchHits = hits
    }
    val searchMatches = remember(searchHits) { searchHits.map(ToshiakiThreadSearchHit::postIndex) }
    val searchHitsByIndex = remember(searchHits) { searchHits.associateBy(ToshiakiThreadSearchHit::postIndex) }
    // A normal `>`/`>>` body link is deliberately not allowed to enter
    // quoteStack.  quoteStack is reserved for the reference app's explicit extraction
    // screens (返信/ID/IP/キーワード/NG).  Keeping only the popup route here
    // prevents a future caller from accidentally turning a one-response quote
    // preview into a full-screen navigation page.
    fun quotePopupAnchorY(sourcePosition: Int): Int = listState.layoutInfo.visibleItemsInfo
        .firstOrNull { info ->
            toshiakiThreadPostIndexOfListIndex(info.index, threadHeaderCount)
                ?.let { postIndex -> visiblePosts.getOrNull(postIndex)?.position } == sourcePosition
        }
        ?.offset
        ?.plus(threadContentTopPx)
        ?.plus(24)
        ?: replyPopupAnchorY

    fun openQuotePopup(sourcePosition: Int, query: String) {
        openToshiakiQuotePopup(
            sourcePosition = sourcePosition,
            query = query,
            opening = opening,
            quotePopupAnchorY = { quotePopupAnchorY(it) },
            dialogs = dialogs,
            scope = scope,
        )
    }
    fun openHeaderExtraction(post: ClassicPostSnapshot, kind: ClassicHeaderExtractionKind) {
        openToshiakiHeaderExtraction(
            post = post,
            kind = kind,
            opening = opening,
            dialogs = dialogs,
            scope = scope,
        )
    }
    fun onHeaderClick(post: ClassicPostSnapshot) {
        when (val target = classicHeaderTapTarget(classicHeaderText(post))) {
            is ClassicHeaderTapTarget.Url -> openUrl(target.value)
            is ClassicHeaderTapTarget.Email -> {
                clipboard.setText(target.value) { error = "メールをコピーしました\n${target.value}" }
            }
            null -> Unit
        }
    }
    fun onHeaderLongClick(post: ClassicPostSnapshot) {
        handleToshiakiHeaderLongClick(
            post = post,
            opening = opening,
            dialogs = dialogs,
            openHeaderExtraction = { post, kind -> openHeaderExtraction(post, kind) },
            scope = scope,
        )
    }
    fun closeCurrentThread() {
        if (tabProtected) {
            error = "このスレは保護されています"
            return
        }
        if (scrollRestoreCompleted && visiblePosts.isNotEmpty()) {
            onScrollAnchorObserved(tab.key, buildCurrentScrollAnchor(visiblePosts, snapshot))
        }
        onCloseTab(tab)
        if (closeThreadReturnsToPrevious) onBack()
    }
    // Repository creation can finish after the first composition on a cold
    // app start. Include it in the key so that case automatically retries
    // instead of waiting for the toolbar reload button.
    val reloadOnOpen = preferences.threadReloadOnOpenEnabled()
    val searchJumpState = com.valoser.futacha.shared.ui.board.LocalThreadSearchJumpState.current
    LaunchedEffect(tab.key, repository, threadRefreshToken, reloadOnOpen) {
        // A successful post forces one refresh even when automatic reopening is OFF, and from the live board: the cache
        // server has not seen the post yet, and a copy with the old count was taken as fresh (the post did not show).
        // The request is over once its load has answered: moving to another tab during the load left the post out.
        val afterPost = postRefreshRequested()
        val open = toshiakiOpenLoad(
            afterPost = afterPost,
            searchJump = searchJumpState?.pending?.matches(tab.canonicalUrl) == true,
            reloadOnOpen = reloadOnOpen && !reloadOnOpenSuppressed
        )
        load(manual = false, refreshOnActivation = open.refresh, bypassCache = open.bypassCache)
        if (afterPost) onPostRefreshed()
    }
    // Not keyed on the post count or on `loading` once a snapshot exists: a
    // refresh must not cancel and re-run a command. The guard keeps any other
    // restart from running a suspending command (検索の次へ) twice.
    val platformAiGuard = remember { ToshiakiPlatformAiDeliveryGuard() }
    val platformAiLock = com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder.current
    ToshiakiThreadAiCommandEffects(
        autoScrollPixel = autoScrollPixel,
        autoScrollSpeedMillis = autoScrollSpeedMillis,
        readAloud = readAloud,
        autoScrollingState = autoScrollingState,
        opening = opening,
        listState = listState,
        loadFn = { manual, refreshOnActivation, bypassCache -> load(manual, refreshOnActivation, bypassCache) },
        markReadAloudPaused = { markReadAloudPaused() },
        moveReadAloudCursor = { moveReadAloudCursor(it) },
        onOpenGallery = onOpenGallery,
        onOpenPost = onOpenPost,
        onOpenSettings = onOpenSettings,
        onPlatformAiCommandConsumed = onPlatformAiCommandConsumed,
        openUrl = openUrl,
        platformAiCommand = platformAiCommand,
        platformAiGuard = platformAiGuard,
        platformAiLock = platformAiLock,
        saveCompatPage = { saveCompatPage(it) },
        scope = scope,
        scrollToBottomRequest = scrollToBottomRequest,
        searchActiveRef = searchActiveRef,
        searchJumpTracker = searchJumpTracker,
        searchMatchIndexRef = searchMatchIndexRef,
        searchMatches = searchMatches,
        searchQueryRef = searchQueryRef,
        startReadAloudFn = { startReadAloud(it) },
        stopReadAloudFn = { stopReadAloud(it) },
        stopReadAloudByUserFn = { stopReadAloudByUser(it) },
        store = store,
        tab = tab,
        threadFooterLabel = threadFooterLabel,
        threadHeaderCount = threadHeaderCount,
        threadListLastIndex = threadListLastIndex,
        // The rows the commands move over and read: those of the thread just opened are still being made at first.
        rowsReady = viewerPosts.searchJumpRenderedSnapshot != null && (scrollRestoreCompleted || visiblePosts.isEmpty()),
        visibleReadAloudIndex = { visibleReadAloudIndex() },
    )
    // Android 8/10 IME may consume the first back event without invoking the
    // Compose BackHandler.  Track the visible-to-hidden transition so the
    // staged reference app-compatible back behavior remains identical on compact and
    // full-size devices (three physical backs: hide IME, clear focus, close).
    // Only visibility matters; the IME height changes on every animation frame.
    val imeInsets = WindowInsets.ime
    val imeDensity = LocalDensity.current
    val searchImeVisible by remember(imeInsets, imeDensity) {
        derivedStateOf { imeInsets.getBottom(imeDensity) > 0 }
    }
    val searchImeVisibleRef = StateRef({ searchImeVisible })
    ToshiakiThreadSearchEffects(
        opening = opening,
        focusManager = focusManager,
        isDrawerOpen = isDrawerOpen,
        keyboardController = keyboardController,
        onBack = onBack,
        dialogs = dialogs,
        searchActiveRef = searchActiveRef,
        searchBackDismissStagesRef = searchBackDismissStagesRef,
        search = search,
        searchImeVisibleRef = searchImeVisibleRef,
        searchQueryRef = searchQueryRef,
    )
    val drawerOpeningAllowed = !searchActive && quoteStack.isEmpty() &&
        replyPopupPosts.isEmpty() && contextPost == null && selectionState == null &&
        !extractionMenuOpen && !extractionKeywordOpen && otherMenuRoute == null
    SideEffect { onDrawerGestureAvailabilityChanged(drawerOpeningAllowed) }
    ThreadDrawerBackGestureHandler(
        enabled = !isDrawerOpen && drawerOpeningAllowed && !edgeSwipeGoesBack,
        onOpenDrawer = onOpenDrawer
    )
    val latestOnScrollAnchorObserved by rememberUpdatedState(onScrollAnchorObserved)
    val latestPersistScrollAnchor by rememberUpdatedState<suspend (ScrollAnchor) -> Unit> { persistScrollAnchor(it) }
    LaunchedEffect(tab.key, listState) {
        snapshotFlow {
            val anchor = buildCurrentScrollAnchor(visiblePosts, snapshot)
            (scrollRestoreCompleted && visiblePosts.isNotEmpty()) to anchor
        }
            .distinctUntilChanged()
            .collectLatest { (ready, anchor) ->
                if (!ready) return@collectLatest
                // Keep the exact close/Undo anchor in the parent's non-observable
                // holder without invalidating the full workspace on every frame.
                latestOnScrollAnchorObserved(tab.key, anchor)
                delay(500)
                latestPersistScrollAnchor(anchor)
            }
    }
    val threadCommands = toshiakiThreadCommandList(
        readAloud = readAloud,
        canUndoClose = canUndoClose,
        closeCurrentThreadFn = { closeCurrentThread() },
        opening = opening,
        dialogs = dialogs,
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        listState = listState,
        loadFn = { manual, refreshOnActivation, bypassCache -> load(manual, refreshOnActivation, bypassCache) },
        onCheckUpdates = onCheckUpdates,
        onOpenDrawer = onOpenDrawer,
        onOpenGallery = onOpenGallery,
        onOpenPost = onOpenPost,
        onToggleSelector = onToggleSelector,
        onUndoClose = onUndoClose,
        preferences = preferences,
        scope = scope,
        scrollToNewRepliesOrBottomFn = { scrollToNewRepliesOrBottom() },
        searchActiveState = searchActiveState,
        searchBackDismissStagesState = searchBackDismissStagesState,
        store = store,
        tabs = tabs,
        threadListLastIndex = threadListLastIndex,
        threadNgEnabled = threadNgEnabled,
        threadPrivacyEnabled = threadPrivacyEnabled,
    )
    ToshiakiThreadScaffold(
        opening = opening,
        readAloud = readAloud,
        boardDefaultTextRef = StateRef({ boardDefaultText }, { boardDefaultText = it }),
        compatWifiConnected = compatWifiConnected,
        dialogs = dialogs,
        deletionSummary = deletionSummary,
        designLoading = designLoading,
        focusManager = focusManager,
        hideDefaultNameAndSubject = hideDefaultNameAndSubject,
        imageNgPhashThreshold = imageNgPhashThreshold,
        isDrawerOpen = isDrawerOpen,
        keyboardController = keyboardController,
        latestNextTab = latestNextTab,
        latestPreviousTab = latestPreviousTab,
        latestSettlePagerSwipe = latestSettlePagerSwipe,
        listState = listState,
        loadFn = { manual, refreshOnActivation, bypassCache -> load(manual, refreshOnActivation, bypassCache) },
        manuallyMarkedNos = manuallyMarkedNos,
        newReplyMarkerPostNo = newReplyMarkerPostNo,
        ngRules = ngRules,
        commonNgRules = commonNgRules,
        onBack = onBack,
        onCheckUpdates = onCheckUpdates,
        onCloseDrawer = onCloseDrawer,
        onCloseTab = onCloseTab,
        onHeaderClick = { onHeaderClick(it) },
        onHeaderLongClick = { onHeaderLongClick(it) },
        onOpenDisplayOptions = onOpenDisplayOptions,
        onOpenDrawer = onOpenDrawer,
        onOpenHelp = onOpenHelp,
        onOpenPost = onOpenPost,
        onOpenSettings = onOpenSettings,
        onToolbarEdit = onToolbarEdit,
        openDrawerOnPostTap = openDrawerOnPostTap,
        openQuotePopup = { sourcePosition, query -> openQuotePopup(sourcePosition, query) },
        openUrl = openUrl,
        openViewerFromMediaUrl = { url, fallbackPost -> openViewerFromMediaUrl(url, fallbackPost) },
        openViewerFromThread = { openViewerFromThread(it) },
        otherMenuRouteRef = StateRef({ otherMenuRoute }, { otherMenuRoute = it }),
        ownPostNos = ownPostNos,
        pager = pager,
        pagerMovingRef = StateRef({ pagerMoving }),
        pagerNeighbor = pagerNeighbor,
        pagerNeighborSnapshot = pagerNeighborSnapshot,
        pagerOffset = pagerOffset,
        pagerTouchSlopPx = pagerTouchSlopPx,
        persistCurrentScrollAndSelectFn = { persistCurrentScrollAndSelect(it) },
        posterIdentityProgressRef = StateRef({ posterIdentityProgress }, { posterIdentityProgress = it }),
        preferences = preferences,
        saidaneDisplayMode = saidaneDisplayMode,
        saidaneExtractThreshold = saidaneExtractThreshold,
        scope = scope,
        viewerPosts = viewerPosts,
        searchActiveRef = StateRef({ searchActive }, { searchActive = it }),
        searchBackDismissStagesRef = StateRef({ searchBackDismissStages }, { searchBackDismissStages = it }),
        search = search,
        searchHitsByIndex = searchHitsByIndex,
        searchImeVisibleRef = StateRef({ searchImeVisible }),
        searchMatchIndexRef = StateRef({ searchMatchIndex }, { searchMatchIndex = it }),
        searchMatches = searchMatches,
        searchQueryRef = StateRef({ searchQuery }, { searchQuery = it }),
        selectorLongTapAction = selectorLongTapAction,
        selectorScale = selectorScale,
        selectorOpen = selectorOpen,
        selectorPresentation = selectorPresentation,
        showDeletedPosts = showDeletedPosts,
        simpleQuoteCount = simpleQuoteCount,
        stopReadAloudByUserFn = { stopReadAloudByUser(it) },
        store = store,
        tab = tab,
        tabs = tabs,
        tapPager = tapPager,
        threadAi = threadAi,
        threadCommands = threadCommands,
        threadFontSize = threadFontSize,
        threadFooterLabel = threadFooterLabel,
        threadHeaderCount = threadHeaderCount,
        threadNgChain = threadNgChain,
        threadNgEnabled = threadNgEnabled,
        threadPrivacyAlpha = threadPrivacyAlpha,
        threadPrivacyEnabled = threadPrivacyEnabled,
        threadPullRefreshEnabled = threadPullRefreshEnabled,
        threadThumbnailSize = threadThumbnailSize,
        threadTitleFontSize = threadTitleFontSize,
        threadUpsThumbMethod = threadUpsThumbMethod,
        threadUpsThumbnailSize = threadUpsThumbnailSize,
        toolbarItems = toolbarItems,
        touchScrollEnabled = touchScrollEnabled,
    )
    ToshiakiThreadScrollDialogHost(
        listState = listState,
        scope = scope,
        dialogs = dialogs,
        threadListLastIndex = threadListLastIndex,
    )
    LaunchedEffect(tab.key, listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is androidx.compose.foundation.interaction.DragInteraction.Start && readingAloud) speechFollow = false
        }
    }
    LaunchedEffect(readAloudDisplayPost?.postNo, speechFollow) {
        if (speechFollow && readingAloud) {
            val index = visiblePosts.indexOfFirst { it.postNo == readAloudDisplayPost?.postNo }
            if (index >= 0) listState.animateScrollToItem(index + threadHeaderCount)
        }
    }
    ToshiakiReadAloudDialogHost(
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        pauseReadAloudFn = { pauseReadAloud() },
        readAloud = readAloud,
        seekReadAloudCursorFn = { index, autoPlay -> seekReadAloudCursor(index, autoPlay) },
        opening = opening,
        startReadAloudFn = { startReadAloud(it) },
        stopReadAloudByUserFn = { stopReadAloudByUser(it) },
        store = store,
        threadFontSize = threadFontSize,
        visibleReadAloudIndex = { visibleReadAloudIndex() },
    )
    if (runningPageSave != null && visiblePageSaveProgress != null) {
        ToshiakiThreadSaveProgressDialog(
            progress = visiblePageSaveProgress,
            cancelRequested = runningPageSave.cancelRequested,
            onCancel = {
                runningPageSave.cancelRequested = true
                runningPageSave.job?.cancel()
            }
        )
    }
    mhtSaveFull?.let { full ->
        val mhtPinnedRequest = mhtSaveRequest
        val mhtFileSystem = fileSystem
        if (mhtPinnedRequest != null && mhtFileSystem != null) {
            val mhtLibrary = remember(mhtFileSystem, httpClient) {
                com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(mhtFileSystem, httpClient)
            }
            com.valoser.futacha.shared.ui.board.FutachaMhtSaveRun(mhtLibrary, mhtPinnedRequest, full) {
                mhtSaveFull = null
                mhtSaveRequest = null
            }
        }
    }
    ToshiakiThreadOtherMenuHost(
        archiveSearchOpenState = archiveSearchOpenState,
        autoScrollingState = autoScrollingState,
        canUndoClose = canUndoClose,
        clipboard = clipboard,
        closeCurrentThreadFn = { closeCurrentThread() },
        errorState = errorState,
        extractionKeywordOpenState = extractionKeywordOpenState,
        extractionKeywordState = extractionKeywordState,
        extractionMenuOpenState = extractionMenuOpenState,
        httpClient = httpClient,
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        listState = listState,
        managedNgKindsState = managedNgKindsState,
        ngRules = ngRules,
        onCheckUpdates = onCheckUpdates,
        onOpenCommonNg = onOpenCommonNg,
        onUndoClose = onUndoClose,
        openUrl = openUrl,
        openInBrowser = openInBrowser,
        otherMenuRouteRef = StateRef({ otherMenuRoute }, { otherMenuRoute = it }),
        otherMenuRouteState = otherMenuRouteState,
        ownPostNos = ownPostNos,
        preferences = preferences,
        quoteExtractThreshold = quoteExtractThreshold,
        quoteStackState = quoteStackState,
        readingAloudState = readingAloudState,
        replyPopupPostsState = replyPopupPostsState,
        saidaneExtractThreshold = saidaneExtractThreshold,
        saveCompatPageFn = { saveCompatPage(it) },
        scope = scope,
        scrollToNewRepliesOrBottomFn = { scrollToNewRepliesOrBottom() },
        searchActiveState = searchActiveState,
        searchBackDismissStagesState = searchBackDismissStagesState,
        share = share,
        snapshotState = snapshotState,
        startReadAloudFn = { startReadAloud(it) },
        stopReadAloudByUserFn = { stopReadAloudByUser(it) },
        store = store,
        tab = tab,
        threadAi = threadAi,
        threadListLastIndex = threadListLastIndex,
        threadNgEnabled = threadNgEnabled,
        toolbarItems = toolbarItems,
        readAloud = readAloud,
        visibleReadAloudIndex = { visibleReadAloudIndex() },
    )
    managedNgKinds?.let { kinds ->
        ToshiakiThreadNgManagementDialog(
            kinds = kinds,
            tab = tab,
            ngRules = ngRules,
            store = store,
            imageNgPhashThreshold = imageNgPhashThreshold,
            errorState = errorState,
            managedNgKindsState = managedNgKindsState,
            launchStore = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) }
        )
    }
    ToshiakiThreadArchiveSearchHost(
        archiveBaseUrl = archiveBaseUrl,
        archiveSearchHistory = archiveSearchHistory,
        archiveSearchNoticeHidden = archiveSearchNoticeHidden,
        dialogs = dialogs,
        httpClient = httpClient,
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        localHistory = localHistory,
        onOpenArchiveItem = onOpenArchiveItem,
        store = store,
        tab = tab,
    )
    ToshiakiHeaderExtractionHost(
        dialogs = dialogs,
        openHeaderExtraction = { post, kind -> openHeaderExtraction(post, kind) },
    )

    ToshiakiThreadQuotePopups(
        relatedPostCandidates = visiblePosts,
        ownPostNos = ownPostNos,
        threadFontSize = threadFontSize,
        threadThumbnailSize = threadThumbnailSize,
        threadUpsThumbnailSize = threadUpsThumbnailSize,
        threadUpsThumbMethod = threadUpsThumbMethod,
        compatWifiConnected = compatWifiConnected,
        hideDefaultNameAndSubject = hideDefaultNameAndSubject,
        simpleQuoteCount = simpleQuoteCount,
        saidaneDisplayMode = saidaneDisplayMode,
        saidaneExtractThreshold = saidaneExtractThreshold,
        threadPrivacyEnabled = threadPrivacyEnabled,
        threadPrivacyAlpha = threadPrivacyAlpha,
        preferences = preferences,
        storedPostDeleteKey = storedPostDeleteKey,
        openUrl = openUrl,
        openQuotePopup = { sourcePosition, query -> openQuotePopup(sourcePosition, query) },
        openViewerFromMediaUrl = { url, fallbackPost -> openViewerFromMediaUrl(url, fallbackPost) },
        openViewerFromThread = { openViewerFromThread(it) },
        onHeaderClick = { onHeaderClick(it) },
        onHeaderLongClick = { onHeaderLongClick(it) },
        replyPopupPostsState = replyPopupPostsState,
        replyPopupAnchorYState = replyPopupAnchorYState,
        threadContentTopPxState = threadContentTopPxState,
        posterIdentityProgressState = posterIdentityProgressState,
        quoteStackState = quoteStackState,
        snapshotState = snapshotState,
        errorState = errorState,
        contextPostState = contextPostState,
        mediaContextPostState = mediaContextPostState,
        delPostState = delPostState,
        deletePostState = deletePostState,
        deletePasswordState = deletePasswordState,
        deleteImageOnlyState = deleteImageOnlyState
    )
    ToshiakiPostContextMenuHost(
        dialogs = dialogs,
        contextPostState = contextPostState,
        delPostState = delPostState,
        deleteImageOnlyState = deleteImageOnlyState,
        deletePasswordState = deletePasswordState,
        deletePostState = deletePostState,
        opening = opening,
        listState = listState,
        ngPostState = ngPostState,
        onHeaderLongClickFn = { onHeaderLongClick(it) },
        onQuickReply = onQuickReply,
        outlivingWork = outlivingWork,
        preferences = preferences,
        quoteStackState = quoteStackState,
        replyPopupPostsState = replyPopupPostsState,
        repository = repository,
        scope = scope,
        selectionStateHolder = selectionStateHolder,
        snapshotState = snapshotState,
        store = store,
        storedPostDeleteKey = storedPostDeleteKey,
        tab = tab,
        threadHeaderCount = threadHeaderCount,
    )
    ToshiakiDelReportHost(
        dialogs = dialogs,
        sendPostReportFn = { post, alsoNg -> sendPostReport(post, alsoNg) },
    )
    selectionState?.let { selection ->
        ToshiakiThreadPostSelectionDialog(
            selection = selection,
            clipboard = clipboard,
            openUrl = openUrl,
            onOpenPostWithText = onOpenPostWithText,
            selectionStateHolder = selectionStateHolder,
            errorState = errorState
        )
    }
    ToshiakiPostNgHost(
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        dialogs = dialogs,
        outlivingWork = outlivingWork,
        store = store,
        tab = tab,
    )
    ToshiakiThreadDeleteDialogHost(
        dialogs = dialogs,
        deleteKeyBoardUrl = deleteKeyBoardUrl,
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        loadFn = { manual, refreshOnActivation, bypassCache -> load(manual, refreshOnActivation, bypassCache) },
        outlivingWork = outlivingWork,
        repository = repository,
        scope = scope,
        opening = opening,
        stateStore = stateStore,
        store = store,
        tab = tab,
    )
    ToshiakiThreadExtractionDialogs(
        tab = tab,
        ngRules = ngRules,
        aiHiddenPostNos = threadAi.hiddenPostNos,
        ownPostNos = ownPostNos,
        saidaneExtractThreshold = saidaneExtractThreshold,
        quoteExtractThreshold = quoteExtractThreshold,
        scope = scope,
        extractionMenuOpenState = extractionMenuOpenState,
        extractionKeywordOpenState = extractionKeywordOpenState,
        extractionKeywordState = extractionKeywordState,
        snapshotState = snapshotState,
        quoteStackState = quoteStackState
    )
    ToshiakiMediaContextMenuHost(
        ascii2dRegisterPostState = ascii2dRegisterPostState,
        ascii2dRegistrationUrlState = ascii2dRegistrationUrlState,
        choosePhotoSaveDestination = choosePhotoSaveDestination,
        clipboard = clipboard,
        errorState = errorState,
        fileSystem = fileSystem,
        imageNgRegistrationState = imageNgRegistrationState,
        longRunningScope = longRunningScope,
        dialogs = dialogs,
        mediaContextPostState = mediaContextPostState,
        mediaSaver = mediaSaver,
        onSaveNotice = onSaveNotice,
        searchUrlTargetFn = { post, target -> searchUrlTarget(post, target) },
        openInBrowser = openInBrowser,
        preferences = preferences,
        scope = scope,
        searchAscii2dFn = { searchAscii2d(it) },
        searchFileTargetFn = { post, target -> searchFileTarget(post, target) },
        searchGoogleFn = { post, mode -> searchGoogle(post, mode) },
        share = share,
        tab = tab,
        thumbnailReloadTokensState = thumbnailReloadTokensState,
        withSaveDestination = withSaveDestination,
    )
    ToshiakiImageNgRegistrationHost(
        opening = opening,
        httpClient = httpClient,
        dialogs = dialogs,
        launchThreadStoreSafelyFn = { operation, userMessage, block -> launchThreadStoreSafely(operation, userMessage, block) },
        outlivingWork = outlivingWork,
        store = store,
        tab = tab,
    )
    ToshiakiAscii2dRegisterHost(
        dialogs = dialogs,
        opening = opening,
        store = store,
    )
    opening.imageSearches.shown?.let { result ->
        ToshiakiReverseImageSearchScreen(
            result = result,
            cookieRepository = cookieRepository,
            onClose = { opening.imageSearches.close() },
            onOpenExternal = openUrl
        )
    }
}
