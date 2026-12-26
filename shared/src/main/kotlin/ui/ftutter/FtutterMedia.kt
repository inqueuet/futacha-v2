package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.ui.util.ScrollableToolbarRow

import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiViewerImagePage
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.valoser.futacha.shared.ui.toshiaki.toshiakiUniqueMediaKeys
import com.valoser.futacha.shared.ui.toshiaki.isCompatVideoMediaUrl
import com.valoser.futacha.shared.ui.toshiaki.resolveCompatViewerMediaUrl
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 保存のための道具（保存先・1件の保存・まとめての保存）。アプリ側で作って渡す。 */
internal class FtutterMediaSaveTools(
    /** 保存先の名前（ボタンに出す）。未設定は既定の場所。 */
    val destinationLabel: String,
    /** 保存先を選び直す（ふたちゃと共有の保存先）。 */
    val chooseDestination: () -> Unit,
    /** 1件を保存する（保存先が未設定なら先に選ぶ）。 */
    val saveOne: (url: String) -> Unit,
    /** まとめて保存する。結果は保存できた数・できなかった数と、途中で止まった理由。 */
    @com.valoser.futacha.shared.util.OutlivesTheScreen val saveMany: suspend (urls: List<String>, com.valoser.futacha.shared.model.SaveLocation?, onProgress: (done: Int) -> Unit) -> FtutterBatchSaveResult,
    val isSaving: Boolean,
    /** 画像をコピー（静止画だけ）。HTTP のクライアントが無い時は null。 */
    val copyImage: ((url: String) -> Unit)? = null,
    /** Runs [saveMany]'s start with the place to save in, asked for first when there is none yet, as for one picture. */
    val withDestination: (start: (com.valoser.futacha.shared.model.SaveLocation?) -> Unit) -> Unit = { it(null) }
)

/** 番号カード（原作 BackToIndexCard）：左上の小さなカードにレスの通し番号。タップでスレのそのレスへ戻る。 */
@Composable
private fun FtutterIndexCard(position: Int, modifier: Modifier = Modifier, onTap: () -> Unit) {
    val colors = LocalFtutterColors.current
    Box(
        // M34：原作の番号の印は青いタグに白い字。
        modifier.widthIn(min = 22.dp).background(Color(0xFF1565C0), CutCornerShape(topStart = 0.dp, bottomEnd = 6.dp))
            .clickable(onClick = onTap).padding(horizontal = 5.dp, vertical = 1.dp).testTag("ftutter-index-card"),
        contentAlignment = Alignment.Center
    ) { Text("$position", color = Color.White, fontSize = 12.sp) }
}

/** 一覧・帯の1枚。動画には再生の印を重ねる。 */
@Composable
private fun FtutterMediaCell(post: ClassicPostSnapshot, privacyAlpha: Float, modifier: Modifier = Modifier, thumbnailPixels: Int = 250, useOriginal: Boolean = false, apuAutoLoad: Int) {
    val url = resolveCompatViewerMediaUrl(post)
    Box(modifier) {
        if (useOriginal) {
            FtutterMediaHighQualityThumbnail(post, apuAutoLoad, Modifier.fillMaxSize().alpha(privacyAlpha))
        } else {
            FtutterThumbnail(
                thumbnailUrl = post.thumbnailUrl ?: url.orEmpty(),
                fullImageUrl = url?.takeUnless(::isCompatVideoMediaUrl),
                targetSizePx = thumbnailPixels,
                contentDescription = "No.${post.postNo}",
                modifier = Modifier.fillMaxSize().alpha(privacyAlpha)
            )
        }
        if (url != null && isCompatVideoMediaUrl(url)) {
            Icon(Icons.Rounded.PlayCircleOutline, contentDescription = "動画", tint = Color.White, modifier = Modifier.align(Alignment.Center).size(36.dp))
        }
    }
}

