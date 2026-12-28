package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.ui.lazy.uniqueItemsIndexed
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.classic.isFallenSitePage
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository
import com.valoser.futacha.shared.ui.board.rememberEdgeSwipeRefreshBinding
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl
import com.valoser.futacha.shared.ui.futaber.futaberFriendlyLoadError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.OffMainMemo
import com.valoser.futacha.shared.ui.PlainTextClipboard
import com.valoser.futacha.shared.ui.futaber.FutaberReadAloud
import com.valoser.futacha.shared.ui.futaber.FutaberThreadAiHolder
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.ui.board.thread.ThreadOpeningSummaryTracker
import com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpState

/** The copy of a thread every mode shares on this device: how to read it, and how to keep a page the board gave. */
internal class FtutterDeviceCopy(val read: suspend () -> ThreadPage?, val keep: (ThreadPage) -> Unit)

@Composable
internal fun FtutterThreadLoadEffect(
    threadLoad: FtutterThreadLoadState,
    board: BoardSummary,
    extensions: FtutterExtensions,
    history: ThreadHistoryEntry?,
    initialRefreshSignal: Int,
    nextReloadAutomatic: BooleanArray,
    onFallen: () -> Unit,
    onLivePageConfirmed: () -> Unit,
    onNotice: (String) -> Unit,
    onPageLoaded: (List<Post>) -> Unit,
    onPageSnapshot: (ThreadPage) -> Unit,
    /** The device's copy of the thread: read when the board has none to give, kept of a page it gave. */
    deviceCopy: FtutterDeviceCopy?,
    ref: FtutterThreadRef,
    refreshOnOpen: Boolean,
    refreshSignal: Int,
    repository: BoardRepository,
    remoteActions: FtutterThreadActions,
    answerKey: String,
    searchJumpState: ThreadSearchJumpState?,
    selfIds: Set<String>,
    settings: FtutterThreadSettings,
    storedReadCount: Int?,
    visitTracker: ThreadOpeningSummaryTracker,
    posts: List<Post>,
) {
    var loading by threadLoad.loadingState
    val page by threadLoad.pageState
    val refreshTick by threadLoad.refreshTickState
    val latestOnFallen by rememberUpdatedState(onFallen)
    val latestOnLivePageConfirmed by rememberUpdatedState(onLivePageConfirmed)
    val latestOnNotice by rememberUpdatedState(onNotice)
    val latestOnPageLoaded by rememberUpdatedState(onPageLoaded)
    val latestOnPageSnapshot by rememberUpdatedState(onPageSnapshot)
    val latestDeviceCopy by rememberUpdatedState(deviceCopy)
    // With nothing on the screen, what this device has of the thread. The archives are asked at the same time.
    val showDeviceCopy by rememberUpdatedState<suspend () -> Unit> {
        val copy = if (page == null) deviceCopy?.read?.invoke() else null
        if (copy != null) {
            val linked = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { copy.ftutterRelinked(checkCancelled = { ensureActive() }) }
            if (threadLoad.showDeviceCopy(linked)) latestOnPageLoaded(linked.posts)
        }
    }
    LaunchedEffect(board.id, ref.threadId, refreshTick, refreshSignal) {
        val held = page
        val requestedPostMissingFromCache = searchJumpState?.pending
            ?.takeIf { it.matches(ftutterThreadUrl(board, ref.threadId)) }
            ?.let { request -> held?.posts?.none(request::matchesPost) == true } == true
        if (held != null && !requestedPostMissingFromCache && !ftutterThreadPageIsStale(held, history) &&
            !refreshOnOpen && refreshTick == 0 && refreshSignal == initialRefreshSignal) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val before = page?.posts.orEmpty()
        val asked = remoteActions.answers.begin()
        // 「タブを全て更新」 was answered meanwhile, asked later than this load: this older answer is neither shown nor kept.
        fun askAgain() {
            nextReloadAutomatic[0] = true
            threadLoad.refreshTick++
        }
        val openingFetch = !visitTracker.isCompleted && FtutterExtension.OPEN_SUMMARY in extensions &&
            storedReadCount != null && storedReadCount > 0
        try {
            val automatic = nextReloadAutomatic[0].also { nextReloadAutomatic[0] = false }
            val shown = com.valoser.futacha.shared.ui.board.fetchShownThreadPage(
                repository, board.url, ref.threadId, futaberCompatThreadUrl(board, ref.threadId), automatic,
                // With nothing on the screen, the posts in hand are read while the archives are asked for the others.
                onFirstPage = { first ->
                    if (page == null) {
                        val linked = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { first.ftutterRelinked(checkCancelled = { ensureActive() }) }
                        if (threadLoad.showFirst(linked)) latestOnPageLoaded(linked.posts)
                    }
                }
            )
            val linked = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { shown.page.ftutterRelinked(checkCancelled = { ensureActive() }) }
            // あいもげ answers a fallen thread with its posts (ThreadPage.archived): shown, but as fallen (no replies).
            val siteFallen = shown.siteFallen
            if (!remoteActions.answers.adopt(answerKey, asked)) return@LaunchedEffect askAgain()
            if (threadLoad.showSiteAnswer(linked, siteFallen)) {
                latestOnPageSnapshot(linked)
                if (!siteFallen) latestDeviceCopy?.keep?.invoke(shown.page)
                latestOnPageLoaded(linked.posts)
                if (siteFallen) latestOnFallen() else latestOnLivePageConfirmed()
                if (before.isNotEmpty() && !openingFetch) {
                    ftutterRefreshNotice(before, linked.posts, selfIds, settings)?.let(latestOnNotice)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val status = error.statusCodeOrNull()
            if (status == 404 || status == 410) {
                // 落ち：手元のデータは残し、末尾の帯で知らせ、過去ログは自動で取る（原作は404だけ、ふたちゃどおり410も）。
                if (!remoteActions.answers.adopt(answerKey, asked)) return@LaunchedEffect askAgain()
                threadLoad.showGone()
                latestOnFallen()
                // M23：1度も読めていない時、原作は帯だけで知らせを出さない。
                if (!ftutterFallenBandsOnly(page != null, true)) latestOnNotice("スレッドは落ちています")
                showDeviceCopy()
            } else {
                val message = futaberFriendlyLoadError(error, "スレッド")
                showDeviceCopy()
                when (threadLoad.showFailure(message)) {
                    FtutterFailureShown.IN_PLACE_OF_THE_POSTS -> Unit
                    FtutterFailureShown.POSTS_STAY -> latestOnNotice(message)
                }
            }
        } finally {
            // Not when a newer load took over: that one is loading.
            if (currentCoroutineContext().isActive) loading = false
        }
    }
}

@Composable
internal fun FtutterThreadBody(
    actionKey: String,
    actions: FtutterPostActions,
    aiHolder: FutaberThreadAiHolder,
    aiStateStore: AppStateStore?,
    archiveBusy: Boolean,
    threadSheets: FtutterThreadSheetState,
    board: BoardSummary,
    clipboard: PlainTextClipboard,
    colors: FtutterColors,
    context: FtutterThreadContext,
    design: FtutterDesignSettings,
    endBand: FtutterEndBand,
    threadLoad: FtutterThreadLoadState,
    extensions: FtutterExtensions,
    galleryMemo: OffMainMemo<List<Any?>, List<ClassicPostSnapshot>?>,
    gesture: FtutterGestureSettings,
    handleGestureFn: (FtutterGestureAction, Boolean) -> Unit,
    hidden: FtutterHidden,
    jumpAndHighlight: (Int) -> Unit,
    layers: SnapshotStateList<FtutterPopupLayer>,
    listState: LazyListState,
    mediaHiddenIds: HashSet<String>,
    mediaSettings: FtutterMediaSettings,
    mediaTools: FtutterMediaSaveTools?,
    metrics: FtutterToolbarMetrics,
    onBack: () -> Unit,
    onEditToolbar: () -> Unit,
    onNotice: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onReply: (String?) -> Unit,
    onSaveMht: (ThreadPage) -> Unit,
    onSaveThread: (ThreadPage) -> Unit,
    onSearchImage: (String) -> Unit,
    onSearchImageWith: (String, FtutterViewerSearchEngine) -> Unit,
    onSwipeTab: ((Boolean) -> Unit)?,
    openUrl: (String) -> Unit,
    posts: List<Post>,
    preferences: Map<String, String>,
    pushLayer: (FtutterPopupLayer) -> Unit,
    reader: FutaberReadAloud,
    ref: FtutterThreadRef,
    refreshFn: (Boolean) -> Unit,
    remoteActions: FtutterThreadActions,
    rows: List<FtutterRow>,
    savePreference: (String, String) -> Unit,
    savePreferencesTogether: FtutterSaveTogether,
    scope: CoroutineScope,
    selfIndexes: List<Int>,
    settings: FtutterThreadSettings,
    showMyself: (Float?) -> Unit,
    startReading: () -> Unit,
    storePosition: () -> Unit,
    subtitle: String,
    tabOnTop: Boolean,
    tabStrip: @Composable () -> Unit,
    title: String,
    toolbar: List<FtutterToolbarEntry<FtutterThreadTool>>,
) {
    var autoScrolling by threadSheets.autoScrollingState
    val errorText by threadLoad.errorTextState
    val fallen by threadLoad.fallenState
    var filter by threadSheets.filterState
    var galleryOpen by threadSheets.galleryOpenState
    var highlight by threadSheets.highlightState
    var loading by threadLoad.loadingState
    val page by threadLoad.pageState
    var refreshTick by threadLoad.refreshTickState
    var searching by threadSheets.searchingState
    var viewer by threadSheets.viewerState
    fun handleGesture(action: FtutterGestureAction, fromMenu: Boolean = false): Unit = handleGestureFn(action, fromMenu)
    fun refresh(fromBottom: Boolean): Unit = refreshFn(fromBottom)
    Box(Modifier.fillMaxSize().background(colors.background).testTag("ftutter-thread")) {
        Column(Modifier.fillMaxSize()) {
            if (searching) {
                FtutterSearchBar(
                    query = filter.query,
                    onQueryChange = { filter = filter.copy(query = it) },
                    onClose = { searching = false; filter = filter.copy(query = "") }
                )
            } else {
                FtutterTopBar(
                    title = title, subtitle = subtitle, onBack = { storePosition(); onBack() },
                    onOpenDrawer = if (preferences.ftutterBool(FtutterKeys.DRAWER_BUTTON_TOP_LEFT, false)) onOpenDrawer else null
                ) {
                    IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("ftutter-thread-settings")) {
                        Icon(Icons.Rounded.Settings, contentDescription = "設定", tint = colors.onToolBar)
                    }
                }
            }
            if (tabOnTop) tabStrip()
            com.valoser.futacha.shared.ui.aimoge.AimogeSupportBannerBar(board.url)
            if (aiStateStore != null) com.valoser.futacha.shared.ui.futaber.FutaberThreadAiPanel(aiHolder)
            FtutterGestureLayer(
                settings = gesture,
                enabled = layers.isEmpty(),
                onAction = { action -> handleGesture(action) },
                onSwipe = onSwipeTab,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                val current = page
                if (current == null && !loading && ftutterFallenBandsOnly(false, fallen)) {
                    // M23：原作は「ここまで読んだ」と落ちた帯だけ、その下は空白。
                    Column(Modifier.fillMaxSize().testTag("ftutter-thread-fallen")) {
                        FtutterBandCard("ここまで読んだ", colors.dividerCard, colors.onDividerCard, Modifier.testTag("ftutter-kokomade")) {}
                        FtutterBandCard(endBand.text, colors.dividerCard, FTUTTER_FALLEN_TEXT, Modifier.testTag("ftutter-end-band")) {}
                    }
                } else if (current == null) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        if (loading) CircularProgressIndicator(color = colors.indicator)
                        errorText?.let {
                            Text(it, color = colors.text, modifier = Modifier.padding(16.dp).testTag("ftutter-thread-error"))
                            TextButton(onClick = { refreshTick++ }) { Text("再読み込み") }
                        }
                        if (archiveBusy && !loading) CircularProgressIndicator(color = colors.indicator)
                    }
                } else {
                    val binding = rememberEdgeSwipeRefreshBinding(listState, loading, "ftutterThread")
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize()
                            .ftutterPullRefresh(binding, settings.pullTop, settings.pullBottom, loading) { fromBottom -> refresh(fromBottom = fromBottom) }
                            .testTag("ftutter-thread-list")
                    ) {
                        uniqueItemsIndexed(rows, key = { index, row -> ftutterRowListKey(index, row) }) { _, row ->
                            when (row) {
                                FtutterRow.ReadMark -> FtutterBandCard("ここまで読んだ", colors.dividerCard, colors.onDividerCard,
                                    Modifier.testTag("ftutter-kokomade")) { showMyself(null) }
                                is FtutterRow.PostRow -> FtutterPostView(
                                    index = row.index, depth = row.depth, context = context, actions = actions,
                                    highlighted = highlight != null && highlight == posts.getOrNull(row.index)?.id, inPopup = false
                                )
                                is FtutterRow.HiddenRow -> FtutterHiddenRowView(row.index, row.depth, design, row.isNg, shownNumber = posts.getOrNull(row.index)?.displayNumber ?: row.index) { anchor ->
                                    actions.onHiddenTap(row.index, anchor)
                                }
                            }
                        }
                        item(key = "end") {
                            val (bg, fg) = when (endBand.state) {
                                FtutterEndState.ARCHIVED -> Color(0xFF69F0AE) to Color(0xFF000000)
                                FtutterEndState.DANGER -> Color(0xFFF44336) to Color(0xFFFFFFFF)
                                FtutterEndState.NORMAL -> colors.dividerCard to colors.onDividerCard
                                FtutterEndState.FALLEN -> colors.dividerCard to FTUTTER_FALLEN_TEXT
                            }
                            FtutterBandCard(endBand.text, bg, fg, Modifier.testTag("ftutter-end-band")) { showMyself(null) }
                        }
                    }
                }
                FtutterScrollbar(settings.scrollbar, listState)
                // 拡張：読み上げ中・オートスクロール中の帯。
                if (reader.isReading) {
                    FtutterRunningChip(
                        "読み上げ中", "ftutter-reading",
                        listOf("前へ" to { reader.skip(-1) }, "次へ" to { reader.skip(1) }, "停止" to { reader.stop() }),
                        Modifier.align(Alignment.BottomCenter)
                    )
                } else if (autoScrolling) {
                    FtutterRunningChip("オートスクロール中", "ftutter-auto-scroll", listOf("停止" to { autoScrolling = false }),
                        Modifier.align(Alignment.BottomCenter))
                }
            }
            if (!tabOnTop) tabStrip()
            FtutterThreadToolbar(
                entries = toolbar,
                metrics = metrics,
                settings = settings,
                filter = filter,
                deletedCount = hidden.deleted.size,
                ngCount = hidden.ng.size,
                selfCount = selfIndexes.size,
                extensions = extensions,
                reading = reader.isReading,
                autoScrolling = autoScrolling,
                onGesture = { handleGesture(it, fromMenu = true) },
                onTool = { tool ->
                    when (tool) {
                        FtutterThreadTool.DRAWER -> onOpenDrawer()
                        FtutterThreadTool.TREE -> savePreference(FtutterKeys.IS_TREE, (!settings.isTree).toString())
                        FtutterThreadTool.POPULAR -> filter = filter.copy(popular = !filter.popular)
                        FtutterThreadTool.IMAGE_POSTS -> filter = filter.copy(imagesOnly = !filter.imagesOnly)
                        FtutterThreadTool.TAB -> savePreference(FtutterKeys.SHOW_TAB, (!settings.showTab).toString())
                        FtutterThreadTool.PRIVACY -> savePreference(FtutterKeys.IS_PRIVACY, (!settings.isPrivacy).toString())
                        FtutterThreadTool.UP -> scope.launch { listState.scrollToItem(0) }
                        FtutterThreadTool.DOWN -> scope.launch { listState.scrollToItem((rows.size + 1).coerceAtLeast(0)) }
                        FtutterThreadTool.GALLERY -> galleryOpen = true
                        FtutterThreadTool.REPLY -> onReply(null)
                        FtutterThreadTool.SEARCH -> searching = !searching
                        FtutterThreadTool.REFRESH -> refresh(fromBottom = false)
                        else -> Unit
                    }
                },
                onImagePostsLongPress = { galleryOpen = true },
                onMenu = { item ->
                    when (item) {
                        FtutterThreadMenuItem.DELETED -> pushLayer(FtutterPopupLayer(ftutterPopupItems(posts, hidden.deleted.sorted()), forceShow = true))
                        FtutterThreadMenuItem.NG -> pushLayer(FtutterPopupLayer(ftutterPopupItems(posts, hidden.ng.sorted()), forceShow = true))
                        FtutterThreadMenuItem.MINE -> showMyself(null)
                        FtutterThreadMenuItem.TOOLBAR_EDIT -> onEditToolbar()
                        FtutterThreadMenuItem.PRIVACY -> savePreference(FtutterKeys.IS_PRIVACY, (!settings.isPrivacy).toString())
                        FtutterThreadMenuItem.SAVE -> page?.let(onSaveThread) ?: onNotice("スレが未取得です")
                        FtutterThreadMenuItem.COPY_URL -> {
                            clipboard.setText(ftutterThreadUrl(board, ref.threadId)) { onNotice("URLをコピーしました") }
                        }
                        FtutterThreadMenuItem.BROWSER -> openUrl(ftutterThreadUrl(board, ref.threadId))
                        FtutterThreadMenuItem.READ_ALOUD -> if (reader.isReading) reader.stop() else { autoScrolling = false; startReading() }
                        FtutterThreadMenuItem.AUTO_SCROLL -> { if (!autoScrolling) reader.stop(); autoScrolling = !autoScrolling }
                        FtutterThreadMenuItem.MHT -> page?.let(onSaveMht) ?: onNotice("スレが未取得です")
                    }
                }
            )
        }
        if (layers.isNotEmpty()) {
            // ポップアップの中のジェスチャー（原作 TreeDialog2）：前へ・戻る・次へは一番上の1枚を閉じ、一番上へ・一番下へは
            // その1枚の中を動かす。
            val popupScroll = remember { arrayOfNulls<LazyListState>(1) }
            FtutterGestureLayer(
                settings = gesture,
                enabled = true,
                onAction = { action ->
                    when (action) {
                        FtutterGestureAction.PREVIOUS, FtutterGestureAction.BACK, FtutterGestureAction.NEXT ->
                            if (layers.isNotEmpty()) layers.removeLastOrNull()
                        FtutterGestureAction.TOP -> scope.launch { popupScroll[0]?.scrollToItem(0) }
                        FtutterGestureAction.BOTTOM -> scope.launch { popupScroll[0]?.let { it.scrollToItem((it.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) } }
                        else -> Unit
                    }
                },
                modifier = Modifier.fillMaxSize()
            ) {
                FtutterPopupStack(
                    layers = layers,
                    context = context,
                    actions = actions,
                    toolbarHeightDp = metrics.iconHeight,
                    onDismissTop = { if (layers.isNotEmpty()) layers.removeLastOrNull() },
                    onTopListState = { popupScroll[0] = it }
                )
            }
        }
        val tools = mediaTools ?: FtutterMediaSaveTools("既定の保存先", {}, {}, { _, _, _ -> FtutterBatchSaveResult(0, emptyList()) }, false)
        val mediaAlpha = if (settings.isPrivacy) (1.0 - design.privacyThreadZoom).toFloat() else 1f
        // 番号カードのタップ：一覧・ビューアを閉じて、スレのそのレスへ移って強調する。
        val backToPost: (String) -> Unit = { postNo ->
            viewer = null
            galleryOpen = false
            layers.clear()
            posts.indexOfFirst { it.id == postNo }.takeIf { it >= 0 }?.let(jumpAndHighlight)
        }
        if (galleryOpen) {
            // 解析用のスレッドで作り、スレの画面の間は持っておく（再監査M23）。できるまでは一覧を出さない。
            val heldGalleryMedia = com.valoser.futacha.shared.ui.rememberOffMain<List<Any?>, List<com.valoser.futacha.shared.classic.ClassicPostSnapshot>?>(
                galleryMemo, listOf(com.valoser.futacha.shared.ui.SameInstance(posts), mediaSettings.excludeDeleted), null
            ) { _, _ -> ftutterMediaPosts(posts, mediaSettings.excludeDeleted) }
            // Keep the conversion cached independently of NG, but never show that raw snapshot.
            // Filtering here also applies late image/AI results immediately, and restores
            // media on unhide without losing the gallery selection or rebuilding every post.
            val galleryMedia = remember(heldGalleryMedia, mediaHiddenIds) {
                heldGalleryMedia?.let { ftutterVisibleMedia(it, mediaHiddenIds) }
            }
            if (galleryMedia != null) FtutterGalleryScreen(
                gesture = gesture,
                onRefresh = { refresh(fromBottom = false) },
                media = galleryMedia,
                columns = mediaSettings.galleryColumns,
                settings = mediaSettings,
                privacyAlpha = if (settings.isPrivacy) (1.0 - design.privacyThread).toFloat() else 1f,
                tools = tools,
                saveCoroutineScope = remoteActions.scope,
                onSaveNotice = onNotice,
                onColumns = { savePreference(FtutterKeys.GALLERY_COLUMNS, it.toString()) },
                // 一覧から開くビューアは、設定に関係なくスレ全体（原作）。
                onOpenViewer = { index ->
                    galleryMedia.getOrNull(index)?.let { viewer = FtutterOpenedMedia(heldGalleryMedia.orEmpty(), it, keepPostId = it.postNo) }
                },
                onBackToPost = backToPost,
                onClose = { galleryOpen = false }
            )
        }
        viewer?.let { opened ->
            val visibleMedia = remember(opened, posts, mediaHiddenIds, mediaSettings.excludeDeleted) {
                opened.shownNow(posts, mediaHiddenIds, mediaSettings.excludeDeleted)
            }
            val hiddenPosts = remember(posts, hidden) { FtutterHiddenIds.of(posts, hidden) }
            if (visibleMedia.isEmpty()) {
                LaunchedEffect(opened, visibleMedia) { viewer = null }
            } else FtutterViewerScreen(
                media = visibleMedia,
                initialIndex = visibleMedia.indexOf(opened.start).coerceAtLeast(0),
                hiddenPosts = hiddenPosts,
                design = design,
                settings = mediaSettings,
                privacyAlpha = mediaAlpha,
                tools = tools,
                onSaveNotice = onNotice,
                posts = posts,
                conversationOf = { postNo ->
                    kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { ftutterConversationOfPost(posts, postNo) }
                },
                onToggleStrip = { savePreference(FtutterKeys.SHOW_GALLERY_TAB, (!mediaSettings.showStrip).toString()) },
                onSearch = onSearchImage,
                searchEngines = parseFtutterViewerSearchEngines(preferences),
                onSaveSearchEngines = { engines, onSaved ->
                    savePreferencesTogether(mapOf(FTUTTER_VIEWER_SEARCH_ENGINES_KEY to encodeFtutterViewerSearchEngines(engines)), onSaved)
                },
                onSearchWith = onSearchImageWith,
                onNotice = onNotice,
                onOpenBrowser = openUrl,
                onBackToPost = backToPost,
                onClose = { viewer = null }
            )
        }
        // M86：原作は送っている間（そうだね・del・削除）、画面を暗くしてスピナーを出す。押しは下へ通さない。
        // The scrim stays at most FTUTTER_REMOTE_SCRIM_MAX_MILLIS: a server that does not answer no longer leaves the screen
        // untouchable; the send goes on, and another press is told to wait (audit C5).
        val remoteBusy = remoteActions.isBusy("$actionKey:remote")
        var remoteScrimExpired by remember(remoteBusy) { mutableStateOf(false) }
        if (remoteBusy) LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(FTUTTER_REMOTE_SCRIM_MAX_MILLIS)
            remoteScrimExpired = true
        }
        if (ftutterRemoteScrimShown(remoteBusy, remoteScrimExpired)) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
                    // TalkBack (owner 2026-12-09): the veil is read, and the thread under it is no longer reached.
                    .semantics { contentDescription = "送信中" }
                    .testTag("ftutter-remote-busy"),
                contentAlignment = Alignment.Center
            ) { androidx.compose.material3.CircularProgressIndicator(color = Color.White) }
        }
    }
}

