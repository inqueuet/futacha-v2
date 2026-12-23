@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.rememberCallback
import com.valoser.futacha.shared.ui.rememberSuspendCallback
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mode.ModeVolumeKey
import com.valoser.futacha.shared.classic.ClassicThreadNgFilterCacheHolder
import com.valoser.futacha.shared.classic.filterCompatThreadPostsCached
import com.valoser.futacha.shared.classic.withoutNgChain
import com.valoser.futacha.shared.classic.buildCompatThreadNgRuleIndex
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.threadIdParameter
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.isLegacyCompatImeBackBehavior
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.SoftwareKeyboardController
import com.valoser.futacha.shared.ui.FutachaAppLockHolder
import com.valoser.futacha.shared.mode.VolumeKeyBus
import com.valoser.futacha.shared.ui.board.thread.ThreadOpeningSummaryTracker
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.classic.CLASSIC_AUTO_SCROLL_TOUCH_PAUSE_MILLIS
import com.valoser.futacha.shared.classic.runCompatAutoScroll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay

@Composable
internal fun ToshiakiThreadReadAloudMediaEffect(
    moveReadAloudCursor: (Int) -> Unit,
    pauseReadAloud: () -> Unit,
    readAloud: ToshiakiReadAloudState,
    opening: ToshiakiThreadOpeningState,
    startReadAloudFn: (Int) -> Unit,
    stopReadAloudByUserFn: (String?) -> Unit,
    tab: ClassicTab,
    visibleReadAloudIndex: () -> Int,
) {
    var readAloudCursor by readAloud.readAloudCursorState
    var readAloudStatus by readAloud.readAloudStatusState
    var speechSnapshot by opening.speechSnapshotState
    var readingAloud by readAloud.readingAloudState
    fun startReadAloud(startPostIndex: Int = if (readAloudCursor < 0) visibleReadAloudIndex() else readAloudCursor): Unit = startReadAloudFn(startPostIndex)
    fun stopReadAloudByUser(message: String? = null): Unit = stopReadAloudByUserFn(message)
    com.valoser.futacha.shared.ui.ReadAloudMediaControlEffect(
        key = tab.key,
        state = {
            val playing = when {
                readingAloud -> true
                readAloudStatus == "一時停止中" -> false
                else -> null
            }
            playing?.let {
                com.valoser.futacha.shared.audio.ReadAloudMediaControl.State(
                    title = tab.title.takeIf { title -> title.isNotBlank() } ?: "読み上げ",
                    boardName = tab.boardName,
                    isPlaying = it,
                    index = readAloudCursor,
                    total = speechSnapshot.posts.size,
                    threadUrl = tab.originalUrl.ifBlank { tab.canonicalUrl }.takeIf { url -> url.isNotBlank() }
                )
            }
        },
        onPlay = { if (!readingAloud) startReadAloud() },
        onPause = { if (readingAloud) pauseReadAloud() },
        onStop = { stopReadAloudByUser() },
        onNext = { moveReadAloudCursor(1) },
        onPrevious = { moveReadAloudCursor(-1) }
    )
}

@Composable
internal fun ToshiakiViewerPostsEffect(
    compatWifiConnected: Boolean,
    hideDeletedRows: Boolean,
    phashHiddenPostNos: Set<String>,
    showDeletedPosts: Boolean,
    opening: ToshiakiThreadOpeningState,
    threadUpsThumbMethod: String,
    viewerHiddenImages: MutableSet<String>,
    viewerPosts: ToshiakiThreadViewerPostsState,
) {
    var snapshot by opening.snapshotState
    var viewerMediaPosts by viewerPosts.viewerMediaPostsState
    LaunchedEffect(
        snapshot?.revision,
        viewerHiddenImages,
        phashHiddenPostNos,
        threadUpsThumbMethod,
        compatWifiConnected,
        showDeletedPosts,
        hideDeletedRows
    ) {
        val posts = presentCompatPostsForDeletedVisibilityOffMain(
            posts = snapshot?.posts.orEmpty(),
            showDeletedContent = showDeletedPosts,
            hideDeletedRows = hideDeletedRows
        )
        val calculateViewerPosts = {
            toshiakiViewerMediaPosts(
                posts = posts,
                hiddenImages = viewerHiddenImages,
                hiddenPostNos = phashHiddenPostNos,
                upsThumbnailMethod = threadUpsThumbMethod,
                wifiConnected = compatWifiConnected
            )
        }
        viewerMediaPosts = if (posts.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT) {
            calculateViewerPosts()
        } else {
            withContext(AppDispatchers.parsing) {
                calculateViewerPosts()
            }
        }
    }
}