/** 保存先のボタン（原作 ChooseDirectoryButton）：枠の中に保存先の名前とフォルダの印。 */
@Composable
private fun FtutterDestinationButton(tools: FtutterMediaSaveTools, modifier: Modifier = Modifier) {
    val colors = LocalFtutterColors.current
    Row(
        modifier.padding(horizontal = 4.dp).border(1.dp, colors.outline).clickable(onClick = tools.chooseDestination)
            .padding(horizontal = 6.dp, vertical = 6.dp).testTag("ftutter-save-destination"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(tools.destinationLabel, color = colors.onToolBar, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.FolderOpen, contentDescription = "保存先", tint = colors.onToolBar)
    }
}

/**
 * 画像一覧（原作 GazouItiran）：既定4列、−（下限1）／＋で列数を変えてすぐ保存。各セルの左上にレス番号カード（タップでスレの
 * そのレスへ戻る）。長押しで選択モード（チェック、下に保存先・保存・全選択・全解除）。戻るは選択モードを解くだけ。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FtutterGalleryScreen(
    gesture: FtutterGestureSettings = FtutterGestureSettings(enabled = false),
    onRefresh: () -> Unit = {},
    media: List<ClassicPostSnapshot>,
    columns: Int,
    settings: FtutterMediaSettings = FtutterMediaSettings(),
    privacyAlpha: Float,
    tools: FtutterMediaSaveTools,
    onColumns: (Int) -> Unit,
    onOpenViewer: (index: Int) -> Unit,
    onBackToPost: (postNo: String) -> Unit,
    onClose: () -> Unit,
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    onSaveNotice: (String) -> Unit
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val colors = LocalFtutterColors.current
    val scope = rememberCoroutineScope()
    val screenPresent = remember { booleanArrayOf(true) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        screenPresent[0] = true
        onDispose { screenPresent[0] = false }
    }
    var selecting by remember { mutableStateOf(false) }
    // 選んだ画像は位置でなく画像のアドレスで持つ（監査L5：選んでいる間にスレを取り直すと並びがずれ、別の画像を保存していた）。
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    fun keyOf(post: ClassicPostSnapshot): String = resolveCompatViewerMediaUrl(post) ?: "#${post.position}"
    var confirm by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var saveJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val messageState = remember { com.valoser.futacha.shared.ui.TimedShowState<String>() }
    var message by messageState
    BackHandler(enabled = true) {
        if (selecting) { selecting = false; selected.clear() } else onClose()
    }
    with(messageState) { EndsAfter { 3_000L } }
    // 背面のスレッドへタップを通さない（監査L4）。
    Box(Modifier.fillMaxSize().background(colors.background).pointerInput(Unit) {}.testTag("ftutter-gallery")) {
        Column(Modifier.fillMaxSize()) {
            FtutterTopBar(title = if (selecting) "選択保存" else "画像一覧", onBack = {
                if (selecting) { selecting = false; selected.clear() } else onClose()
            }) {
                if (!selecting) {
                    IconButton(onClick = { if (columns > 1) onColumns(columns - 1) }, modifier = Modifier.testTag("ftutter-gallery-minus")) {
                        Icon(Icons.Rounded.Remove, contentDescription = "列を減らす", tint = colors.onToolBar)
                    }
                    Text("$columns", color = colors.onToolBar, fontSize = 18.sp, modifier = Modifier.testTag("ftutter-gallery-columns"))
                    IconButton(onClick = { onColumns(columns + 1) }, modifier = Modifier.testTag("ftutter-gallery-plus")) {
                        Icon(Icons.Rounded.Add, contentDescription = "列を増やす", tint = colors.onToolBar)
                    }
                }
            }
            // 画像一覧のジェスチャー（原作）：戻る・前へで閉じ、一番上へ・一番下へ、更新（スレッドを取り直す）。
            val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
            FtutterGestureLayer(
                settings = gesture,
                enabled = !selecting,
                onAction = { action ->
                    when (action) {
                        FtutterGestureAction.BACK, FtutterGestureAction.PREVIOUS -> onClose()
                        FtutterGestureAction.TOP -> scope.launch { gridState.scrollToItem(0) }
                        FtutterGestureAction.BOTTOM -> scope.launch { gridState.scrollToItem((media.size - 1).coerceAtLeast(0)) }
                        FtutterGestureAction.REFRESH -> onRefresh()
                        else -> Unit
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
            LazyVerticalGrid(GridCells.Fixed(columns), state = gridState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(media, key = { i, _ -> i }) { index, post ->
                    // M85：原作は切り抜かずに画像全体を出し、行の高さは行で一番高い画像に合わせて縦の中央に置く。
                    val cellAspect = 1f / ftutterGalleryRowHeightFraction(media, index, columns)
                    val ratio = ftutterGalleryImageRatio(post)
                    Box(
                        Modifier.aspectRatio(cellAspect).padding(1.dp)
                            .combinedClickable(
                                onClick = {
                                    if (selecting) selected[keyOf(post)] = selected[keyOf(post)] != true else onOpenViewer(index)
                                },
                                onLongClick = { if (!selecting) { selecting = true; selected[keyOf(post)] = true } }
                            )
                            .testTag("ftutter-gallery-cell")
                    ) {
                        Box(
                            Modifier.align(Alignment.Center).fillMaxWidth(if (ratio >= 1f) 1f else ratio).aspectRatio(ratio)
                                .testTag("ftutter-gallery-image")
                        ) {
                            FtutterMediaCell(post, privacyAlpha, Modifier.fillMaxSize(), thumbnailPixels = settings.thumbnailPixels, useOriginal = !settings.reduceThumbnail, apuAutoLoad = settings.apuAutoLoad)
                            if (!selecting) FtutterIndexCard(post.position, Modifier.align(Alignment.TopStart)) { onBackToPost(post.postNo) }
                        }
                        if (selecting) {
                            Checkbox(checked = selected[keyOf(post)] == true, onCheckedChange = { selected[keyOf(post)] = it }, modifier = Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            }
            }
            if (selecting) {
                ScrollableToolbarRow(
                    itemCount = 4, minItemWidth = 48.dp,
                    modifier = Modifier.fillMaxWidth().background(colors.toolBar).navigationBarsPadding().height(50.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FtutterDestinationButton(tools, Modifier.weight(1f))
                    IconButton(onClick = { if (selected.values.any { it }) confirm = true }, modifier = Modifier.testTag("ftutter-gallery-save")) {
                        Icon(Icons.Rounded.Download, contentDescription = "保存", tint = colors.onToolBar)
                    }
                    IconButton(onClick = { media.forEach { selected[keyOf(it)] = true } }, modifier = Modifier.testTag("ftutter-gallery-select-all")) {
                        Icon(Icons.Rounded.SelectAll, contentDescription = "全選択", tint = colors.onToolBar)
                    }
                    IconButton(onClick = { selected.clear() }) {
                        Icon(Icons.Rounded.Deselect, contentDescription = "全解除", tint = colors.onToolBar)
                    }
                }
            }
        }
        message?.let {
            Text(it, color = colors.text, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp)
                .background(colors.popUp).padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("ftutter-gallery-message"))
        }
    }
    if (confirm) {
        // 今の一覧の並びで、選んだ画像（取り直しで消えた画像は除く）。
        val chosen = media.filter { selected[keyOf(it)] == true }
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (progress == null) confirm = false },
            title = { Text(ftutterSelectSaveQuestion(chosen.size)) },
            text = {
                progress?.let { (done, total) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp))
                        Text("保存中... $done/$total")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = progress == null, onClick = {
                    val urls = chosen.mapNotNull(::resolveCompatViewerMediaUrl).distinct()
                    tools.withDestination { location ->
                    // A second press before the next frame, or one more while the folder was asked for.
                    if (progress != null) return@withDestination
                    progress = 0 to urls.size
                    // The marks go however the save ends, also when it was cancelled before it started.
                    saveJob = (saveCoroutineScope ?: compositionLastingWork).asScope.launchAlwaysCleaning(cleanUp = { job ->
                        progress = null
                        confirm = false
                        if (saveJob === job) saveJob = null
                    }) {
                        try {
                            val result = tools.saveMany(urls, location) { done -> progress = done to urls.size }
                            // What was not saved (refused, or not reached) stays selected for another try.
                            selected.clear()
                            result.unsaved.forEach { selected[it] = true }
                            if (result.unsaved.isEmpty()) selecting = false
                            val text = ftutterBatchSaveMessage(result)
                            if (screenPresent[0]) message = text else onSaveNotice(text)
                        } catch (cancelled: CancellationException) {
                            val text = "保存を中止しました（中止までに保存したファイルは残ります）"
                            if (screenPresent[0]) message = text else onSaveNotice(text)
                            throw cancelled
                        }
                    }
                    }
                }, modifier = Modifier.testTag("ftutter-gallery-save-ok")) { Text("OK") }
            },
            dismissButton = {
                if (progress != null) TextButton(onClick = { saveJob?.cancel() }, modifier = Modifier.testTag("ftutter-gallery-save-cancel")) { Text("中止") }
                else TextButton(onClick = { confirm = false }) { Text("キャンセル") }
            }
        ) }
    }
}

/**
 * ビューア（原作 GalleryGati）：上のバーは無い。左右でめくり、縦のスワイプ（画面の4割か速い払い）で閉じる。拡大中はめくり・
 * 閉じを止める。下に、サムネイル帯（既定ON・高さ80、今の画像に枠、番号カード付き）と、［保存先］［保存］［帯の表示］
 * ［レス表示］［画像検索］［メニュー（ブラウザで開く）］。
 */
@Composable
internal fun FtutterViewerScreen(
    media: List<ClassicPostSnapshot>,
    initialIndex: Int,
    settings: FtutterMediaSettings,
    privacyAlpha: Float,
    tools: FtutterMediaSaveTools,
    posts: List<Post>,
    /** The posts the thread hides: the conversation covers them, as the thread's own popup does. */
    hiddenPosts: FtutterHiddenIds,
    design: FtutterDesignSettings,
    conversationOf: suspend (postNo: String) -> List<Pair<String, Int>>,
    onToggleStrip: () -> Unit,
    onSearch: (imageUrl: String) -> Unit,
    onOpenBrowser: (url: String) -> Unit,
    onBackToPost: (postNo: String) -> Unit,
    onClose: () -> Unit,
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    onSaveNotice: (String) -> Unit,
    searchEngines: List<FtutterViewerSearchEngine> = emptyList(),
    onSaveSearchEngines: (engines: List<FtutterViewerSearchEngine>, onSaved: () -> Unit) -> Unit = { _, _ -> },
    onSearchWith: (imageUrl: String, engine: FtutterViewerSearchEngine) -> Unit = { _, _ -> },
    onNotice: (String) -> Unit = {}
) {
    val colors = LocalFtutterColors.current
    val scope = rememberCoroutineScope()
    var destinationDialog by remember { mutableStateOf(false) }
    // The picture the search dialog was opened for: it searches that one whatever is on the page when a place is chosen.
    var searchFor by remember { mutableStateOf<FtutterPictureId?>(null) }
    val keys = remember(media) { toshiakiUniqueMediaKeys(media) }
    val pager = rememberPagerState(initialPage = initialIndex.coerceIn(0, (media.size - 1).coerceAtLeast(0))) { media.size }
    var zoomed by remember { mutableStateOf(false) }
    var openedConversation by remember { mutableStateOf<Pair<FtutterPictureId, List<Pair<String, Int>>>?>(null) }
    val conversationOpening = remember { com.valoser.futacha.shared.ui.board.boards.LatestOnlyLoad() }
    val stripState = rememberLazyListState()
    BackHandler(enabled = true, onBack = onClose)
    // M59：全幅のレスの間は、戻るでレスだけを閉じる。
    // 帯は今の画像を中央へ追う。
    LaunchedEffect(pager.currentPage, settings.showStrip) {
        if (settings.showStrip && media.isNotEmpty()) stripState.animateScrollToItem((pager.currentPage - 2).coerceAtLeast(0))
    }
    val current = media.getOrNull(pager.currentPage)
    val currentUrl = current?.let(::resolveCompatViewerMediaUrl)
    val currentPicture = current?.ftutterPictureId()
    val latestPicture by rememberUpdatedState(currentPicture)
    // A conversation is of the picture it was asked on: turning the page drops one still being worked out, and the one shown.
    LaunchedEffect(currentPicture) {
        conversationOpening.cancel()
        if (openedConversation?.first != currentPicture) openedConversation = null
    }
    val conversation = openedConversation?.takeIf { it.first == currentPicture }?.second
    BackHandler(enabled = conversation != null) { openedConversation = null }
    // The dialog goes with its picture: NG that came late took it out of the viewer.
    val searchUrl = searchFor?.takeIf { target -> media.any { it.ftutterPictureId() == target } }?.url
    LaunchedEffect(searchFor, searchUrl) { if (searchUrl == null) searchFor = null }
    var loop by remember(currentUrl) { mutableStateOf(settings.videoLoop) }
    val isVideo = currentUrl?.let(::isCompatVideoMediaUrl) == true
    // 画像をタップすると下のバーを隠す・出す（このアプリの追加。原作はタップに何も割り当てていない）。動画のページでは
    // 動画の操作と重ならないよう、バーはいつも出す。
    var barsHidden by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf(FtutterViewerSound()) }
    var soundOpen by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).testTag("ftutter-viewer")) {
        // A13: read when the swipe ends, so a new height or callback never needs a restart of the detector.
        val heightPx by rememberUpdatedState(constraints.maxHeight.toFloat())
        val latestClose by rememberUpdatedState(onClose)
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.weight(1f).fillMaxWidth().statusBarsPadding()
                    .pointerInput(zoomed) {
                        if (zoomed) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            var dx = 0f
                            var dy = 0f
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                if (event.changes.size > 1) return@awaitEachGesture
                                if (!change.pressed) {
                                    if (ftutterViewerShouldClose(dy, dx, heightPx, change.uptimeMillis - down.uptimeMillis)) latestClose()
                                    return@awaitEachGesture
                                }
                                dx += change.positionChange().x
                                dy += change.positionChange().y
                            }
                        }
                    }
            ) {
                // Pager's item provider can still enumerate the previous count while
                // a smaller media list/key lambda is being applied (late NG results).
                // Existing media retain their stable String key (and their page);
                // obsolete slots get a saveable Int key and empty content below.
                // A2 (owner 2026-12-09: standard parts): the pager is the only page turner; a slow drag released past a
                // quarter of the page turns it, as before, and the image no longer turns it a second time (that bounced).
                HorizontalPager(
                    state = pager,
                    key = { page -> keys.getOrNull(page) ?: page },
                    userScrollEnabled = !zoomed,
                    flingBehavior = PagerDefaults.flingBehavior(state = pager, snapPositionalThreshold = FTUTTER_VIEWER_PAGE_TURN_FRACTION),
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    val post = media.getOrNull(page)
                    val url = post?.let(::resolveCompatViewerMediaUrl)
                    // Static images keep the legacy alpha. Native video uses a veil above its
                    // surface instead, so opacity is effective without dimming the outer toolbar.
                    Box(Modifier.fillMaxSize().then(
                        if (url != null && isCompatVideoMediaUrl(url)) Modifier else Modifier.alpha(privacyAlpha)
                    )) {
                        if (url != null && isCompatVideoMediaUrl(url)) {
                            // 自動再生・ループは原作の設定から端末の再生部品へ渡す。
                            androidx.compose.runtime.CompositionLocalProvider(
                                com.valoser.futacha.shared.ui.board.LocalVideoPlaybackOptions provides
                                    com.valoser.futacha.shared.ui.board.VideoPlaybackOptions(settings.videoAutoPlay, loop),
                                com.valoser.futacha.shared.ui.board.LocalVideoPageSwipe provides { forward ->
                                    val target = pager.currentPage + if (forward) 1 else -1
                                    if (target in media.indices && !pager.isScrollInProgress) {
                                        scope.launch { pager.animateScrollToPage(target) }
                                    }
                                }
                            ) {
                                FtutterViewerVideoPage(videoUrl = url, isActive = page == pager.currentPage,
                                    privacyAlpha = privacyAlpha, sound = sound, onOpenBrowser = onOpenBrowser)
                            }
                        } else {
                            ToshiakiViewerImagePage(
                                post = post,
                                mediaUrl = url,
                                reloadSuffix = "",
                                isCurrentPage = page == pager.currentPage,
                                resetKey = if (page == pager.currentPage) pager.currentPage else -1,
                                privacyEnabled = false,
                                privacyAlpha = 0f,
                                onZoomedChanged = { if (page == pager.currentPage) zoomed = it },
                                onDimensionsKnown = { _, _ -> },
                                // 原作は画像のタップに何も割り当てていない。ここではバーを隠す・出す（全画面表示）。
                                onClick = { barsHidden = !barsHidden },
                                onLongClick = {}
                            )
                        }
                    }
                }
            }
            if (ftutterViewerShowsBars(barsHidden, isVideo)) Column(Modifier.fillMaxWidth().background(colors.toolBar).navigationBarsPadding()) {
                if (isVideo && soundOpen) FtutterViewerSoundRow(sound) { sound = it }
                if (settings.showStrip) {
                    // M61：原作の帯は少ない時は中央に寄る。
                    LazyRow(state = stripState,
                        horizontalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterHorizontally),
                        modifier = Modifier.fillMaxWidth().height(settings.stripSize.dp).testTag("ftutter-viewer-strip")) {
                        itemsIndexed(media, key = { i, _ -> i }) { index, post ->
                            val selected = index == pager.currentPage
                            Box(
                                Modifier.size(settings.stripSize.dp).padding(1.dp)
                                    .then(if (selected) Modifier.border(1.5.dp, colors.highlight).background(colors.highlight.copy(alpha = 0.3f)) else Modifier)
                                    .clickable { scope.launch { pager.scrollToPage(index) } }
                            ) {
                                FtutterMediaCell(post, privacyAlpha, Modifier.fillMaxSize(), thumbnailPixels = settings.thumbnailPixels, useOriginal = !settings.reduceThumbnail, apuAutoLoad = settings.apuAutoLoad)
                                FtutterIndexCard(post.position, Modifier.align(Alignment.TopStart)) { onBackToPost(post.postNo) }
                            }
                        }
                    }
                }
                ScrollableToolbarRow(itemCount = if (isVideo) 8 else 6, minItemWidth = 48.dp, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    // M57・M58：原作はフォルダの印と、下線の付いた保存先の名前。どちらも「保存先選択」を開く。
                    IconButton(onClick = { destinationDialog = true }, modifier = Modifier.testTag("ftutter-save-destination")) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = "保存先", tint = colors.onToolBar)
                    }
                    Box(Modifier.weight(1f).clickable { destinationDialog = true }.padding(horizontal = 4.dp).testTag("ftutter-save-destination-label"),
                        contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(tools.destinationLabel, color = colors.onToolBar, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            HorizontalDivider(color = colors.outline, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    IconButton(onClick = { currentUrl?.let(tools.saveOne) }, enabled = !tools.isSaving, modifier = Modifier.testTag("ftutter-viewer-save")) {
                        Icon(Icons.Rounded.Download, contentDescription = "保存", tint = colors.onToolBar)
                    }
                    IconButton(onClick = onToggleStrip, modifier = Modifier.testTag("ftutter-viewer-strip-toggle")) {
                        FtutterToggleIcon(Icons.Rounded.Tab, contentDescription = "サムネイルの帯", active = settings.showStrip)
                    }
                    IconButton(onClick = {
                        current?.ftutterPictureId()?.let { asked ->
                            conversationOpening.start(scope, load = { conversationOf(asked.postNo).ifEmpty { listOf(asked.postNo to 0) } }) { found ->
                                if (asked == latestPicture) openedConversation = asked to found
                            }
                        }
                    }, modifier = Modifier.testTag("ftutter-viewer-res")) {
                        Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = "レスを表示", tint = colors.onToolBar)
                    }
                    IconButton(onClick = { if (currentUrl != null) searchFor = currentPicture }, modifier = Modifier.testTag("ftutter-viewer-search")) {
                        Icon(Icons.Rounded.Search, contentDescription = "画像検索", tint = colors.onToolBar)
                    }
                    if (isVideo) IconButton(onClick = { loop = !loop }, modifier = Modifier.testTag("ftutter-viewer-loop")) {
                        FtutterToggleIcon(Icons.Rounded.Repeat, contentDescription = "ループ再生", active = loop)
                    }
                    if (isVideo) IconButton(onClick = { soundOpen = !soundOpen }, modifier = Modifier.testTag("ftutter-viewer-sound-toggle")) {
                        FtutterToggleIcon(ftutterSoundIcon(sound), contentDescription = "音量", active = soundOpen)
                    }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.testTag("ftutter-viewer-menu")) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "メニュー", tint = colors.onToolBar)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("ブラウザで開く") }, onClick = { menu = false; currentUrl?.let(onOpenBrowser) })
                            val copy = tools.copyImage
                            if (copy != null && !isVideo && com.valoser.futacha.shared.ui.image.isImageCopyTarget(currentUrl)) {
                                DropdownMenuItem(text = { Text("画像をコピー") }, onClick = { menu = false; currentUrl?.let(copy) },
                                    modifier = Modifier.testTag("ftutter-viewer-copy-image"))
                            }
                        }
                    }
                }
            }
        }
    }
    if (destinationDialog) FtutterSaveDestinationDialog(tools.destinationLabel, onAdd = tools.chooseDestination) { destinationDialog = false }
    searchUrl?.let { url ->
        FtutterViewerSearchDialog(
            engines = searchEngines,
            onGoogle = { onOpenBrowser(ftutterGoogleImageSearchUrl(url)) },
            onEngine = { onSearchWith(url, it) },
            onSaveEngines = onSaveSearchEngines,
            onSharedSearch = { onSearch(url) },
            onNotice = onNotice,
            onDismiss = { searchFor = null }
        )
    }
    // レス表示（原作 e153）：今の画像のレスを含む会話を出す。中の画像をタップすると、ビューアがその画像へ移る。
    conversation?.let { items ->
        FtutterViewerConversationPopup(items, posts, hiddenPosts, design, media, privacyAlpha, settings.apuAutoLoad, onDismiss = { openedConversation = null }) { target ->
            openedConversation = null
            scope.launch { pager.scrollToPage(target) }
        }
    }
}