@Composable
internal fun FtutterThreadPostMenuHost(
    board: BoardSummary,
    threadSheets: FtutterThreadSheetState,
    context: FtutterThreadContext,
    extensions: FtutterExtensions,
    manualMarks: Set<String>,
    onReply: (String?) -> Unit,
    onSoudaneSent: () -> Unit,
    onToggleMark: (String, Boolean) -> Unit,
    postMenu: List<FtutterToolbarEntry<FtutterPostMenuItem>>,
    posts: List<Post>,
    ref: FtutterThreadRef,
    repository: BoardRepository,
    runRemoteFn: (String, String, Boolean, () -> String, String, (Throwable) -> String?, suspend () -> Unit) -> Unit,
    sendDelFn: (Post, Boolean) -> Unit,
    soudaneSent: SnapshotStateMap<String, Int>,
) {
    var chooseQuoteFor by threadSheets.chooseQuoteForState
    var copyFor by threadSheets.copyForState
    var delConfirm by threadSheets.delConfirmState
    var deleteFor by threadSheets.deleteForState
    var menuPost by threadSheets.menuPostState
    var ngDraft by threadSheets.ngDraftState
    var ngKindFor by threadSheets.ngKindForState
    var reorderMenu by threadSheets.reorderMenuState
    fun runRemote(label: String, success: String, refreshAfter: Boolean, resultMessage: () -> String = { success }, busyMessage: String = FTUTTER_REMOTE_BUSY_NOTICE, failureMessage: (Throwable) -> String? = { null }, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Unit = runRemoteFn(label, success, refreshAfter, resultMessage, busyMessage, failureMessage, block)
    fun sendDel(post: Post, alsoNg: Boolean): Unit = sendDelFn(post, alsoNg)
    menuPost?.let { postId ->
        val index = ftutterIndexOfPost(posts, postId)
        val post = posts.getOrNull(index)
        if (post == null) {
            LaunchedEffect(postId) { menuPost = null }
        } else {
            val screenHeight = with(LocalDensity.current) {
                androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp().value
            }
            FtutterPostMenuDialog(
                header = { FtutterPostView(index, 0, context.copyForMenu(), FTUTTER_INERT_ACTIONS, highlighted = false, inPopup = true) },
                entries = postMenu,
                marked = post.id in manualMarks,
                disabled = if (post.id in soudaneSent) setOf(FtutterPostMenuItem.SOUDANE) else emptySet(),
                maxPreviewHeightDp = (screenHeight * 0.3f).toInt(),
                onDismiss = { menuPost = null },
                onReorder = { reorderMenu = true },
                onItem = { item ->
                    menuPost = null
                    val lines = com.valoser.futacha.shared.parser.messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN))
                    when (item) {
                        FtutterPostMenuItem.QUOTE -> onReply(ftutterQuoteLines(lines))
                        FtutterPostMenuItem.QUOTE_NO -> onReply(">No.${post.id}\n")
                        FtutterPostMenuItem.QUOTE_SELECT -> chooseQuoteFor = post
                        // そうだねは原作どおり確認なしで送る。
                        FtutterPostMenuItem.SOUDANE -> runRemote("そうだねに失敗しました", "", refreshAfter = true,
                            failureMessage = { ftutterSoudaneFailureNotice(it) }) {
                            val body = repository.voteSaidaneResponse(board.url, ref.threadId, post.id)
                            // 原作は応答の「0」を失敗とする（H12）。
                            if (!ftutterSaidaneCounted(body)) throw FtutterSaidaneNotCountedException()
                            soudaneSent[post.id] = ftutterSoudaneAfterVote(body, post.saidaneLabel)
                            onSoudaneSent()
                        }
                        FtutterPostMenuItem.DELETE -> deleteFor = post
                        // M40：原作はdelを確認なしで送る。NGにも登録する拡張の時は確かめる。
                        FtutterPostMenuItem.DEL -> if (FtutterExtension.REPORT_NG in extensions) delConfirm = post
                            else sendDel(post, alsoNg = false)
                        FtutterPostMenuItem.MARK -> onToggleMark(post.id, post.id !in manualMarks)
                        FtutterPostMenuItem.COPY -> copyFor = post
                        FtutterPostMenuItem.NG -> if (ftutterPosterIdentity(post) == null) {
                            ngDraft = FtutterNgRule(ftutterNgWordText(post), FtutterNgType.WORD.stored, ita = FtutterNgBoard(board.name, board.url))
                        } else ngKindFor = post
                    }
                }
            )
        }
    }
}
