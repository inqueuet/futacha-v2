@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.ui.lazy.uniqueItemsIndexed
import com.valoser.futacha.shared.ui.TabStripScale
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.valoser.futacha.shared.classic.ClassicBoardDefaultText
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.classic.ClassicPosterIdentityProgress
import com.valoser.futacha.shared.classic.ClassicManualRefreshNotice
import com.valoser.futacha.shared.classic.message
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.SoftwareKeyboardController
@Composable
internal fun ToshiakiThreadScaffold(
    opening: ToshiakiThreadOpeningState,
    readAloud: ToshiakiReadAloudState,
    boardDefaultTextRef: StateRef<ClassicBoardDefaultText>,
    compatWifiConnected: Boolean,
    dialogs: ToshiakiThreadDialogState,
    deletionSummary: String?,
    designLoading: String,
    focusManager: FocusManager,
    hideDefaultNameAndSubject: Boolean,
    imageNgPhashThreshold: Int,
    isDrawerOpen: Boolean,
    keyboardController: SoftwareKeyboardController?,
    latestNextTab: State<ClassicTab?>,
    latestPreviousTab: State<ClassicTab?>,
    latestSettlePagerSwipe: State<(Float) -> Unit>,
    listState: LazyListState,
    loadFn: suspend (Boolean, Boolean, Boolean) -> Unit,
    manuallyMarkedNos: MutableSet<String>,
    newReplyMarkerPostNo: String?,
    ngRules: List<ClassicNgRule>,
    commonNgRules: List<ClassicNgRule>,
    onBack: () -> Unit,
    onCheckUpdates: () -> Unit,
    onCloseDrawer: () -> Unit,
    onCloseTab: (ClassicTab) -> Unit,
    onHeaderClick: (ClassicPostSnapshot) -> Unit,
    onHeaderLongClick: (ClassicPostSnapshot) -> Unit,
    onOpenDisplayOptions: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenPost: () -> Unit,
    onOpenSettings: () -> Unit,
    onToolbarEdit: () -> Unit,
    openDrawerOnPostTap: Boolean,
    openQuotePopup: (Int, String) -> Unit,
    openUrl: (String) -> Unit,
    openViewerFromMediaUrl: (String, ClassicPostSnapshot) -> Boolean,
    openViewerFromThread: (ClassicPostSnapshot) -> Boolean,
    otherMenuRouteRef: StateRef<ClassicOtherMenuRoute?>,
    ownPostNos: Set<String>,
    pager: ToshiakiThreadPagerState,
    pagerMovingRef: StateRef<Boolean>,
    pagerNeighbor: ClassicTab?,
    pagerNeighborSnapshot: ClassicThreadSnapshot?,
    pagerOffset: Animatable<Float, AnimationVector1D>,
    pagerTouchSlopPx: Float,
    persistCurrentScrollAndSelectFn: (ClassicTab) -> Unit,
    posterIdentityProgressRef: StateRef<Map<String, List<ClassicPosterIdentityProgress>>>,
    preferences: Map<String, String>,
    saidaneDisplayMode: String,
    saidaneExtractThreshold: Int,
    scope: CoroutineScope,
    viewerPosts: ToshiakiThreadViewerPostsState,
    searchActiveRef: StateRef<Boolean>,
    searchBackDismissStagesRef: StateRef<Int>,
    search: ToshiakiThreadSearchState,
    searchHitsByIndex: Map<Int, ToshiakiThreadSearchHit>,
    searchImeVisibleRef: StateRef<Boolean>,
    searchMatchIndexRef: StateRef<Int>,
    searchMatches: List<Int>,
    searchQueryRef: StateRef<String>,
    selectorLongTapAction: String,
    selectorScale: TabStripScale,
    selectorOpen: Boolean,
    selectorPresentation: SelectorPresentation,
    showDeletedPosts: Boolean,
    simpleQuoteCount: Boolean,
    stopReadAloudByUserFn: (String?) -> Unit,
    store: ClassicStore,
    tab: ClassicTab,
    tabs: List<ClassicTab>,
    tapPager: ToshiakiTapPager,
    threadAi: ToshiakiThreadAiState,
    threadCommands: List<ToshiakiToolbarCommand>,
    threadFontSize: Int,
    threadFooterLabel: String?,
    threadHeaderCount: Int,
    threadNgChain: Boolean,
    threadNgEnabled: Boolean,
    threadPrivacyAlpha: Float,
    threadPrivacyEnabled: Boolean,
    threadPullRefreshEnabled: Boolean,
    threadThumbnailSize: Int,
    threadTitleFontSize: Int?,
    threadUpsThumbMethod: String,
    threadUpsThumbnailSize: Int,
    toolbarItems: List<ClassicToolbarItem>,
    touchScrollEnabled: Boolean,
) {
    var aiRetry by opening.aiRetryState
    var autoScrollTouchGeneration by readAloud.autoScrollTouchGenerationState
    var autoScrolling by readAloud.autoScrollingState
    var boardDefaultText by boardDefaultTextRef
    var contextPost by dialogs.contextPostState
    var error by opening.errorState
    var loading by opening.loadingState
    var manualRefreshNotice by opening.manualRefreshNoticeState
    var mediaContextPost by dialogs.mediaContextPostState
    var newReplyNotice by opening.newReplyNoticeState
    var openingNotice by opening.openingNoticeState
    var otherMenuRoute by otherMenuRouteRef
    var ownReplyIncreases by opening.ownReplyIncreasesState
    var ownReplyNotice by opening.ownReplyNoticeState
    var pagerDragUpdateJob by pager.pagerDragUpdateJobState
    val pagerMoving by pagerMovingRef
    var pagerWidthPx by pager.pagerWidthPxState
    var posterIdentityProgress by posterIdentityProgressRef
    var quoteStack by dialogs.quoteStackState
    var readAloudDialogOpen by readAloud.readAloudDialogOpenState
    var readingAloud by readAloud.readingAloudState
    var scrollRestoreCompleted by viewerPosts.scrollRestoreCompletedState
    var searchActive by searchActiveRef
    var searchBackDismissStages by searchBackDismissStagesRef
    var searchFieldFocused by search.searchFieldFocusedState
    var searchFocusLostWhileImeVisible by search.searchFocusLostWhileImeVisibleState
    val searchImeVisible by searchImeVisibleRef
    var searchMatchIndex by searchMatchIndexRef
    var searchQuery by searchQueryRef
    var snapshot by opening.snapshotState
    var speechFollow by readAloud.speechFollowState
    var threadContentTopPx by dialogs.threadContentTopPxState
    var thumbnailReloadTokens by dialogs.thumbnailReloadTokensState
    var treeDepthByPostNo by opening.treeDepthByPostNoState
    var visiblePosts by opening.visiblePostsState
    suspend fun load(manual: Boolean, refreshOnActivation: Boolean = false, bypassCache: Boolean = false) = loadFn(manual, refreshOnActivation, bypassCache)
    fun persistCurrentScrollAndSelect(target: ClassicTab) = persistCurrentScrollAndSelectFn(target)
    fun stopReadAloudByUser(message: String? = null) = stopReadAloudByUserFn(message)
    Scaffold(
        containerColor = ToshiakiFutabaBackground,
        topBar = {
            Column {
                    if (searchActive) {
                        ToshiakiSearchTopBar(
                            query = searchQuery,
                            matchIndex = searchMatchIndex,
                            matchCount = searchMatches.size,
                            onQueryChanged = {
                                searchQuery = it
                                searchMatchIndex = 0
                            },
                            onFocusChanged = { focused ->
                                if (!focused && searchImeVisible) {
                                    searchFocusLostWhileImeVisible = true
                                }
                                searchFieldFocused = focused
                                if (focused) searchBackDismissStages = 2
                            },
                            onPrevious = {
                                if (searchMatches.isNotEmpty()) {
                                    searchMatchIndex = (searchMatchIndex - 1 + searchMatches.size) % searchMatches.size
                                    scope.launch {
                                        listState.scrollToItem(
                                            toshiakiThreadListIndexOfPost(searchMatches[searchMatchIndex], threadHeaderCount)
                                        )
                                    }
                                }
                            },
                            onNext = {
                                if (searchMatches.isNotEmpty()) {
                                    searchMatchIndex = (searchMatchIndex + 1) % searchMatches.size
                                    scope.launch {
                                        listState.scrollToItem(
                                            toshiakiThreadListIndexOfPost(searchMatches[searchMatchIndex], threadHeaderCount)
                                        )
                                    }
                                }
                            },
                            onClose = {
                                keyboardController?.hide()
                                focusManager.clearFocus(force = true)
                                searchFieldFocused = false
                                searchFocusLostWhileImeVisible = false
                                searchBackDismissStages = 0
                                searchActive = false
                                searchQuery = ""
                            }
                        )
                    } else {
                        ToshiakiTopBar(
                            tab.title,
                            buildString {
                                if (tab.isDead) {
                                    append("落ち")
                                } else {
                                    append((snapshot?.posts?.size?.minus(1)?.coerceAtLeast(0)) ?: tab.replyCount)
                                    append("レス")
                                }
                                snapshot?.expiresAtLabel
                                    ?.trim()
                                    ?.takeIf(String::isNotEmpty)
                                    ?.let { append(" ").append(it) }
                            },
                            onBack,
                            onOpenDrawer = onOpenDrawer,
                            isDrawerOpen = isDrawerOpen,
                            onCloseDrawer = onCloseDrawer,
                            onSearch = {
                                quoteStack = emptyList()
                                searchBackDismissStages = 2
                                searchActive = true
                            },
                            onToolbarEdit = onToolbarEdit,
                            onDisplayOptions = onOpenDisplayOptions,
                            onSettings = onOpenSettings,
                            onOpenHelp = onOpenHelp,
                            titleAppearance = com.valoser.futacha.shared.ui.privacy.LocalPrivacyMode.current?.options?.compatTitle
                                ?: com.valoser.futacha.shared.ui.privacy.PrivateTitle.NORMAL,
                            titleFontSp = threadTitleFontSize
                        )
                    }
                    if (readingAloud && !readAloudDialogOpen) Row {
                        TextButton(onClick = { speechFollow = true }) { Text(if (speechFollow) "読み上げに追従中" else "追従を再開") }
                        TextButton(onClick = { readAloudDialogOpen = true }) { Text("読み上げ操作") }
                        TextButton(onClick = { stopReadAloudByUser() }) { Text("停止") }
                    }
                    ToshiakiTitleStrip(tabs, tab)
                    com.valoser.futacha.shared.ui.aimoge.AimogeSupportBannerBar(tab.canonicalUrl)
                    ToshiakiThreadAiPanel(threadAi, onRetry = { aiRetry++ })
                }
        },
        bottomBar = {
            Column {
                if (selectorOpen && selectorPresentation == SelectorPresentation.ABOVE) ToshiakiTabSelector(
                    tabs = tabs,
                    currentTabKey = tab.key,
                    threadContext = true,
                    onSelect = { persistCurrentScrollAndSelect(it) },
                    onClose = onCloseTab,
                    onReply = onOpenPost,
                    onCheckUpdates = onCheckUpdates,
                    onReload = { scope.launch { load(manual = true) } },
                    scale = selectorScale,
                    longTapAction = selectorLongTapAction,
                    privacyAlpha = if (threadPrivacyEnabled) toshiakiPrivacyContentAlpha(threadPrivacyAlpha) else 1f
                )
                ToshiakiToolbar(
                    surface = ClassicToolbarSurface.THREAD,
                    commands = threadCommands,
                    items = toolbarItems,
                    onOther = { otherMenuRoute = ClassicOtherMenuRoute.THREAD_ROOT }
                )
            }
        }
    ) { padding ->
        val contentTopPx = with(LocalDensity.current) {
            padding.calculateTopPadding().roundToPx()
        }
        SideEffect { threadContentTopPx = contentTopPx }
        val drawerEdgeWidthPx = with(LocalDensity.current) {
            TOSHIAKI_DRAWER_EDGE_GESTURE_WIDTH_DP.dp.toPx()
        }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .testTag("compat-thread-pager")
                    .clipToBounds()
                    .onSizeChanged { pagerWidthPx = it.width }
        ) {
            if (pagerNeighbor != null && pagerWidthPx > 0 && pagerMoving) {
                ToshiakiThreadPagerNeighborPreview(
                    tab = pagerNeighbor,
                    snapshot = pagerNeighborSnapshot,
                    fontSize = threadFontSize,
                    thumbnailSize = threadThumbnailSize,
                    upsThumbnailSize = threadUpsThumbnailSize,
                    upsThumbnailMethod = threadUpsThumbMethod,
                    wifiConnected = compatWifiConnected,
                    privacyAlpha = if (threadPrivacyEnabled) {
                        toshiakiPrivacyContentAlpha(threadPrivacyAlpha)
                    } else 1f,
                    hideDefaultNameAndSubject = hideDefaultNameAndSubject,
                    simpleQuoteCount = simpleQuoteCount,
                    saidaneDisplayMode = saidaneDisplayMode,
                    saidaneThreshold = saidaneExtractThreshold,
                    showDeletedPosts = showDeletedPosts,
                    ngEnabled = threadNgEnabled,
                    ngChain = threadNgChain,
                    // The thread swiped in hides what its own screen will: the common NG too.
                    ngRules = ngRules + commonNgRules,
                    imagePhashes = rememberCompatNeighborStoredImagePhashes(store, pagerNeighborSnapshot, ngRules),
                    aiHiddenPostNos = if (threadAi.moderationEnabled) LocalCompatAiPreviewCache.current?.hidden(pagerNeighborSnapshot).orEmpty() else emptySet(),
                    imageNgPhashThreshold = imageNgPhashThreshold,
                    modifier = Modifier
                        .fillMaxSize()
                        .offset {
                            IntOffset(
                                (if (pagerOffset.value < 0f) pagerWidthPx else -pagerWidthPx) + pagerOffset.value.roundToInt(),
                                0
                            )
                        }
                )
            }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { translationX = pagerOffset.value }
                    // This must be attached to the visible thread surface.  A
                    // separate fillMaxSize sibling behind this box does not
                    // receive pointer input once the LazyColumn is drawn above
                    // it, which made the reference app-compatible left-edge drawer swipe
                    // appear to work only on empty space.
                    // `tabs` is deliberately not a key: a store re-emission
                    // (for example a persisted scroll anchor) would cancel an
                    // in-progress swipe and leave pagerOffset unsettled. The
                    // gesture reads the latest neighbours through state holders.
                    .pointerInput(
                        tab.key,
                        pagerWidthPx,
                        drawerEdgeWidthPx,
                        TOSHIAKI_DRAWER_EDGE_GESTURE_WIDTH_DP
                    ) {
                        // Lock the gesture to the first dominant axis instead
                        // of letting a later diagonal move cancel the pager.
                        // This keeps a deliberate horizontal swipe alive while
                        // still returning ordinary vertical drags to the list.
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial
                            )
                            val deferToDrawer = toshiakiPagerShouldDeferToDrawer(
                                downX = down.position.x,
                                drawerEdgeWidthPx = drawerEdgeWidthPx
                            )
                            var totalDx = 0f
                            var totalDy = 0f
                            var horizontal = false
                            var finished = false
                            var gesturePagerOffset = pagerOffset.value
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (horizontal && !deferToDrawer) latestSettlePagerSwipe.value(gesturePagerOffset)
                                    finished = true
                                    break
                                }
                                // ModalNavigationDrawer's edge recognizer lives
                                // above this surface.  Do not consume any part
                                // of an edge-started gesture, or the pager will
                                // win whenever the active tab is not first.
                                if (deferToDrawer) continue
                                val dx = change.position.x - change.previousPosition.x
                                val dy = change.position.y - change.previousPosition.y
                                totalDx += dx
                                totalDy += dy
                                if (!horizontal) {
                                    when (toshiakiPagerGestureAxis(totalDx, totalDy, pagerTouchSlopPx)) {
                                        ToshiakiPagerGestureAxis.HORIZONTAL -> horizontal = true
                                        ToshiakiPagerGestureAxis.VERTICAL -> {
                                            // Once the drag is clearly vertical,
                                            // return it to LazyColumn/pull-refresh.
                                            finished = true
                                            break
                                        }
                                        ToshiakiPagerGestureAxis.UNDECIDED -> Unit
                                    }
                                }
                                if (horizontal) {
                                    change.consume()
                                }
                                if (horizontal) {
                                    val hasAdjacent = if (totalDx < 0f) {
                                        latestNextTab.value != null
                                    } else {
                                        latestPreviousTab.value != null
                                    }
                                    val resistance = if (hasAdjacent) 1f else 0.22f
                                    val width = pagerWidthPx.toFloat().coerceAtLeast(1f)
                                    gesturePagerOffset = (gesturePagerOffset + dx * resistance)
                                        .coerceIn(-width * 0.72f, width * 0.72f)
                                    pagerDragUpdateJob?.cancel()
                                    pagerDragUpdateJob = scope.launch {
                                        pagerOffset.snapTo(gesturePagerOffset)
                                    }
                                }
                            }
                            if (!finished && horizontal) latestSettlePagerSwipe.value(gesturePagerOffset)
                        }
                    }
            ) {
                ToshiakiBidirectionalPullRefresh(
                    enabled = threadPullRefreshEnabled,
                    refreshing = loading,
                    canScrollBackward = { listState.canScrollBackward },
                    canScrollForward = { listState.canScrollForward },
                    onRefresh = { load(manual = true) },
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(touchScrollEnabled, listState) {
                            if (touchScrollEnabled) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    // 参考アプリ のタッチスクロールはタップ（指が動かない）だけ。ドラッグ・フリックの後に
                                    // 1画面ずつ足して跳ねていた（あいもげスレ01a1e1d7「スクロールがおかしい」）。
                                    var moved = false
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                            ?: break
                                        if (toshiakiTouchScrollMoved(change.position - down.position, viewConfiguration.touchSlop)) moved = true
                                        if (!change.pressed) {
                                            if (moved || change.isConsumed) break
                                            val viewport = listState.layoutInfo.viewportEndOffset -
                                                listState.layoutInfo.viewportStartOffset
                                            val action = toshiakiTouchScrollAction(
                                                down.position.y,
                                                viewport.toFloat()
                                            )
                                            val page = (viewport * 0.82f).coerceAtLeast(1f)
                                            when (action) {
                                                ToshiakiTouchScrollAction.PAGE_UP -> {
                                                    change.consume()
                                                    tapPager.page(scope, listState, -page)
                                                }
                                                ToshiakiTouchScrollAction.PAGE_DOWN -> {
                                                    change.consume()
                                                    tapPager.page(scope, listState, page)
                                                }
                                                ToshiakiTouchScrollAction.NONE -> Unit
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                        },
                    testTag = "compat-thread-pull-refresh"
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("compat-thread-list")
                            .pointerInput(autoScrolling, tab.key) {
                                if (autoScrolling) {
                                    awaitEachGesture {
                                        awaitFirstDown(
                                            requireUnconsumed = false,
                                            pass = PointerEventPass.Initial
                                        )
                                        // reference app pauses the automatic
                                        // scroller for five seconds after any
                                        // touch, including links and headers.
                                        autoScrollTouchGeneration++
                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                            },
                        // OVER is deliberately drawn above the thread pager.
                        // Leave one selector row after the final list item so
                        // the expiration footer can still be scrolled fully
                        // above it instead of being hidden behind the tabs.
                        contentPadding = PaddingValues(
                            bottom = if (
                                selectorOpen && selectorPresentation == SelectorPresentation.OVER
                            ) 40.dp else 0.dp
                        )
                    ) {
                        toshiakiThreadNoticeForDisplay(snapshot?.deletedNotice)?.let { notice ->
                            item(key = "compat-thread-deleted-notice") {
                                Text(
                                    text = notice,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("compat-thread-deleted-notice")
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    color = Color.Red,
                                    fontSize = 13.sp
                                )
                            }
                        }
                        uniqueItemsIndexed(visiblePosts, key = { _, post -> "${post.postNo}:${post.position}" }) { postIndex, post ->
                            val searchHit = searchHitsByIndex[postIndex]
                            ToshiakiPostRow(
                                post,
                                modifier = Modifier.padding(start = ((treeDepthByPostNo[post.postNo] ?: 0) * 18).coerceAtMost(108).dp),
                                manuallyMarked = post.postNo in manuallyMarkedNos,
                                ownPostNos = ownPostNos,
                                deletionSummary = deletionSummary.takeIf { post.postNo == snapshot?.posts?.firstOrNull()?.postNo },
                                fontSize = threadFontSize,
                                thumbnailSize = threadThumbnailSize,
                                upsThumbnailSize = threadUpsThumbnailSize,
                                upsThumbnailMethod = threadUpsThumbMethod,
                                wifiConnected = compatWifiConnected,
                        privacyAlpha = if (threadPrivacyEnabled) {
                            toshiakiPrivacyContentAlpha(threadPrivacyAlpha)
                        } else 1f,
                                hideDefaultNameAndSubject = hideDefaultNameAndSubject,
                                boardDefaultText = boardDefaultText,
                                simpleQuoteCount = simpleQuoteCount,
                                saidaneDisplayMode = saidaneDisplayMode,
                                saidaneThreshold = saidaneExtractThreshold,
                                posterIdentityProgress = posterIdentityProgress[post.postNo].orEmpty(),
                                searchHit = searchHit != null,
                                searchRanges = searchHit?.textRanges.orEmpty(),
                                newReplyCount = newReplyNotice
                                    ?.takeIf { newReplyMarkerPostNo == post.postNo }
                                ?.count,
                                ownReplyIncrease = ownReplyIncreases.firstOrNull { it.postNo == post.postNo }?.count,
                                onClick = { if (openDrawerOnPostTap) onOpenDrawer() },
                                onQuoteClick = { query -> openQuotePopup(post.position, query) },
                                onUrlClick = openUrl,
                                onMediaUrlClick = { url ->
                                    if (!openViewerFromMediaUrl(url, post)) openUrl(url)
                                },
                                onLongClick = { contextPost = post },
                                onHeaderClick = { onHeaderClick(post) },
                                onHeaderLongClick = { onHeaderLongClick(post) },
                                thumbnailReloadToken = thumbnailReloadTokens[post.postNo] ?: 0L,
                                // A picture not in the viewer's list (hidden by NG) does nothing, as before.
                                onMediaClick = { val _ = openViewerFromThread(post) },
                                onMediaLongClick = { mediaContextPost = post }
                            )
                        }
                        threadFooterLabel?.let { footerLabel ->
                            item(key = "compat-thread-footer") {
                                Text(
                                    text = footerLabel,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("compat-thread-footer")
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    textAlign = TextAlign.Center,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (tab.isDead) Color(0xFFB71C1C) else Color(0xFF8A8A8A)
                            )
                        }
                    }
                    }
                    // A tab change installs the new post list before the
                    // post-number/offset anchor can be applied.  Do not let
                    // that intermediate LazyColumn frame expose No.0 and the
                    // following posts; the reference pager keeps the page
                    // visually stable until restoration has completed.
                    if (snapshot != null && !scrollRestoreCompleted) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                                .zIndex(10f)
                        )
                    }
                    ToshiakiFastScrollbar(
                        enabled = preferences.classicPreferenceValue(
                            "thread", "threadFastScroll", "高速スクロールバー"
                        ) == "ON",
                        totalItems = visiblePosts.size + if (threadFooterLabel != null) 1 else 0,
                        listState = listState
                    )
                    ToshiakiScrollIndicator(
                        enabled = toshiakiShowsScrollIndicator(
                            preferences.classicPreferenceValue("thread", TOSHIAKI_THREAD_SCROLL_BAR_KEY) == "ON",
                            preferences.classicPreferenceValue("thread", "threadFastScroll", "高速スクロールバー") == "ON"
                        ),
                        listState = listState
                    )
                }
                if (loading && snapshot == null) ToshiakiLoadingIndicator(
                    style = designLoading,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("compat-thread-initial-loading"),
                    size = 50.dp
                )
                // may 1447462450: what the catalog found out (隔離・削除・落ち) is shown on the thread as a thin band.
                val catalogStatus by produceState<ClassicCatalogDroppedClass?>(null, tab.key, tab.isDead, tab.isIsolated, tab.isDeleted, snapshot?.revision) {
                    value = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                        toshiakiThreadCatalogStatus(tab, store.loadDroppedCatalogItems(tab.boardKey))
                    }.getOrElse { failure ->
                        // A band that adds to the thread: without it the thread is shown as before.
                        Logger.e("CompatibilityThread", "What the catalog found out could not be read", failure)
                        null
                    }
                }
                catalogStatus?.let { status -> ToshiakiThreadStatusBand(status, Modifier.align(Alignment.TopCenter)) }
                // may 1448793302: at the bottom it covered the posts; shown in the middle like this screen's other notices.
                // An error takes the middle; the opening notice then gives way so the two never overlap.
                if (error == null) openingNotice?.let { Text(it, Modifier.align(Alignment.Center).padding(horizontal = 24.dp)
                    .background(Color(0xFF343434).copy(alpha = 0.92f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp).testTag("compat-thread-opening-summary"), color = Color.White) }
                error?.let { Text(it, modifier = Modifier.align(Alignment.Center).background(Color(0xFF646464), RoundedCornerShape(22.dp)).padding(12.dp), color = Color.White) }
            }
            // The OVER selector is owned by the Activity-level workspace in
            // the reference app. Keep it outside the translated pager page so
            // it stays fixed during a horizontal thread swipe (#58).
            if (selectorOpen && selectorPresentation == SelectorPresentation.OVER) {
                ToshiakiTabSelector(
                    tabs = tabs,
                    currentTabKey = tab.key,
                    threadContext = true,
                    privacyAlpha = if (threadPrivacyEnabled) toshiakiPrivacyContentAlpha(threadPrivacyAlpha) else 1f,
                    onSelect = { persistCurrentScrollAndSelect(it) },
                    onClose = onCloseTab,
                    onReply = onOpenPost,
                    onCheckUpdates = onCheckUpdates,
                    onReload = { scope.launch { load(manual = true) } },
                    scale = selectorScale,
                    longTapAction = selectorLongTapAction,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
            if (ownReplyNotice.isNotEmpty()) {
                // A-071: the reference app's red toast: the own post's text and 「返信あり Nレス」. A tap closes it.
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                        .testTag("compat-own-reply-notice")
                        .background(TOSHIAKI_OWN_REPLY_NOTICE_COLOR, RoundedCornerShape(12.dp))
                        .clickable { ownReplyNotice = emptyList() }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    ownReplyNotice.take(3).forEach { increase ->
                        if (increase.excerpt.isNotEmpty()) Text(increase.excerpt, color = Color.White, fontSize = 13.sp, maxLines = 1)
                        Text("返信あり ${increase.count}レス", color = Color.White, fontSize = 14.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
            }
            manualRefreshNotice?.let { notice ->
                Text(
                    text = notice.message(),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("compat-manual-refresh-notice")
                        .background(
                            if (notice is ClassicManualRefreshNotice.NewReplies) Color(0xFF80CBC4)
                            else Color(0xFF646464),
                            RoundedCornerShape(22.dp)
                        )
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    color = Color.White
                )
            }
        }
    }
}
