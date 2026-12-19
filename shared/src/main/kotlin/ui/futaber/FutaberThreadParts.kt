package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.classic.isFallenSitePage
import com.valoser.futacha.shared.repo.aimoge.withAimogeAutomaticFetch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.PhotoSizeSelectLarge
import androidx.compose.material.icons.outlined.PhotoSizeSelectSmall
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiFastScrollbar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicImageNgSource
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.ui.board.FutachaImageNgRegistration
import com.valoser.futacha.shared.ui.board.thread.ThreadImageSearchDialog
import com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette
import com.valoser.futacha.shared.ui.toshiaki.collectCompatImagePhashHiddenPostNos
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.board.FutachaPageSaveDialog
import com.valoser.futacha.shared.ui.board.FutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.ui.board.thread.PosterIdLabel
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtSaveFlow
import com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository
import com.valoser.futacha.shared.ui.board.thread.resolveThreadLoadFallbackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberCanonicalBoardUrl
import com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl
import androidx.compose.foundation.lazy.LazyListState
import com.valoser.futacha.shared.ui.PlainTextClipboard
import com.valoser.futacha.shared.ui.board.PostMarkContext
import com.valoser.futacha.shared.ui.privacy.PrivacyModeState
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.serialization.json.Json

// Inline: it runs in the caller's group, as the code it was split from did (RecompositionCountTest counts a function of its own).
@Suppress("NOTHING_TO_INLINE")
@Composable
internal inline fun FutaberThreadLoadEffect(
    archiveHttpClient: FutachaHttp?,
    threadLoad: FutaberThreadLoadState,
    archiveSearchJson: Json,
    autoSaver: FutaberThreadAutoSaver,
    board: BoardSummary,
    noinline loadOfflineCopy: (suspend () -> ThreadPage?)?,
    newCount: FutaberNewCountNotice,
    nextReloadAutomatic: BooleanArray,
    offlineNotice: String?,
    noinline onConfirmedGone: () -> Unit,
    noinline onLivePageConfirmed: () -> Unit,
    noinline onPageLoaded: (List<Post>) -> Unit,
    prefetched: Array<Result<ThreadPageContent>?>,
    ref: FutaberThreadRef,
    refreshSignal: Int,
    repository: BoardRepository,
) {
    var archiveNotice by threadLoad.archiveNoticeState
    var confirmedGone by threadLoad.confirmedGoneState
    var liveConfirmed by threadLoad.liveConfirmedState
    var load by threadLoad.loadState
    var offlineCopyNotice by threadLoad.offlineCopyNoticeState
    var previousPage by threadLoad.previousPageState
    var refreshTick by threadLoad.refreshTickState
    LaunchedEffect(board.id, board.url, ref.threadId, refreshTick, refreshSignal) {
        load = load.copy(isLoading = true, errorMessage = null)
        try {
            val handed = prefetched[0].also { prefetched[0] = null }
            val automatic = nextReloadAutomatic[0].also { nextReloadAutomatic[0] = false }
            val fetched = handed?.getOrThrow() ?: if (automatic) {
                withAimogeAutomaticFetch { repository.getThreadContent(board.url, ref.threadId) }
            } else {
                repository.getThreadContent(board.url, ref.threadId)
            }
            // A page the parser cut short, or one with fewer posts than the tabs of the other modes expect, is filled in
            // from the archives (only the shared repository does; others return it as it is).
            val content = (repository as? FutachaSharedBoardRepository)?.let { shared ->
                try {
                    shared.supplement(futaberCompatThreadUrl(board, ref.threadId), fetched)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    fetched
                }
            } ?: fetched
            // あいもげ answers a fallen thread with its posts (ThreadPage.archived): shown as fallen, replies closed.
            val siteFallen = content.page.isFallenSitePage()
            liveConfirmed = !siteFallen
            confirmedGone = siteFallen
            archiveNotice = if (siteFallen) "スレッドは落ちました" else null
            offlineCopyNotice = null
            val shown = load.page
            // Only a reload that changed the posts leaves something to go back to.
            previousPage = if (shown != null && shown.posts.size != content.page.posts.size) shown else previousPage
            load = FutaberThreadLoad(page = content.page, isLoading = false)
            newCount.onLivePage(content.page.posts.size)
            onPageLoaded(content.page.posts)
            if (siteFallen) {
                newCount.disarm()
                onConfirmedGone()
            } else {
                onLivePageConfirmed()
                autoSaver.onLivePage(content.page)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // A thread that has fallen off the board (404/410) is looked up in the archives ふたちゃ and としあき(仮)
            // use; the page on screen, if any, is kept when none has it.
            val fallback = resolveThreadLoadFallbackState(error, allowOfflineFallback = true)
            newCount.disarm()
            liveConfirmed = false
            confirmedGone = fallback.shouldTryArchiveFallback
            if (fallback.shouldTryArchiveFallback && offlineNotice == null) onConfirmedGone()
            val archived = if (fallback.shouldTryArchiveFallback) {
                futaberArchivedThread(archiveHttpClient, repository, ref.threadId, board.url, archiveSearchJson)
            } else null
            if (archived != null) {
                archiveNotice = "スレッドは落ちました（過去ログから表示中）"
                offlineCopyNotice = null
                load = FutaberThreadLoad(page = archived, isLoading = false)
                onPageLoaded(archived.posts)
            } else {
                // No connection, a timeout or a server error: with nothing on screen yet, the auto-saved copy is shown
                // (as in ふたちゃ); a page already on screen is kept as it is.
                val copy = if (load.page == null && fallback.shouldTryOfflineFallback && loadOfflineCopy != null) {
                    try {
                        withTimeoutOrNull(FUTABER_OFFLINE_COPY_TIMEOUT_MILLIS) { loadOfflineCopy() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        null
                    }
                } else null
                if (copy != null && copy.posts.isNotEmpty()) {
                    offlineCopyNotice = FUTABER_AUTO_SAVED_COPY_NOTICE
                    load = FutaberThreadLoad(page = copy, isLoading = false)
                } else {
                    load = load.copy(isLoading = false, errorMessage = futaberFriendlyLoadError(error, "スレッド"))
                }
            }
        }
    }
}

@Composable
internal fun FutaberThreadMainColumn(
    threadMenus: FutaberThreadMenuState,
    activeHidden: Set<String>,
    appliedFilter: FutaberViewFilter,
    threadLoad: FutaberThreadLoadState,
    threadView: FutaberThreadViewState,
    board: BoardSummary,
    clipboard: PlainTextClipboard,
    colors: FutaberColors,
    display: FutaberDisplaySettings,
    endPull: Modifier,
    firstNewOrdinal: Int?,
    galleryState: LazyGridState,
    hidden: Set<String>,
    idLabels: Map<String, PosterIdLabel>,
    ipCounts: Map<String, String>,
    isTabbed: Boolean,
    latestRowsRef: StateRef<List<FutaberRow>>,
    listState: LazyListState,
    longPressHaptic: () -> Unit,
    markedPostNos: MutableSet<String>,
    mediaPostCount: Int,
    mediaServices: FutaberMediaServices?,
    newCount: FutaberNewCountNotice,
    ngHeaders: List<String>,
    ngWords: List<String>,
    offlineNotice: String?,
    onBack: () -> Unit,
    onChangeNgHeaders: ((List<String>) -> List<String>) -> Unit,
    onChangeNgWords: ((List<String>) -> List<String>) -> Unit,
    onOpenManage: () -> Unit,
    onQuoteLine: (String) -> Unit,
    onToggleTab: () -> Unit,
    openInBrowser: (String) -> Unit,
    openQuote: (FutaberQuoteKind, List<Post>, FutaberAnchor) -> Unit,
    postDetailOps: FutaberPostDetailOps,
    posts: List<Post>,
    quoteMode: Boolean,
    reader: FutaberReadAloud,
    ref: FutaberThreadRef,
    refreshByHand: () -> Unit,
    replyIndex: Map<String, List<Post>>,
    rows: List<FutaberRow>,
    runRemoteAction: (FutaberRemoteAction, Post, Boolean) -> Unit,
    scope: CoroutineScope,
    scrollIndicator: Modifier,
    searchHitRef: StateRef<Int>,
    sharedFeatures: FutachaSharedFeatures?,
    sheets: FutaberThreadSheetState,
    swipeModifier: Modifier,
    tabStrip: @Composable () -> Unit,
    tapScroll: FutaberTapScroll?,
    threadAi: FutaberThreadAiHolder,
    threadEnd: String?,
    titleRow: String,
    visibleReplyIndex: Map<String, List<Post>>,
    ngWaiting: Boolean,
) {
    var actionPost by threadMenus.actionPostState
    var archiveNotice by threadLoad.archiveNoticeState
    var autoScrolling by threadView.autoScrollingState
    var filter by threadMenus.filterState
    var imagePost by threadMenus.imagePostState
    val latestRows by latestRowsRef
    var load by threadLoad.loadState
    var mediaInitialPostNo by threadMenus.mediaInitialPostNoState
    var mediaInitialUrl by threadMenus.mediaInitialUrlState
    var mediaOpen by threadMenus.mediaOpenState
    var menuOpen by threadMenus.menuOpenState
    var ngDialogInitialHeader by threadMenus.ngDialogInitialHeaderState
    var ngDialogOpen by threadMenus.ngDialogOpenState
    var offlineCopyNotice by threadLoad.offlineCopyNoticeState
    var pendingScrollOrdinal by threadView.pendingScrollOrdinalState
    var playerUrl by threadMenus.playerUrlState
    var quoteStack by threadMenus.quoteStackState
    var refreshTick by threadLoad.refreshTickState
    var remoteNotice by threadMenus.remoteNoticeState
    var saveOpen by threadMenus.saveOpenState
    var searchHit by searchHitRef
    var smallImages by threadView.smallImagesState
    Column(Modifier.fillMaxSize().background(colors.threadBackground)) {
        // No bar at the top, as in the original: the title in one line under the status area (V05). Back is the right
        // swipe and the system's back; a screen reader finds "カタログへ戻る" on the title.
        FutaberThreadTitleRow(titleRow, onBack)
        (offlineNotice ?: archiveNotice ?: offlineCopyNotice)?.let { notice ->
            Text(
                text = notice, color = colors.onAccent, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().background(colors.accent).padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("futaber-offline-notice")
            )
        }
        FutaberThreadAiPanel(threadAi)
        // M19: the player, under the title; the thread goes on below it.
        playerUrl?.let { url -> FutaberPlayerWindow(url, onClose = { playerUrl = null }) }
        Box(Modifier.weight(1f).fillMaxWidth().then(swipeModifier).testTag("futaber-thread-body")) {
            when {
                // The first NG result is still being worked out: showing the posts now could show ones it hides.
                ngWaiting -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = colors.accent)
                posts.isNotEmpty() -> if (rows.isEmpty()) {
                    FutaberMessage("条件に合うレスはありません")
                } else LazyColumn(Modifier.fillMaxSize().then(tapScroll?.listModifier ?: Modifier).then(if (display.extPostDetailOps) postDetailOps.anchor.modifier else Modifier).then(scrollIndicator).then(endPull).testTag("futaber-thread-list"), state = listState) {
                    itemsIndexed(rows, key = { _, row -> "${row.ordinal}:${row.post.id}" }) { _, row ->
                        val post = row.post
                        if (row.ordinal == firstNewOrdinal) {
                            Text(
                                "ここから新着", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.fillMaxWidth().background(colors.fill)
                                    .padding(horizontal = 10.dp, vertical = 4.dp).testTag("futaber-new-marker")
                            )
                        }
                        FutaberPostRow(
                            ordinal = row.ordinal,
                            post = post,
                            idLabel = idLabels[post.id],
                            ipCount = ipCounts[post.id],
                            replyCount = futaberReplyCount(post, visibleReplyIndex),
                            highlighted = reader.currentPostId == post.id,
                            manuallyMarked = post.id in markedPostNos,
                            onSaidaneTap = if (display.extQuickSaidane && archiveNotice == null && offlineNotice == null && offlineCopyNotice == null) ({ runRemoteAction(FutaberRemoteAction.Saidane, post, false) }) else null,
                            onNgTap = if (display.extQuickNg) ({ ngDialogInitialHeader = futaberNgHeaderOf(post); ngDialogOpen = true }) else null,
                            smallImages = smallImages,
                            depth = row.depth,
                            onImageTap = if (mediaServices != null && futaberImageUrlOf(post) != null) {
                                { mediaInitialPostNo = post.id; mediaInitialUrl = null; mediaOpen = true }
                            } else null,
                            onExtraImageTap = if (mediaServices != null) {
                                { url -> mediaInitialPostNo = post.id; mediaInitialUrl = url; mediaOpen = true }
                            } else null,
                            onImageLongPress = if (futaberImageUrlOf(post) != null) {
                                { longPressHaptic(); imagePost = post }
                            } else null,
                            onIdTap = if (display.extIdTap && !post.posterId.isNullOrBlank()) {
                                { filter = filter.copy(sameId = post.posterId.orEmpty()) }
                            } else null,
                            onLongPress = { longPressHaptic(); actionPost = post },
                            onIpLongPress = { ip -> longPressHaptic(); sheets.ip = ip },
                            onTap = tapScroll?.let { it::onTap },
                            quoteMode = quoteMode,
                            onQuoteLine = onQuoteLine,
                            onQuoteTap = { line, anchor ->
                                openQuote(FutaberQuoteKind.Source, futaberPostsById(posts, futaberQuoteTargetIds(post, line)), anchor)
                            },
                            onRepliesTap = { anchor ->
                                openQuote(FutaberQuoteKind.Replies, replyIndex[post.id].orEmpty(), anchor)
                            }
                        )
                        HorizontalDivider(color = colors.postSeparator, thickness = 0.5.dp)
                    }
                    // F22・G21: the grey footer with "…頃消えます" and 「引っ張って...」 after the last post, always.
                    item(key = FUTABER_THREAD_END_KEY) { FutaberThreadEndRow(threadEnd) }
                }
                load.isLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = colors.accent)
                load.errorMessage != null -> FutaberMessage(
                    text = load.errorMessage.orEmpty(),
                    actionLabel = "再読み込み",
                    onAction = { refreshTick += 1 }
                )
                else -> FutaberMessage("レスがありません")
            }
            if (load.isLoading && posts.isNotEmpty()) {
                CircularProgressIndicator(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).width(20.dp).height(20.dp),
                    color = colors.accent,
                    strokeWidth = 2.dp
                )
            }
            if (load.errorMessage != null && posts.isNotEmpty()) {
                Text(
                    text = load.errorMessage.orEmpty(),
                    color = colors.onAccent,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .background(colors.accent).fillMaxWidth().padding(8.dp)
                )
            }
            if (reader.isReading && display.extReadAloudPanel) {
                FutaberReadAloudPanelChip(reader, Modifier.align(Alignment.BottomCenter))
            } else if (reader.isReading) {
                FutaberReadingChip(
                    onPrevious = { reader.skip(-1) }, onNext = { reader.skip(1) }, onStop = reader::stop,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
            if (autoScrolling) {
                FutaberAutoScrollChip(onStop = { autoScrolling = false }, modifier = Modifier.align(Alignment.BottomEnd))
            }
            reader.message?.let { notice ->
                Text(
                    text = notice,
                    color = colors.onAccent,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .background(colors.accent).fillMaxWidth()
                        .clickable(onClickLabel = "閉じる", onClick = reader::clearMessage)
                        .padding(8.dp).testTag("futaber-reading-message")
                )
            }
            if (appliedFilter.isActive && !menuOpen) {
                FutaberFilterChip(
                    filter = appliedFilter,
                    count = rows.size,
                    onClear = { filter = FutaberViewFilter() },
                    modifier = Modifier.align(Alignment.TopCenter),
                    trailing = if (display.extSearchNav && appliedFilter.query.isNotBlank() && rows.isNotEmpty()) {
                        {
                            FutaberSearchHitNav(searchHit, rows.size) { forward ->
                                searchHit = futaberSearchHitStep(searchHit, rows.size, forward)
                                scope.launch { listState.animateScrollToItem(searchHit.coerceIn(0, latestRows.lastIndex.coerceAtLeast(0))) }
                            }
                        }
                    } else null
                )
            }
            // F03: 「新着 N」 at the right above the tab strip, for 2.5 s.
            FutaberToast(newCount.message, onHidden = newCount::hide)
            FutaberPostDetailOpsHost(
                postDetailOps, onCopy = { text -> clipboard.setText(text) { remoteNotice = "クリップボードにコピーしました" } },
                onOpenUrl = openInBrowser
            )
            remoteNotice?.let { notice ->
                Text(
                    text = notice,
                    color = colors.onAccent,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .background(colors.accent).fillMaxWidth()
                        .clickable(onClickLabel = "閉じる") { remoteNotice = null }
                        .padding(8.dp).testTag("futaber-remote-notice")
                )
            }
            val savePage = load.page
            if (saveOpen && sharedFeatures != null && savePage != null) {
                // The shared page save: format choice, destination, progress and the saved-thread index.
                FutachaPageSaveDialog(
                    features = sharedFeatures,
                    page = savePage,
                    boardKey = futaberCompatBoardKey(board),
                    boardName = board.name,
                    boardUrl = futaberCanonicalBoardUrl(board),
                    title = ref.title,
                    onDismiss = { saveOpen = false },
                    offerMediaOnly = LocalFutaberDisplaySettings.current.extMediaOnlySave
                )
            }
            val mediaPage = load.page
            if (mediaOpen && mediaServices != null && mediaPage != null) {
                FutaberMediaOverlay(
                    board = board,
                    ref = ref,
                    page = mediaPage,
                    services = mediaServices,
                    galleryState = galleryState,
                    ipCounts = ipCounts,
                    replyCounts = remember(visibleReplyIndex) { visibleReplyIndex.mapValues { it.value.size } },
                    // Posts hidden by NG (words, IDs, rules and look-alike pictures) leave the gallery and the viewer too.
                    hiddenPostNos = activeHidden,
                    initialPostNo = mediaInitialPostNo,
                    initialMediaUrl = mediaInitialUrl,
                    onShowPost = { postId ->
                        // The post's own number, which stays valid when NG or a search narrows the list.
                        // S11: the post comes back as a bubble over the thread (the viewer closes), not as a scroll.
                        mediaPage.posts.firstOrNull { it.id == postId }?.let { post ->
                            quoteStack = quoteStack + futaberMenuBubble(FutaberQuoteKind.FromViewer, listOf(post))
                        }
                    },
                    onClose = { mediaOpen = false; mediaInitialPostNo = null; mediaInitialUrl = null }
                )
            }
            if (ngDialogOpen) {
                FutaberNgDialog(
                    words = ngWords,
                    headers = ngHeaders,
                    hiddenCount = hidden.size,
                    onChangeWords = onChangeNgWords,
                    onChangeHeaders = onChangeNgHeaders,
                    onDismiss = { ngDialogOpen = false; ngDialogInitialHeader = "" },
                    initialHeader = ngDialogInitialHeader
                )
            }
            // F01: every bubble of the stack, each under the next one; the ones below stay in sight, darker.
            FutaberQuoteStack(
                stack = quoteStack,
                allPosts = posts,
                idLabels = idLabels,
                ipCounts = ipCounts,
                replyIndex = visibleReplyIndex,
                onNested = openQuote,
                onDismissTop = { quoteStack = quoteStack.dropLast(1) },
                onImageTap = if (mediaServices != null) ({ post -> mediaInitialPostNo = post.id; mediaOpen = true }) else null,
                onImageLongPress = { post -> longPressHaptic(); imagePost = post }
            )

            // F-B5 E5: the fast scroll bar (the shared switch the other modes have; off by default).
            if (display.threadFastScroll && rows.isNotEmpty()) ToshiakiFastScrollbar(true, listState)
        }
        tabStrip()
        FutaberThreadToolbar(
            bubblesOpen = quoteStack.isNotEmpty(),
            onCloseOneBubble = { quoteStack = quoteStack.dropLast(1) },
            onCloseAllBubbles = { quoteStack = emptyList() },
            galleryEnabled = mediaServices != null && mediaPostCount > 0,
            onOpenGallery = { if (mediaServices != null && mediaPostCount > 0) mediaOpen = true },
            onScrollToEnd = { if (latestRows.isNotEmpty()) scope.launch { listState.animateScrollToItem(latestRows.lastIndex) } },
            onScrollToNew = {
                longPressHaptic()
                firstNewOrdinal?.let { ordinal ->
                    filter = FutaberViewFilter()
                    pendingScrollOrdinal = ordinal
                }
            },
            filterActive = filter.isActive,
            onOpenMenu = { menuOpen = true },
            isTabbed = isTabbed,
            onToggleTab = { if (offlineNotice == null) { longPressHaptic(); onToggleTab() } },
            onOpenManage = onOpenManage,
            onRefresh = refreshByHand
        )
    }
}

@Composable
internal fun FutaberThreadOverlays(
    threadMenus: FutaberThreadMenuState,
    activeHidden: Set<String>,
    appTasks: FutaberAppTasks?,
    appliedQuery: String,
    threadLoad: FutaberThreadLoadState,
    threadView: FutaberThreadViewState,
    board: BoardSummary,
    boardKeyForNg: String,
    cacheSearchEnabled: Boolean,
    clipboard: PlainTextClipboard,
    colors: FutaberColors,
    currentThreadKeyRef: StateRef<Pair<String, String>>,
    deleteKey: String,
    deliverThreadResultFn: (Pair<String, String>, String, Boolean) -> Unit,
    display: FutaberDisplaySettings,
    firstNewOrdinal: Int?,
    hidden: Set<String>,
    imageSaver: FutaberMediaSaver?,
    isFavorite: Boolean,
    isTabbed: Boolean,
    latestRowsRef: StateRef<List<FutaberRow>>,
    launchImageEditor: (() -> Unit)?,
    launchVideoEditor: (() -> Unit)?,
    listState: LazyListState,
    liveNgDisabledRef: StateRef<Boolean>,
    liveNgPreparedRef: StateRef<FutaberNgPrepared>,
    livePhashRulesRef: StateRef<List<ClassicNgRule>>,
    markContext: PostMarkContext?,
    mediaServices: FutaberMediaServices?,
    mhtLibrary: FutaberMhtLibrary?,
    ngDetail: FutaberNgDetailEntry?,
    ngHeaders: List<String>,
    ngWords: List<String>,
    offlineNotice: String?,
    onChangeNgHeaders: ((List<String>) -> List<String>) -> Unit,
    onChangeNgWords: ((List<String>) -> List<String>) -> Unit,
    onOpenCacheSearch: (() -> Unit)?,
    onOpenNgSettings: (() -> Unit)?,
    onOpenPost: (String) -> Unit,
    onPageLoaded: (List<Post>) -> Unit,
    onToggleFavorite: (afterSaved: () -> Unit) -> Unit,
    onToggleTab: () -> Unit,
    onVolumeKeyThread: ((Boolean) -> Unit)?,
    onWritePreference: ((String, String) -> Unit)?,
    openInBrowser: (String) -> Unit,
    openQuote: (FutaberQuoteKind, List<Post>, FutaberAnchor) -> Unit,
    phashThreshold: Int,
    postDetailOps: FutaberPostDetailOps,
    postTextsRef: StateRef<FutaberPostTexts?>,
    posts: List<Post>,
    privacyMode: PrivacyModeState?,
    reader: FutaberReadAloud,
    ref: FutaberThreadRef,
    repository: BoardRepository,
    rows: List<FutaberRow>,
    runRemoteAction: (FutaberRemoteAction, Post, Boolean) -> Unit,
    scope: CoroutineScope,
    shareText: (String, String, String?) -> Unit,
    sharedFeatures: FutachaSharedFeatures?,
    sharedPreferencesRef: StateRef<Map<String, String>>,
    sheets: FutaberThreadSheetState,
    tabKeyForNg: String,
    threadScreenShownRef: StateRef<Boolean>,
    urlSchemeOpener: FutaberUrlSchemeOpener,
    visibleReplyIndex: Map<String, List<Post>>,
) {
    var actionPost by threadMenus.actionPostState
    var archiveNotice by threadLoad.archiveNoticeState
    var archiveOpen by threadMenus.archiveOpenState
    var autoScrolling by threadView.autoScrollingState
    val currentThreadKey by currentThreadKeyRef
    var extractOpen by threadMenus.extractOpenState
    var favoriteAskOpen by threadMenus.favoriteAskOpenState
    var filter by threadMenus.filterState
    var imageNgTarget by threadMenus.imageNgTargetState
    var imagePost by threadMenus.imagePostState
    var imageSearchUrl by threadMenus.imageSearchUrlState
    val latestRows by latestRowsRef
    val liveNgDisabled by liveNgDisabledRef
    val liveNgPrepared by liveNgPreparedRef
    val livePhashRules by livePhashRulesRef
    var load by threadLoad.loadState
    var markTarget by threadMenus.markTargetState
    var mediaInitialPostNo by threadMenus.mediaInitialPostNoState
    var mediaOpen by threadMenus.mediaOpenState
    var menuOpen by threadMenus.menuOpenState
    var mhtChoiceOpen by threadMenus.mhtChoiceOpenState
    var mhtSaveFull by threadMenus.mhtSaveFullState
    var ngDialogInitialHeader by threadMenus.ngDialogInitialHeaderState
    var ngDialogOpen by threadMenus.ngDialogOpenState
    var ngDisabled by threadMenus.ngDisabledState
    var offlineCopyNotice by threadLoad.offlineCopyNoticeState
    var pendingScrollOrdinal by threadView.pendingScrollOrdinalState
    var playerUrl by threadMenus.playerUrlState
    val postTexts by postTextsRef
    var previousPage by threadLoad.previousPageState
    var quoteStack by threadMenus.quoteStackState
    var remoteConfirm by threadMenus.remoteConfirmState
    var remoteNotice by threadMenus.remoteNoticeState
    var saveOpen by threadMenus.saveOpenState
    val sharedPreferences by sharedPreferencesRef
    var smallImages by threadView.smallImagesState
    var threadScreenShown by threadScreenShownRef
    fun deliverThreadResult(sentFrom: Pair<String, String>, message: String, reload: Boolean = false): Unit = deliverThreadResultFn(sentFrom, message, reload)
    FutaberScreenLayer {
    // L-B6 (M20・M54・V33): the operation menu over the whole screen, the bottom bar included (it does not react while
    // the menu is open); its card stands on the bar's top. The original's eleven slots, then futaberOperationMenuExtras.
    if (menuOpen) {
        val closeMenu = { menuOpen = false }
        val showBubble: (FutaberQuoteKind, List<Post>) -> Unit = { kind, found ->
            menuOpen = false
            quoteStack = quoteStack + futaberMenuBubble(kind, found)
        }
        FutaberOperationMenu(
            items = futaberOperationMenuItems(
                slots = listOf(
                    FutaberMenuItem("copy-url", "URLをコピーする", Icons.Outlined.ContentCopy) {
                        clipboard.setText(futaberHistoryThreadUrl(board, ref.threadId))
                        closeMenu()
                    },
                    // M10: 0.3 of the usual size, and the label and icon turn to 「画像を大きくする」.
                    FutaberMenuItem(
                        "small-images", futaberSmallImagesLabel(smallImages),
                        if (smallImages) Icons.Outlined.PhotoSizeSelectLarge else Icons.Outlined.PhotoSizeSelectSmall
                    ) {
                        smallImages = !smallImages
                        closeMenu()
                    },
                    // M11: the posts with many replies as a bubble (the old narrowing behind 設定→スレッド「従来の動き」).
                    FutaberMenuItem(
                        "many-replies", "返信が多いレスを表示", Icons.Outlined.Forum,
                        enabled = !display.legacyManyRepliesFilter || posts.isNotEmpty(),
                        active = display.legacyManyRepliesFilter && filter.repliesOnly
                    ) {
                        if (display.legacyManyRepliesFilter) {
                            filter = filter.copy(repliesOnly = !filter.repliesOnly)
                            closeMenu()
                        } else {
                            showBubble(FutaberQuoteKind.ManyReplies,
                                futaberManyRepliesPosts(posts, visibleReplyIndex, activeHidden, display.manyRepliesThreshold))
                        }
                    },
                    FutaberMenuItem(
                        "read-aloud", if (reader.isReading) "読み上げを停止" else "読み上げを開始",
                        Icons.Outlined.RecordVoiceOver, enabled = rows.isNotEmpty(), active = reader.isReading
                    ) {
                        if (reader.isReading) reader.stop()
                        else {
                            // The reader numbers the posts as they were listed when it started; the list may change while
                            // it reads (a search, NG), so each post is looked up in the rows of the moment.
                            futaberStartReadAloudFollowing(reader, rows, listState.firstVisibleItemIndex, { latestRows }) {
                                listState.animateScrollToItem(it)
                            }
                        }
                        closeMenu()
                    },
                    // M13: the thread's address through the registered URL scheme action (nothing registered: it only closes).
                    FutaberMenuItem("url-scheme", "URLスキームアクション", Icons.Outlined.Share) {
                        closeMenu()
                        urlSchemeOpener.action(futaberHistoryThreadUrl(board, ref.threadId))
                    },
                    FutaberMenuItem(
                        "favorite", if (isFavorite) "お気に入り解除" else "お気に入りに追加",
                        if (isFavorite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                        enabled = offlineNotice == null, active = isFavorite
                    ) {
                        // Adding asks about the pictures (when there is something to keep and a place to keep it); removing just removes.
                        if (!isFavorite && mediaServices?.httpClient != null && mediaServices.fileSystem != null && futaberFavoriteHasImages(posts)) {
                            favoriteAskOpen = true
                        } else {
                            onToggleFavorite {}
                            closeMenu()
                        }
                    },
                    // M19: the player window under the title (a YouTube address of the thread, else YouTube's front page).
                    FutaberMenuItem(FUTABER_MENU_PLAYER_ID, "プレイヤーを表示", Icons.Outlined.PlayArrow) {
                        // The addresses are looked for off the main thread (audit A5).
                        val shownPosts = posts
                        scope.launch { playerUrl = withContext(AppDispatchers.parsing) { futaberPlayerStartUrl(shownPosts) } }
                        closeMenu()
                    },
                    // M15: the format is asked in an alert over the menu; キャンセル leaves the menu open.
                    FutaberMenuItem(
                        "mht-save", "MHTで保存", Icons.Outlined.ViewInAr,
                        enabled = mhtLibrary != null && offlineNotice == null && offlineCopyNotice == null && posts.isNotEmpty()
                    ) { mhtChoiceOpen = true },
                    // M16: the full-screen NG settings (左上「完了」 comes back here); the dialog where there is none.
                    FutaberMenuItem("ng-edit", "NG編集", Icons.Outlined.Block) {
                        closeMenu()
                        onOpenNgSettings?.invoke() ?: run { ngDialogOpen = true }
                    },
                    // M17: pressable at any time; the label and the icon turn (NG OFF ⇄ NG ON).
                    FutaberMenuItem(
                        "ng-toggle", futaberNgToggleLabel(ngDisabled),
                        if (ngDisabled) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, active = ngDisabled
                    ) { ngDisabled = !ngDisabled; closeMenu() },
                    // M18: pressable at any time; with no new post it goes to the end.
                    FutaberMenuItem("new", "新着へスクロール", Icons.Outlined.NewReleases) {
                        val ordinal = firstNewOrdinal
                        if (ordinal != null) {
                            filter = FutaberViewFilter()
                            pendingScrollOrdinal = ordinal
                        } else if (latestRows.isNotEmpty()) {
                            scope.launch { listState.animateScrollToItem(latestRows.lastIndex) }
                        }
                        closeMenu()
                    }
                ),
                extras = futaberOperationMenuExtras(
                    close = closeMenu,
                    liveReadAloudEnabled = !reader.isReading && !filter.isActive && rows.isNotEmpty() && offlineNotice == null &&
                        offlineCopyNotice == null && archiveNotice == null,
                    onLiveReadAloud = {
                        reader.start(rows.map { it.post }, listState.firstVisibleItemIndex, loadNewPosts = {
                            if (repository.probeThread(futaberHistoryThreadUrl(board, ref.threadId)) == ThreadPresence.GONE) null else {
                                val fetched = repository.getThreadContent(board.url, ref.threadId)
                                // As a refresh does: the posts the parser cut short are filled in from the archives,
                                // and 「更新前に戻す」 gets the page before (audit A3).
                                val content = (repository as? FutachaSharedBoardRepository)?.let { shared ->
                                    try {
                                        shared.supplement(futaberCompatThreadUrl(board, ref.threadId), fetched)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        fetched
                                    }
                                } ?: fetched
                                val shown = load.page
                                previousPage = if (shown != null && shown.posts.size != content.page.posts.size) shown else previousPage
                                load = FutaberThreadLoad(page = content.page, isLoading = false)
                                onPageLoaded(content.page.posts)
                                val newPosts = content.page.posts
                                val hiddenNow = if (liveNgDisabled) emptySet() else withContext(AppDispatchers.parsing) {
                                    futaberNgEvaluate(newPosts, liveNgPrepared)
                                }
                                var imageHidden = emptySet<String>()
                                if (!liveNgDisabled && livePhashRules.isNotEmpty()) collectCompatImagePhashHiddenPostNos(
                                    mediaServices?.httpClient, mediaServices?.store,
                                    withContext(AppDispatchers.parsing) { content.page.toCompatThreadSnapshot(tabKeyForNg, 0).posts },
                                    livePhashRules, phashThreshold) { imageHidden = it }
                                newPosts.filterNot { it.id in hiddenNow || it.id in imageHidden }
                            }
                        }) {
                            futaberRowPositionOfPost(latestRows, reader.currentPostId)?.let { index -> listState.animateScrollToItem(index) }
                        }
                    },
                    saveEnabled = mediaServices != null && offlineNotice == null && offlineCopyNotice == null && posts.isNotEmpty(),
                    onSave = { saveOpen = true },
                    onShareUrl = { shareText(futaberHistoryThreadUrl(board, ref.threadId), "text/plain", null) },
                    onOpenBrowser = { openInBrowser(futaberHistoryThreadUrl(board, ref.threadId)) },
                    undoReloadEnabled = previousPage != null,
                    onUndoReload = {
                        previousPage?.let { earlier ->
                            load = load.copy(page = earlier)
                            previousPage = null
                        }
                    },
                    isTabbed = isTabbed,
                    tabEnabled = offlineNotice == null,
                    onToggleTab = onToggleTab,
                    onWrite = { onOpenPost("") },
                    // Extensions (switched in the settings), after this app's own items.
                    extract = if (display.extExtract) FutaberMenuToggle(filter.extract != null, posts.isNotEmpty()) { extractOpen = true } else null,
                    autoScroll = if (display.extAutoScroll) FutaberMenuToggle(autoScrolling, rows.isNotEmpty()) { autoScrolling = !autoScrolling } else null,
                    onArchive = if (display.extArchiveMenu) ({ archiveOpen = true }) else null,
                    onCacheSearch = onOpenCacheSearch,
                    cacheSearchEnabled = cacheSearchEnabled,
                    ngDetail = ngDetail,
                    scrollItems = if (display.extScrollMenu) futaberScrollMenuItems(scope, listState, rows.isNotEmpty(), closeMenu) else emptyList(),
                    onImageEdit = launchImageEditor,
                    onVideoEdit = launchVideoEditor,
                    evolution = futaberEvolutionMenuItems(
                        close = closeMenu,
                        privacyEnabled = privacyMode?.enabled,
                        onTogglePrivacy = { privacyMode?.setEnabled?.invoke(privacyMode.enabled.not()) },
                        onTabStep = onVolumeKeyThread,
                        treeOn = display.extTree,
                        onToggleTree = { onWritePreference?.invoke(FutaberSettingKeys.EXT_TREE, if (display.extTree) "OFF" else "ON") }
                    )
                )
            ),
            search = FutaberMenuSearch(
                legacy = display.legacySearchFilter,
                legacyQuery = filter.query,
                onLegacyQueryChange = { filter = filter.copy(query = it) },
                legacyResultCount = rows.size.takeIf { filter.query.isNotBlank() && appliedQuery == filter.query },
                posts = posts,
                hidden = activeHidden,
                texts = postTexts,
                onShowFound = { found -> showBubble(FutaberQuoteKind.Search, found) }
            ),
            onDismiss = closeMenu
        )
        if (favoriteAskOpen) {
            // M14: futaber's 「画像をダウンロードしますか？」. The favourite is added with any choice but キャンセル; the pictures
            // are kept in the background (the app's own scope: leaving the thread must not stop it), and only once the
            // favourite is stored: a favourite that could not be saved keeps no pictures (they would stay with nothing to
            // take them away).
            val keep: (FutaberFavoriteImageChoice) -> Unit = { choice ->
                favoriteAskOpen = false
                closeMenu()
                val http = mediaServices?.httpClient
                val files = mediaServices?.fileSystem
                val tasks = appTasks
                val savedPosts = posts
                onToggleFavorite {
                    if (choice != FutaberFavoriteImageChoice.None && http != null && files != null && tasks != null) {
                        val job = tasks.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            futaberSaveFavoriteImages(http, files, board.id, board.name, board.url, ref.threadId, ref.title, savedPosts, choice)
                                .onSuccess { missed -> if (missed > 0) tasks.notify("お気に入りの画像のうち${missed}件を保存できませんでした") }
                                .onFailure { tasks.notify("お気に入りの画像を保存できませんでした") }
                        }
                        futaberTrackFavoriteImageSave(board.id, ref.threadId, job)
                        job.start()
                    }
                }
            }
            FutaberAlert(
                title = "画像をダウンロードしますか？",
                message = "お気に入りから外すと、ダウンロードした画像は削除されます。",
                buttons = listOf(
                    FutaberAlertButton("favorite-images-none", "ダウンロードしない", tag = "futaber-favorite-images-none") { keep(FutaberFavoriteImageChoice.None) },
                    FutaberAlertButton("favorite-images-thumbs", "サムネイルのみ", tag = "futaber-favorite-images-thumbs") { keep(FutaberFavoriteImageChoice.Thumbnails) },
                    FutaberAlertButton("favorite-images-full", "本体画像もダウンロードする", tag = "futaber-favorite-images-full") { keep(FutaberFavoriteImageChoice.Full) },
                    FutaberAlertButton("favorite-images-cancel", "キャンセル", FutaberAlertStyle.Cancel, tag = "futaber-favorite-images-cancel") { favoriteAskOpen = false }
                )
            )
        }
        if (mhtChoiceOpen) {
            // M15: futaber's 「MHT保存」 alert over the menu. A choice closes the menu and saves; キャンセル keeps the menu.
            FutaberAlert(
                title = "MHT保存",
                message = "サムネイルのみダウンロードしますか？",
                buttons = listOf(
                    FutaberAlertButton("mht-choose-thumbs", "サムネイルのみ", tag = "futaber-mht-choose-thumbs") {
                        mhtChoiceOpen = false; closeMenu(); mhtSaveFull = false
                    },
                    FutaberAlertButton("mht-choose-full", "本体画像もダウンロードする", tag = "futaber-mht-choose-full") {
                        mhtChoiceOpen = false; closeMenu(); mhtSaveFull = true
                    },
                    FutaberAlertButton("mht-choose-cancel", "キャンセル", FutaberAlertStyle.Cancel, tag = "futaber-mht-choose-cancel") {
                        mhtChoiceOpen = false
                    }
                )
            )
        }
    }
    val mhtFull = mhtSaveFull
    val mhtPage = load.page
    if (mhtFull != null && mhtLibrary != null && mhtPage != null) {
        FutaberMhtSaveFlow(mhtLibrary, board, ref, mhtPage, onDismiss = { mhtSaveFull = null }, fullImages = mhtFull)
    }
    if (extractOpen) {
        FutaberActionSheet(
            title = "レスを抽出",
            actions = FutaberExtract.entries.map { kind ->
                FutaberPostAction("extract-${kind.id}", kind.label) {
                    filter = filter.copy(extract = kind)
                    extractOpen = false
                }
            } + listOfNotNull(
                if (filter.extract != null) FutaberPostAction("extract-clear", "抽出を解除") {
                    filter = filter.copy(extract = null)
                    extractOpen = false
                } else null
            ),
            onDismiss = { extractOpen = false }
        )
    }
    if (archiveOpen) {
        // 「つまんね。に登録」 runs in the app's scope and reports like the remote actions (L107: leaving the
        // thread cancelled it). After leaving, a success opens no browser and is told as the app's notice.
        val sentFrom = board.id to ref.threadId
        FutaberArchiveMenuSheet(
            futaberCompatThreadUrl(board, ref.threadId), ref.title, mediaServices?.httpClient,
            scope = appTasks?.scope ?: scope,
            openUrl = { url -> if (threadScreenShown && currentThreadKey == sentFrom) openInBrowser(url) else Unit },
            onNotice = { deliverThreadResult(sentFrom, it) }, onDismiss = { archiveOpen = false }
        )
    }
    // The dialogs (each a window of its own), in this layer's scope so the screen's composable stays small.
    val markedPostNo = markTarget
    if (markedPostNo != null && markContext != null) com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow {
        androidx.compose.material3.AlertDialog(onDismissRequest = { markTarget = null },
            title = { Text("レスマーク") }, text = {
                com.valoser.futacha.shared.ui.board.ManualPostMarkActions(markedPostNo, markContext)
            }, confirmButton = { androidx.compose.material3.TextButton(onClick = { markTarget = null; actionPost = null }) { Text("閉じる") } })
    }
    val searchUrl = imageSearchUrl
    if (searchUrl != null && mediaServices != null) {
        // The search screens read the compat palette; the picture viewer's mapping keeps them in this mode's colours.
        androidx.compose.runtime.CompositionLocalProvider(
            LocalCompatibilityPalette provides futaberMediaPalette(colors),
            // The search targets chosen in the settings are read from the shared features.
            LocalFutachaSharedFeatures provides sharedFeatures
        ) {
            ThreadImageSearchDialog(searchUrl, mediaServices.httpClient, mediaServices.cookieRepository) { imageSearchUrl = null }
        }
    }
    val ngTarget = imageNgTarget
    if (ngTarget != null && sharedFeatures != null) {
        androidx.compose.runtime.CompositionLocalProvider(LocalCompatibilityPalette provides futaberMediaPalette(colors)) {
            FutachaImageNgRegistration(
                sharedFeatures, boardKeyForNg, ClassicImageNgSource.THREAD, ngTarget.second,
                "No.${ngTarget.first.id}", { imageNgTarget = null }
            )
        }
    }
    remoteConfirm?.let { (action, target) ->
        FutaberRemoteActionDialog(
            action = action,
            postNumber = target.id,
            onConfirm = { imageOnly -> remoteConfirm = null; runRemoteAction(action, target, imageOnly) },
            onDismiss = { remoteConfirm = null },
            offerImageOnly = futaberOffersImageOnlyDelete(display.extPostDetailOps, action, target)
        )
    }
    // M21: the original's seven items, then this app's own and the extensions (futaberPostSheetExtras, for F-B2).
    actionPost?.let { target ->
        val close = { actionPost = null }
        val offline = offlineNotice != null || offlineCopyNotice != null
        FutaberActionSheet(
            title = futaberPostSheetTitle(posts, target),
            actions = futaberPostSheetActions(
                post = target,
                onQuote = onOpenPost,
                // M23: the original's copy panel; the old instant copy stays behind its switch (設定→スレッドの末尾).
                onCopy = {
                    if (display.instantCopy) clipboard.setText(futaberPostPlainText(target)) else sheets.copyPost = target
                },
                onRemote = { action ->
                    val blocked = futaberRemoteActionBlockedReason(action, offline, deleteKey)
                    when {
                        blocked != null -> remoteNotice = blocked
                        // M24: the report asks with the original's sheet (「レス:N」 / 「delを送信」).
                        action == FutaberRemoteAction.Report -> sheets.reportPost = target
                        action.confirmTitle == null -> runRemoteAction(action, target, false)
                        else -> remoteConfirm = action to target
                    }
                },
                extras = futaberPostSheetExtras(
                    onNgRegister = {
                        // The ID is the most precise key; without one, the name (unless it is the board's default).
                        ngDialogInitialHeader = futaberNgHeaderOf(target)
                        ngDialogOpen = true
                    },
                    markEnabled = markContext != null,
                    onMark = { markTarget = target.id },
                    detail = futaberPostDetailActions(
                        display.extPostDetailOps, postDetailOps, target, posts, close = close, onOpenPost = onOpenPost, openQuote = openQuote
                    )
                )
            ).map { action -> action.copy(onClick = { close(); action.onClick() }) },
            onDismiss = close
        )
    }
    // M25・C26: the picture's sheet, titled by its file name. Drawn after the bubbles, so the one opened from a bubble is
    // on top of it (L145).
    imagePost?.let { target ->
        val url = futaberImageUrlOf(target)
        val close = { imagePost = null }
        FutaberActionSheet(
            title = futaberImageSheetTitle(target, posts),
            actions = futaberImageSheetActions(
                url = url,
                viewerAvailable = mediaServices != null && load.page != null,
                servicesAvailable = mediaServices != null,
                lens = display.googleLens,
                onView = { mediaInitialPostNo = target.id; mediaOpen = true },
                onBrowser = urlSchemeOpener::browser,
                onAscii2d = { sheets.directSearch = futaberAscii2dSearch(it) },
                // M13: the picture's address through the registered URL scheme action.
                onUrlScheme = { url?.let(urlSchemeOpener::action) },
                onCopyUrl = { clipboard.setText(it) },
                onNg = { imageNgTarget = target to it },
                onLens = { sheets.directSearch = futaberLensSearch(it) },
                extras = futaberImageSheetExtras(
                    url, mediaServices != null, onSearch = { imageSearchUrl = it },
                    menu = futaberImageMenuExtraActions(display.extImageMenu, url, imageSaver)
                )
            ).map { action -> action.copy(onClick = { close(); action.onClick() }) },
            onDismiss = close
        )
    }
    FutaberThreadSheetsHost(
        sheets = sheets, posts = posts, ngWords = ngWords, ngHeaders = ngHeaders, hiddenCount = hidden.size,
        onChangeNgWords = onChangeNgWords, onChangeNgHeaders = onChangeNgHeaders,
        reportNgOffered = display.extReportNg,
        onReport = { target, alsoNg -> runRemoteAction(FutaberRemoteAction.Report, target, alsoNg) },
        onOpenPost = onOpenPost,
        onCopy = { clipboard.setText(it) },
        onShare = { shareText(it, "text/plain", null) },
        onNotice = { remoteNotice = it },
        mediaServices = mediaServices, preferences = sharedPreferences, openUrl = openInBrowser
    )
    }
}