@Composable
internal fun ToshiakiVisiblePostsEffect(
    commonNgRules: List<ClassicNgRule>,
    hideDeletedRows: Boolean,
    listState: LazyListState,
    ngRules: List<ClassicNgRule>,
    opening: ToshiakiThreadOpeningState,
    openingTracker: ThreadOpeningSummaryTracker?,
    ownPostNos: Set<String>,
    phashHiddenPostNos: Set<String>,
    preferences: Map<String, String>,
    viewerPosts: ToshiakiThreadViewerPostsState,
    showDeletedPosts: Boolean,
    tab: ClassicTab,
    threadAi: ToshiakiThreadAiState,
    threadHeaderCount: Int,
    threadNgChain: Boolean,
    threadNgEnabled: Boolean,
    threadNgFilterCache: ClassicThreadNgFilterCacheHolder,
    treeDisplayEnabled: Boolean,
) {
    var openingLivePage by opening.openingLivePageState
    var openingLiveSnapshot by opening.openingLiveSnapshotState
    var openingNotice by opening.openingNoticeState
    var scrollRestoreCompleted by viewerPosts.scrollRestoreCompletedState
    var searchJumpRenderedSnapshot by viewerPosts.searchJumpRenderedSnapshotState
    var snapshot by opening.snapshotState
    var speechSnapshot by opening.speechSnapshotState
    var treeDepthByPostNo by opening.treeDepthByPostNoState
    var visiblePosts by opening.visiblePostsState
    val filterInput = ToshiakiThreadFilterInput(
        snapshot = com.valoser.futacha.shared.ui.SameInstance(snapshot),
        tabKey = tab.key,
        showDeletedPosts = showDeletedPosts,
        hideDeletedRows = hideDeletedRows,
        tree = treeDisplayEnabled,
        ngEnabled = threadNgEnabled,
        ngChain = threadNgChain,
        ngRules = ngRules,
        commonNgRules = commonNgRules,
        hiddenByPicture = phashHiddenPostNos,
        hiddenByAi = threadAi.hiddenPostNos,
    )
    androidx.compose.runtime.SideEffect { opening.hiding.filterInput = filterInput }
    LaunchedEffect(filterInput, openingTracker) {
        val filteringSnapshot = snapshot
        val posts = presentCompatPostsForDeletedVisibilityOffMain(
            posts = filteringSnapshot?.posts.orEmpty(),
            showDeletedContent = showDeletedPosts,
            hideDeletedRows = hideDeletedRows
        )
        // The posts every rule but the AI's own hiding leaves; null when the rules could not be applied (nothing goes to
        // a model or the voice then).
        var leftByRules: List<ClassicPostSnapshot>? = posts
        val filteredPosts = try {
            if (!threadNgEnabled) {
                // The non-NG path only checks a boolean flag, so keep the normal
                // thread transition immediate and avoid an unnecessary worker hop.
                posts
            } else {
                // matchesCompatThreadNg() converts message HTML to plain text.  It
                // is intentionally kept off the Compose/main dispatcher because a
                // large thread can contain thousands of posts and many NG rules.
                // Keep the last rendered list while the asynchronous filter is
                // calculated. Clearing it makes LazyColumn clamp its state to
                // (0, 0), after which scrollRestoreCompleted prevents a second
                // restoration when the filtered list arrives.
                val calculateVisiblePosts = {
                    val ngRuleIndex = buildCompatThreadNgRuleIndex(
                        rules = if (commonNgRules.isEmpty()) ngRules else ngRules + commonNgRules,
                        scopeKey = tab.key,
                        boardKey = tab.boardKey
                    )
                    // Posts whose text did not change keep their earlier verdict, so an append-only
                    // reload only normalizes and judges the new posts.
                    val result = filterCompatThreadPostsCached(
                        posts, threadNgEnabled, ngRuleIndex,
                        phashHiddenPostNos,
                        previous = threadNgFilterCache.cache
                    )
                    threadNgFilterCache.cache = result.cache
                    val left = withoutNgChain(posts, result.posts, threadNgChain)
                    leftByRules = left
                    if (threadAi.hiddenPostNos.isEmpty()) left else left.filter { it.postNo !in threadAi.hiddenPostNos }
                }
                // A regular-expression rule is probed and matched off the main thread: Android cannot stop a
                // running match, so even a short thread must not wait on it there.
                if (toshiakiThreadNgFiltersOnMain(posts.size, ngRules, commonNgRules)) {
                    calculateVisiblePosts()
                } else {
                    withContext(AppDispatchers.parsing) { calculateVisiblePosts() }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            // Optional NG processing must not keep a complete WEBP/WEBM thread
            // behind the initial restore cover. Preserve the readable body.
            Logger.e("CompatibilityThread", "Failed to filter initial thread posts", failure)
            leftByRules = null
            posts
        }
        val display = if (treeDisplayEnabled) {
            withContext(AppDispatchers.parsing) { buildCompatThreadDisplay(filteredPosts, tree = true) }
        } else {
            ToshiakiThreadDisplay(filteredPosts)
        }
        val nextVisiblePosts = display.posts
        val left = leftByRules
        val readable = if (left == null) emptyList() else nextVisiblePosts
        val nextLeftByRules = left?.let { withContext(AppDispatchers.parsing) { ToshiakiLeftByRules(filterInput, it) } }
        val nextSpeechSnapshot = if (nextVisiblePosts.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT) {
            ToshiakiReadAloudVisibleSnapshot(filteringSnapshot?.posts.orEmpty(), readable.associateBy { it.postNo }, filterInput)
        } else {
            withContext(AppDispatchers.parsing) {
                ToshiakiReadAloudVisibleSnapshot(filteringSnapshot?.posts.orEmpty(), readable.associateBy { it.postNo }, filterInput)
            }
        }
        val headerCount = threadHeaderCount
        // Capture the latest position after the potentially expensive filter
        // calculation, while the old list is still rendered. Restore the same
        // stable post in the replacement list so filtering or a new snapshot
        // cannot silently move the user to a different row.
        val replacementAnchor = if (scrollRestoreCompleted && visiblePosts.isNotEmpty()) {
            buildCompatThreadScrollAnchor(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                headerCount = headerCount,
                postNoAt = { index -> visiblePosts.getOrNull(index)?.postNo },
                snapshotRevision = snapshot?.revision ?: tab.snapshotRevision
            )
        } else {
            null
        }
        treeDepthByPostNo = display.depthByPostNo
        visiblePosts = nextVisiblePosts
        speechSnapshot = nextSpeechSnapshot
        opening.hiding.leftByRules = nextLeftByRules
        // The live response already has the parser's post and direct-reply metadata. Reusing it avoids
        // re-normalizing every cached post on the UI dispatcher just to count opening feedback.
        val openingPage = openingLivePage?.takeIf { snapshot === openingLiveSnapshot }
        if (openingPage != null && openingTracker != null && !openingTracker.isCompleted) {
            val shownIds = nextVisiblePosts.mapTo(HashSet()) { it.postNo }
            val openingHiddenIds = openingPage.posts.filter { it.id !in shownIds }.mapTo(HashSet()) { it.id }
            openingTracker.accept(openingPage.posts, ownPostNos, openingHiddenIds)?.let {
                if (preferences[com.valoser.futacha.shared.ui.board.thread.THREAD_OPEN_SUMMARY_KEY] != "OFF") openingNotice = it.text
            }
        }
        if (replacementAnchor != null && nextVisiblePosts.isNotEmpty()) {
            yield()
            resolveCompatThreadListTarget(
                replacementAnchor,
                nextVisiblePosts.map { it.postNo },
                headerCount
            )?.let { target -> com.valoser.futacha.shared.util.scrollUnlessHeld { listState.scrollToItem(target.index, target.offsetPx) } }
        }
        searchJumpRenderedSnapshot = filteringSnapshot
    }
}

@Composable
internal fun ToshiakiScrollRestoreEffect(
    opening: ToshiakiThreadOpeningState,
    listState: LazyListState,
    viewerPosts: ToshiakiThreadViewerPostsState,
    tab: ClassicTab,
    threadHeaderCount: Int,
) {
    var error by opening.errorState
    var loading by opening.loadingState
    var scrollRestoreCompleted by viewerPosts.scrollRestoreCompletedState
    var searchJumpRenderedSnapshot by viewerPosts.searchJumpRenderedSnapshotState
    var snapshot by opening.snapshotState
    var visiblePosts by opening.visiblePostsState
    LaunchedEffect(tab.key, visiblePosts.size) {
        if (scrollRestoreCompleted) return@LaunchedEffect
        if (visiblePosts.isEmpty()) {
            // A non-empty snapshot can legitimately become empty when every
            // row matches NG. Do not leave the full-screen restore cover alive.
            if (snapshot?.posts?.isNotEmpty() == true) scrollRestoreCompleted = true
            return@LaunchedEffect
        }
        val anchor = tab.scrollAnchor
        try {
            yield()
            resolveCompatThreadListTarget(
                anchor,
                visiblePosts.map { it.postNo },
                if (toshiakiThreadNoticeForDisplay(snapshot?.deletedNotice) != null) 1 else 0
            )?.let { target -> com.valoser.futacha.shared.util.scrollUnlessHeld { listState.scrollToItem(target.index, target.offsetPx) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            // Scroll restoration is best-effort. A transient layout/media
            // failure must not hide the fetched body until manual reload.
            Logger.e("CompatibilityThread", "Failed to restore initial thread scroll", failure)
        }
        // Do not put this in finally: a new post-count key cancels the old
        // effect and the replacement must still restore its own anchor.
        scrollRestoreCompleted = true
    }

    com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpEffect(
        threadUrl = { tab.canonicalUrl },
        rows = visiblePosts,
        ready = {
            !loading && searchJumpRenderedSnapshot === snapshot && (scrollRestoreCompleted || visiblePosts.isEmpty())
        },
        onUnavailable = { error = com.valoser.futacha.shared.ui.board.thread.THREAD_SEARCH_JUMP_UNAVAILABLE },
        matchesPost = { request, post -> request.matchesPost(post.postNo, post.displayNumber) },
        onJump = { listState.requestScrollToItem(toshiakiThreadListIndexOfPost(it, threadHeaderCount)) }
    )
}

@Composable
internal fun ToshiakiThreadVolumeKeyEffect(
    listState: LazyListState,
    nextTab: ClassicTab?,
    persistCurrentScrollAndSelect: (ClassicTab) -> Unit,
    previousTab: ClassicTab?,
    scope: CoroutineScope,
    tab: ClassicTab,
    tabs: List<ClassicTab>,
    threadListLastIndex: Int,
    threadVolumeKeyAction: String,
    volumeKeyOwner: Any,
    volumeKeys: VolumeKeyBus,
) {
    // The registered handler outlives the composition it was made in: a reorder or a change of the tabs around keeps
    // their number, and the handler moved to the tab and with the step of the first composition.
    val latestPreviousTab by rememberUpdatedState(previousTab)
    val latestNextTab by rememberUpdatedState(nextTab)
    val latestSelect by rememberUpdatedState(persistCurrentScrollAndSelect)
    DisposableEffect(threadVolumeKeyAction, tab.key, tabs.size, threadListLastIndex) {
        volumeKeys.register(volumeKeyOwner) { key ->
            if (threadVolumeKeyAction == "何もしない") {
                false
            } else {
                scope.launch {
                    val upward = key == ModeVolumeKey.UP
                    when (threadVolumeKeyAction) {
                        "1レス分スクロール" -> {
                            val target = (listState.firstVisibleItemIndex + if (upward) -1 else 1)
                                .coerceIn(0, threadListLastIndex)
                            listState.animateScrollToItem(target)
                        }
                        "1画面分スクロール" -> {
                            val page = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                            val target = (listState.firstVisibleItemIndex + if (upward) -page else page)
                                .coerceIn(0, threadListLastIndex)
                            listState.animateScrollToItem(target)
                        }
                        "スレッドの切り替え" -> {
                            val target = if (upward) latestPreviousTab else latestNextTab
                            if (target != null) latestSelect(target)
                        }
                    }
                }
                true
            }
        }
        onDispose { volumeKeys.unregister(volumeKeyOwner) }
    }
}

@Composable
internal fun ToshiakiThreadAiCommandEffects(
    autoScrollPixel: Int,
    autoScrollSpeedMillis: Long,
    readAloud: ToshiakiReadAloudState,
    autoScrollingState: MutableState<Boolean>,
    opening: ToshiakiThreadOpeningState,
    listState: LazyListState,
    loadFn: suspend (Boolean, Boolean, Boolean) -> Unit,
    markReadAloudPaused: () -> Unit,
    moveReadAloudCursor: (Int) -> Unit,
    onOpenGallery: () -> Unit,
    onOpenPost: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit,
    openUrl: (String) -> Unit,
    platformAiCommand: FutachaAiCommand?,
    platformAiGuard: ToshiakiPlatformAiDeliveryGuard,
    platformAiLock: FutachaAppLockHolder?,
    saveCompatPage: (String) -> Unit,
    scope: CoroutineScope,
    scrollToBottomRequest: Long?,
    searchActiveRef: StateRef<Boolean>,
    searchJumpTracker: ToshiakiSearchJumpTracker,
    searchMatchIndexRef: StateRef<Int>,
    searchMatches: List<Int>,
    searchQueryRef: StateRef<String>,
    startReadAloudFn: (Int) -> Unit,
    stopReadAloudFn: (String?) -> Unit,
    stopReadAloudByUserFn: (String?) -> Unit,
    store: ClassicStore,
    tab: ClassicTab,
    threadFooterLabel: String?,
    threadHeaderCount: Int,
    threadListLastIndex: Int,
    rowsReady: Boolean,
    visibleReadAloudIndex: () -> Int,
) {
    val draftLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var autoScrollTouchGeneration by readAloud.autoScrollTouchGenerationState
    var error by opening.errorState
    var loading by opening.loadingState
    var searchActive by searchActiveRef
    var searchMatchIndex by searchMatchIndexRef
    var searchQuery by searchQueryRef
    var snapshot by opening.snapshotState
    var visiblePosts by opening.visiblePostsState
    var readAloudCursor by readAloud.readAloudCursorState
    suspend fun load(manual: Boolean, refreshOnActivation: Boolean = false, bypassCache: Boolean = false): Unit = loadFn(manual, refreshOnActivation, bypassCache)
    fun startReadAloud(startPostIndex: Int = if (readAloudCursor < 0) visibleReadAloudIndex() else readAloudCursor): Unit = startReadAloudFn(startPostIndex)
    fun stopReadAloud(message: String? = null): Unit = stopReadAloudFn(message)
    fun stopReadAloudByUser(message: String? = null): Unit = stopReadAloudByUserFn(message)
    // Steps that run after the command's own wait (a reload, the reply form, the hand-back) use the newest composition's.
    val latestReload by rememberUpdatedState<suspend () -> Unit> { load(manual = true, bypassCache = true) }
    val latestOpenPost by rememberUpdatedState(onOpenPost)
    val latestCommandConsumed by rememberUpdatedState(onPlatformAiCommandConsumed)
    LaunchedEffect(com.valoser.futacha.shared.ui.AiCommandEffectKey(platformAiCommand), tab.key, snapshot != null, snapshot == null && loading, rowsReady) {
        val command = platformAiCommand ?: return@LaunchedEffect
        // Locked after the command was handed over (recomposition paused):
        // not run or consumed here; the workspace withdraws it and checks its
        // age again after the unlock (E4-1).
        if (platformAiLock?.isUnlocked == false) return@LaunchedEffect
        val requestedThread = command.threadIdParameter()
        if (requestedThread != null && requestedThread != tab.threadNo) return@LaunchedEffect
        if (snapshot == null) {
            if (loading || error == null) return@LaunchedEffect
            onPlatformAiCommandConsumed(command)
            return@LaunchedEffect
        }
        // The snapshot comes before its rows (filtered and laid out apart): a reading asked for with the opening found
        // nothing to read, and a jump to the bottom nowhere to go.
        if (!rowsReady) return@LaunchedEffect
        if (!platformAiGuard.claim(command)) {
            onPlatformAiCommandConsumed(command)
            return@LaunchedEffect
        }
        when (command.action) {
            // Launched on the screen scope: the next command restarts this effect and must not cancel the reload.
            FutachaAiAction.RefreshCurrentThread -> scope.launch { latestReload() }
            FutachaAiAction.ScrollThreadToTop -> com.valoser.futacha.shared.util.scrollUnlessHeld { listState.animateScrollToItem(0) }
            FutachaAiAction.ScrollThreadToBottom -> {
                com.valoser.futacha.shared.util.scrollUnlessHeld { listState.animateScrollToItem(
                    toshiakiThreadListIndexOfPost(visiblePosts.lastIndex, threadHeaderCount)
                ) }
            }
            FutachaAiAction.StartThreadSearch,
            FutachaAiAction.SearchThread -> {
                searchActive = true
                command.parameter("query", "q", "word", "text")?.let { searchQuery = it }
            }
            FutachaAiAction.NextSearchResult -> {
                if (searchMatches.isNotEmpty()) {
                    searchMatchIndex = (searchMatchIndex + 1) % searchMatches.size
                    com.valoser.futacha.shared.util.scrollUnlessHeld { listState.animateScrollToItem(
                        toshiakiThreadListIndexOfPost(searchMatches[searchMatchIndex], threadHeaderCount)
                    ) }
                }
            }
            FutachaAiAction.PreviousSearchResult -> {
                if (searchMatches.isNotEmpty()) {
                    searchMatchIndex = (searchMatchIndex - 1 + searchMatches.size) % searchMatches.size
                    com.valoser.futacha.shared.util.scrollUnlessHeld { listState.animateScrollToItem(
                        toshiakiThreadListIndexOfPost(searchMatches[searchMatchIndex], threadHeaderCount)
                    ) }
                }
            }
            FutachaAiAction.OpenGallery -> onOpenGallery()
            FutachaAiAction.OpenThreadSettings -> onOpenSettings()
            FutachaAiAction.OpenThreadExternally -> openUrl(tab.originalUrl)
            FutachaAiAction.SaveCurrentThread -> saveCompatPage("save_all")
            // The draft values go to the form's stored draft first (C4-6); the form opens only with them.
            FutachaAiAction.DraftReply -> scope.launch {
                draftLastingWork.async { persistCompatPlatformAiReplyDraft(store, tab.key, command) }.await()
                    .onSuccess { latestOpenPost() }
                    .onFailure { error = TOSHIAKI_AI_REPLY_DRAFT_FAILURE }
            }
            FutachaAiAction.StartThreadReadAloud -> startReadAloud()
            FutachaAiAction.PauseThreadReadAloud -> {
                markReadAloudPaused()
                stopReadAloud("読み上げを一時停止しました")
            }
            FutachaAiAction.StopThreadReadAloud -> {
                stopReadAloudByUser("読み上げを停止しました")
            }
            FutachaAiAction.NextThreadReadAloud -> moveReadAloudCursor(1)
            FutachaAiAction.PreviousThreadReadAloud -> moveReadAloudCursor(-1)
            else -> Unit
        }
        latestCommandConsumed(command)
    }
    LaunchedEffect(scrollToBottomRequest) {
        if (scrollToBottomRequest != null && (visiblePosts.isNotEmpty() || threadFooterLabel != null)) {
            // The selector's current-tab tap is a bottom jump. Use the rendered
            // list, not the raw snapshot, because NG/deleted-post filtering may
            // make the raw last index invalid (or visibly not the last row).
            listState.scrollToItem(threadListLastIndex)
        }
    }
    ToshiakiThreadAutoScrollEffect(
        autoScrollingState = autoScrollingState,
        autoScrollPixel = autoScrollPixel,
        autoScrollSpeedMillis = autoScrollSpeedMillis,
        touchGeneration = autoScrollTouchGeneration,
        tabKey = tab.key,
        isDead = tab.isDead,
        listState = listState,
        onReload = rememberSuspendCallback { load(manual = false, refreshOnActivation = true) },
        onStoppedDead = rememberCallback { -> error = "オートスクロールを停止します(スレ落)" }
    )
    LaunchedEffect(searchQuery, searchMatches, searchMatchIndex, searchJumpTracker.hitsQuery) {
        if (searchQuery.isEmpty()) {
            searchMatchIndex = 0
            searchJumpTracker.reset()
        } else if (searchMatches.isNotEmpty() && searchJumpTracker.hitsQuery == searchQuery) {
            // Query edits reset the index in onQueryChanged. On state restoration,
            // the snapshot can briefly be empty while it is reloaded. Do not erase
            // the saved result index during that gap; restore the same hit afterward.
            val requestedIndex = searchMatchIndex
            val index = requestedIndex.coerceIn(0, searchMatches.lastIndex)
            // A refresh recomputes the matches; it must not pull the reader back.
            val jump = searchJumpTracker.shouldJump(searchQuery, requestedIndex, index)
            // Moved before the index is put right: the index is a key of this effect, which ends as it changes.
            if (jump) listState.scrollToItem(toshiakiThreadListIndexOfPost(searchMatches[index], threadHeaderCount))
            if (index != requestedIndex) searchMatchIndex = index
        }
    }
}

@Composable
internal fun ToshiakiThreadSearchEffects(
    opening: ToshiakiThreadOpeningState,
    focusManager: FocusManager,
    isDrawerOpen: Boolean,
    keyboardController: SoftwareKeyboardController?,
    onBack: () -> Unit,
    dialogs: ToshiakiThreadDialogState,
    searchActiveRef: StateRef<Boolean>,
    searchBackDismissStagesRef: StateRef<Int>,
    search: ToshiakiThreadSearchState,
    searchImeVisibleRef: StateRef<Boolean>,
    searchQueryRef: StateRef<String>,
) {
    var error by opening.errorState
    var manualRefreshNotice by opening.manualRefreshNoticeState
    var ownReplyNotice by opening.ownReplyNoticeState
    var quoteStack by dialogs.quoteStackState
    var replyPopupPosts by dialogs.replyPopupPostsState
    var searchActive by searchActiveRef
    var searchBackDismissStages by searchBackDismissStagesRef
    var searchFieldFocused by search.searchFieldFocusedState
    var searchFocusLostWhileImeVisible by search.searchFocusLostWhileImeVisibleState
    val searchImeVisible by searchImeVisibleRef
    var searchImeWasVisible by search.searchImeWasVisibleState
    var searchQuery by searchQueryRef
    LaunchedEffect(searchActive, searchImeVisible) {
        if (!searchActive) {
            searchImeWasVisible = false
            searchFocusLostWhileImeVisible = false
        } else if (searchImeVisible) {
            searchImeWasVisible = true
        } else if (searchImeWasVisible && searchBackDismissStages == 2) {
            // All Android IMEs may consume the first physical Back while the
            // Compose handler is still armed.  The inset transition is the
            // reliable cross-API signal that the keyboard was dismissed; keep
            // the field visible for the next physical Back (focus clear), then
            // close search on the third.  The legacy API-specific branch below
            // only handles the inverse case where no inset transition is sent.
            // Samsung's Android 16 IME can briefly lose the restored TextField
            // focus while the restored keyboard is still visible. Its following
            // inset transition is a recreation artifact, not a user Back event;
            // do not consume the first reference app-compatible Back stage in that case.
            if (!searchFocusLostWhileImeVisible) searchBackDismissStages = 1
            searchFocusLostWhileImeVisible = false
        }
    }
    com.valoser.futacha.shared.ui.board.HideNoticeAfter(error, 3_000) { error = null }
    com.valoser.futacha.shared.ui.board.HideNoticeAfter(manualRefreshNotice, 3_000) { manualRefreshNotice = null }
    com.valoser.futacha.shared.ui.board.HideNoticeAfter(ownReplyNotice, 5_000, { ownReplyNotice.isNotEmpty() }) {
        ownReplyNotice = emptyList()
    }
    // An open drawer takes the back first: these give way to the last handler, whose Back closes it (L63: the search
    // was closed first, and the drawer stayed).
    BackHandler(
        enabled = replyPopupPosts.isNotEmpty() && !isDrawerOpen
    ) {
        replyPopupPosts = emptyList()
    }
    BackHandler(enabled = quoteStack.isNotEmpty() && !isDrawerOpen) {
        quoteStack = quoteStack.dropLast(1)
    }
    BackHandler(enabled = searchActive && !isDrawerOpen) {
        when (searchBackDismissStages) {
            2 -> {
                // API 26/29 can consume the first BACK in the platform IME without
                // dispatching it to Compose and without reporting an IME inset.
                // When the field is still focused, treat this callback as the
                // second physical BACK so the reference app-compatible three-step sequence
                // remains stable on legacy devices.
                if (
                    isLegacyCompatImeBackBehavior() &&
                    !searchImeVisible && !searchImeWasVisible && searchFieldFocused
                ) {
                    // API 26/29's legacy IME consumes the first BACK and delivers
                    // the second to Compose. Hide it explicitly, then leave the
                    // field visible with stage=0 so the third physical BACK is
                    // the close action. Clearing focus here is ineffective on
                    // the old input connection and would collapse too early.
                    keyboardController?.hide()
                    searchBackDismissStages = 0
                } else {
                    keyboardController?.hide()
                    searchBackDismissStages = 1
                }
            }
            1 -> {
                focusManager.clearFocus(force = true)
                searchFieldFocused = false
                searchBackDismissStages = 0
            }
            else -> {
                searchActive = false
                searchQuery = ""
            }
        }
    }
    BackHandler(
        enabled = (!searchActive && quoteStack.isEmpty()) || isDrawerOpen
    ) {
        onBack()
    }
}

/**
 * Thread auto-scroll loop, kept out of [ToshiakiThreadScreen] (near the JVM
 * method-size limit).  It pauses while the host is not foreground: the old
 * loop kept scrolling every step and reloading every 12 s in the background.
 */
@Composable
internal fun ToshiakiThreadAutoScrollEffect(
    autoScrollingState: MutableState<Boolean>,
    autoScrollPixel: Int,
    autoScrollSpeedMillis: Long,
    touchGeneration: Int,
    tabKey: String,
    isDead: Boolean,
    listState: LazyListState,
    onReload: suspend () -> Unit,
    onStoppedDead: () -> Unit
) {
    var foreground by remember { mutableStateOf(true) }
    ToshiakiForegroundLifecycleEffect { foreground = it }
    val latestIsDead by rememberUpdatedState(isDead)
    val latestOnReload by rememberUpdatedState(onReload)
    val latestOnStoppedDead by rememberUpdatedState(onStoppedDead)
    var autoScrolling by autoScrollingState
    LaunchedEffect(
        autoScrolling,
        autoScrollPixel,
        autoScrollSpeedMillis,
        touchGeneration,
        tabKey
    ) {
        if (autoScrolling && touchGeneration > 0) {
            delay(CLASSIC_AUTO_SCROLL_TOUCH_PAUSE_MILLIS)
        }
        runCompatAutoScroll(
            isAutoScrolling = { autoScrolling },
            awaitForeground = { snapshotFlow { foreground }.first { it } },
            canScrollForward = { listState.canScrollForward },
            isDead = { latestIsDead },
            stepDelayMillis = autoScrollSpeedMillis,
            scrollStep = { listState.scrollBy(autoScrollPixel.toFloat()) },
            reload = { latestOnReload() },
            stopDead = {
                autoScrolling = false
                latestOnStoppedDead()
            }
        )
    }
}