/**
 * M59：原作のレスは画面の上に全幅で出し、後ろを暗くする（外を押すと閉じる）。中の画像を押すとビューアがその画像へ移る。
 */
@Composable
private fun FtutterViewerConversationPopup(
    items: List<Pair<String, Int>>,
    posts: List<Post>,
    hiddenPosts: FtutterHiddenIds,
    design: FtutterDesignSettings,
    media: List<ClassicPostSnapshot>,
    privacyAlpha: Float,
    apuAutoLoad: Int,
    onDismiss: () -> Unit,
    onImage: (index: Int) -> Unit
) {
    val colors = LocalFtutterColors.current
    // A hidden post is a covered row until it is pressed, one at a time, as in the thread's popups.
    var revealed by remember(items) { mutableStateOf(emptySet<String>()) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable(onClick = onDismiss).testTag("ftutter-viewer-res-scrim")) {
        LazyColumn(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(max = 560.dp).background(colors.popUp)
                .border(1.dp, colors.highlight).clickable(enabled = false) {}.testTag("ftutter-viewer-conversation")
        ) {
            itemsIndexed(items) { _, (postNo, depth) ->
                val position = posts.indexOfFirst { it.id == postNo }
                val post = posts.getOrNull(position) ?: return@itemsIndexed
                if (postNo in hiddenPosts && postNo !in revealed) {
                    FtutterHiddenRowView(position, depth, design, isNg = postNo !in hiddenPosts.deleted, shownNumber = post.displayNumber ?: position) {
                        revealed = revealed + postNo
                    }
                    return@itemsIndexed
                }
                Column(Modifier.fillMaxWidth().padding(start = (8 + ftutterIndentDp(depth)).dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
                    Text("$position  No.${post.id}", color = colors.headerText, fontSize = 13.sp)
                    val plain = remember(post.messageHtml) { messageHtmlToPlainText(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN)) }
                    Text(plain, color = colors.text, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                    val target = media.indexOfFirst { it.postNo == postNo }
                    if (target >= 0) {
                        Box(Modifier.padding(top = 6.dp).fillMaxWidth().aspectRatio(ftutterGalleryImageRatio(media[target]).coerceIn(0.5f, 2f))
                            .clickable { onImage(target) }.testTag("ftutter-viewer-conversation-image")) {
                            FtutterMediaCell(media[target], privacyAlpha, Modifier.fillMaxSize(), useOriginal = true, apuAutoLoad = apuAutoLoad)
                        }
                    }
                }
                HorizontalDivider(color = colors.outline)
            }
        }
    }
}

/** 保存先の名前（ボタンに出す）：選んだフォルダの最後の名前。未設定は既定の場所。 */
internal fun ftutterDestinationLabel(location: SaveLocation?): String = when (location) {
    null -> "既定の保存先"
    is SaveLocation.Path -> location.path.trimEnd('/').substringAfterLast('/').ifBlank { location.path }
    is SaveLocation.TreeUri -> location.uri.substringAfterLast("%3A").substringAfterLast("%2F").ifBlank { "選択したフォルダ" }
    is SaveLocation.Bookmark -> "選択したフォルダ"
}

/** ビューアの下のバーを出すか：タップで隠した間は出さない。動画のページはいつも出す。 */
internal fun ftutterViewerShowsBars(hiddenByTap: Boolean, isVideo: Boolean): Boolean = !hiddenByTap || isVideo

/** A slow drag released past this much of the page turns it (the hand-made swipe's quarter, kept). */
internal const val FTUTTER_VIEWER_PAGE_TURN_FRACTION = 0.25f
