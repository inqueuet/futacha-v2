package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.privacy.privacyWindowFilter

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.media.prompt.GenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptInfoAction
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.MediaType
@Composable
internal fun ThreadMediaPreviewBottomActions(
    metadata: GenerationMetadata?,
    onShowPost: (() -> Unit)?,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
    onCopyImage: (() -> Unit)? = null
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PromptInfoAction(metadata, Modifier.align(Alignment.CenterVertically))
        FlowRow(
            modifier = Modifier.align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            onShowPost?.let { show ->
                TextButton(
                    onClick = show,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                ) { Text("レスに戻る") }
            }
            TextButton(
                onClick = onOpenBrowser,
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
            ) { Text("ブラウザで開く") }
            onCopyImage?.let { copy -> TextButton(onClick = copy,
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text("画像をコピー") } }
        }
    }
}

@Composable
internal fun ThreadMediaPreviewDialog(
    state: ThreadMediaPreviewDialogState,
    entries: List<MediaPreviewEntry>,
    onDismiss: () -> Unit,
    onNavigateNext: () -> Unit,
    onNavigatePrevious: () -> Unit,
    onSave: ((MediaPreviewEntry) -> Unit)?,
    onImageSearch: ((MediaPreviewEntry) -> Unit)? = null,
    onShowPost: ((MediaPreviewEntry) -> Unit)? = null,
    onCopyImage: ((MediaPreviewEntry) -> Unit)? = null
) {
    // One Dialog hosts every attachment in a HorizontalPager, as in the other modes (owner report 2026-12-09). The copy in
    // progress and its notice live above this dialog, so turning to a video does not stop them (re-audit M26).
    ThreadMediaPreviewPager(
        pageCount = entries.size,
        currentIndex = state.currentIndex,
        onDismiss = onDismiss,
        onNavigateNext = onNavigateNext,
        onNavigatePrevious = onNavigatePrevious
    ) { page, isSettled, previewSize, turn ->
        val entry = entries.getOrNull(page.index) ?: return@ThreadMediaPreviewPager
        val isSaveEnabled = isThreadMediaPreviewSaveEnabled(entry, state.isSaveInProgress)
        when (entry.mediaType) {
            MediaType.Image -> {
                val displayTitle by rememberMediaPreviewDisplayTitle(entry)
                ImagePreviewPage(
                    entry = entry,
                    displayTitle = displayTitle,
                    currentIndex = page.index,
                    totalCount = entries.size,
                    page = page,
                    previewSize = previewSize,
                    onDismiss = onDismiss,
                    onSave = onSave?.let { save -> { save(entry) } },
                    onShowPost = onShowPost?.let { show -> { show(entry) } },
                    onImageSearch = onImageSearch?.let { search -> { search(entry) } },
                    isSaveEnabled = isSaveEnabled,
                    isSaveInProgress = state.isSaveInProgress,
                    copyImage = onCopyImage
                        ?.takeIf { com.valoser.futacha.shared.ui.image.isImageCopyTarget(entry.url) }
                        ?.let { copy -> { copy(entry) } }
                )
            }

            MediaType.Video -> VideoPreviewPage(
                entry = entry,
                isActive = isSettled,
                page = page,
                previewSize = previewSize,
                turn = turn,
                onDismiss = onDismiss,
                onSave = onSave?.let { save -> { save(entry) } },
                onShowPost = onShowPost?.let { show -> { show(entry) } },
                isSaveEnabled = isSaveEnabled,
                isSaveInProgress = state.isSaveInProgress
            )
        }
    }
}

@Composable
private fun rememberMediaPreviewDisplayTitle(entry: MediaPreviewEntry) =
    produceState(
        initialValue = entry.title,
        key1 = entry.url,
        key2 = entry.postId,
        key3 = entry.messageHtml
    ) {
        value = withContext(AppDispatchers.parsing) {
            resolveMediaPreviewDisplayTitle(entry)
        }
    }

/** What one page tells the pager. Its content sets these; the pager reads the shown page's. */
@androidx.compose.runtime.Stable
internal class ThreadMediaPreviewPage(val index: Int) {
    /** A pinch-zoomed image pans instead of paging, and its edge taps are off. */
    var isZoomed by mutableStateOf(false)

    /** A swipe starting this close to the bottom (the buttons, the seekbar, the volume slider) neither pages nor closes. */
    var swipeBottomPadding by mutableStateOf(0.dp)

    /** The invisible edge taps. Off over a video: a 72dp strip must never cover the native player's controls. */
    var isEdgeTapEnabled by mutableStateOf(true)
}

/**
 * ふたちゃ's viewer: one Dialog with a HorizontalPager over the attachments (owner report 2026-12-09: the old hand-made
 * page turner dropped a swipe over a playing video). The pages wrap round, as the index always did: the pager has
 * [THREAD_MEDIA_PREVIEW_WRAP_LAPS] laps of the attachments and starts in the middle one. A settled page reports the turn
 * through [onNavigateNext]/[onNavigatePrevious]; a [currentIndex] changed from outside moves the pager without a report.
 */
@Composable
internal fun ThreadMediaPreviewPager(
    pageCount: Int,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onNavigateNext: () -> Unit,
    onNavigatePrevious: () -> Unit,
    modifier: Modifier = Modifier,
    pageContent: @Composable BoxScope.(
        page: ThreadMediaPreviewPage,
        isSettled: Boolean,
        previewSize: IntSize,
        turn: (direction: Int) -> Unit
    ) -> Unit
) {
    val windowSize = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    var previewSize by remember(windowSize) { mutableStateOf(windowSize) }
    val swipeThresholdPx = rememberSwipeNavigationThresholdPx()
    val swipeDownToClose = isFutachaPreviewSwipeDownCloseEnabled(
        LocalFutachaSharedFeatures.current?.value(
            "control", "controlViewerSwipeClose", "下にスワイプして閉じる", "縦にスワイプして閉じる"
        )
    )
    val latestNext by rememberUpdatedState(onNavigateNext)
    val latestPrevious by rememberUpdatedState(onNavigatePrevious)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val canNavigate = pageCount > 1

    FutachaAppLockAwareWindow { Dialog(
        onDismissRequest = {
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) { key(pageCount) {
        val pagerState = rememberPagerState(
            initialPage = threadMediaPreviewInitialPage(currentIndex, pageCount)
        ) { threadMediaPreviewVirtualPageCount(pageCount) }
        val scope = rememberCoroutineScope()
        val pages = remember { mutableStateMapOf<Int, ThreadMediaPreviewPage>() }
        val startGuard = remember { ThreadMediaPreviewSwipeStartGuard() }
        val lastSettled = remember { intArrayOf(pagerState.settledPage) }
        LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.settledPage }.collect { settled ->
                val delta = settled - lastSettled[0]
                lastSettled[0] = settled
                repeat(abs(delta)) { if (delta > 0) latestNext() else latestPrevious() }
            }
        }
        LaunchedEffect(pagerState, currentIndex) {
            if (canNavigate && threadMediaPreviewIndexOfPage(pagerState.currentPage, pageCount) != currentIndex &&
                !pagerState.isScrollInProgress
            ) {
                val target = threadMediaPreviewPageNearest(pagerState.currentPage, currentIndex, pageCount)
                lastSettled[0] = target
                pagerState.scrollToPage(target)
            }
        }
        val turn: (Int) -> Unit = { direction ->
            if (canNavigate && !pagerState.isScrollInProgress) {
                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + direction) }
            }
        }
        val shownPage = pages[pagerState.currentPage]
        var closeOffset by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        var closeSettle by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        val closeFlingPx = with(LocalDensity.current) { THREAD_MEDIA_PREVIEW_CLOSE_FLING_DP.dp.toPx() }
        val closeDragState = androidx.compose.foundation.gestures.rememberDraggableState { delta ->
            if (!startGuard.blocked) closeOffset = (closeOffset + delta).coerceAtLeast(0f)
        }
        // Read only while drawing: the close drag changes it every frame, and read while composing it composed the viewer.
        fun closeFraction() = if (previewSize.height > 0) (closeOffset / previewSize.height).coerceIn(0f, 1f) else 0f
        Box(
            modifier = Modifier
                .fillMaxSize()
                .privacyWindowFilter()
                .drawBehind { drawRect(Color.Black.copy(alpha = 1f - closeFraction() * 0.8f)) }
                .onSizeChanged { previewSize = it }
                .semantics {
                    if (canNavigate) {
                        customActions = listOf(
                            CustomAccessibilityAction("前の添付へ移動") { turn(-1); true },
                            CustomAccessibilityAction("次の添付へ移動") { turn(1); true }
                        )
                    }
                }
                .pointerInput(pagerState) {
                    awaitEachGesture {
                        // Before the pager and the pages see it: a touch starting in the shown page's bottom controls
                        // area must not page (the guard eats the pager's scroll) nor close.
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                        )
                        val bottomPaddingPx = pages[pagerState.currentPage]?.swipeBottomPadding?.toPx() ?: 0f
                        startGuard.blocked = !isSwipeNavigationStartWithinBounds(
                            position = down.position,
                            containerSize = size,
                            startPaddingPx = 0f,
                            topPaddingPx = 0f,
                            endPaddingPx = 0f,
                            bottomPaddingPx = bottomPaddingPx
                        )
                    }
                }
                // Swipe down to close (owner 2026-12-09: standard components): a vertical draggable, so the page follows
                // the finger and fades, then closes past 56dp or on a downward flick, or slides back. The pager, a
                // seekbar, a slider or a zoomed image keeps a drag it took first.
                .draggable(
                    state = closeDragState,
                    orientation = androidx.compose.foundation.gestures.Orientation.Vertical,
                    enabled = swipeDownToClose,
                    onDragStarted = { closeSettle?.cancel() },
                    onDragStopped = { velocity ->
                        if (!startGuard.blocked && isThreadMediaPreviewCloseRelease(closeOffset, velocity, swipeThresholdPx, closeFlingPx)) {
                            latestDismiss()
                        } else {
                            closeSettle = scope.launch {
                                androidx.compose.animation.core.animate(closeOffset, 0f) { value, _ -> closeOffset = value }
                            }
                        }
                    }
                )
                .then(modifier)
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = closeOffset
                        alpha = 1f - closeFraction() * 0.5f
                    }
                    .nestedScroll(startGuard),
                userScrollEnabled = canNavigate && shownPage?.isZoomed != true,
                // The pager's own fling (owner 2026-12-09: standard components): a quick flick turns the page, and a slow
                // drag turns it once past half the page, as in the other modes.
                flingBehavior = PagerDefaults.flingBehavior(state = pagerState),
                key = { it }
            ) { virtualPage ->
                val index = threadMediaPreviewIndexOfPage(virtualPage, pageCount)
                val page = remember(index) { ThreadMediaPreviewPage(index) }
                DisposableEffect(virtualPage, page) {
                    pages[virtualPage] = page
                    onDispose { if (pages[virtualPage] === page) pages.remove(virtualPage) }
                }
                val settledPage = pagerState.settledPage
                // Derived: the pager's layout changes every frame of a swipe, and read here it composed every page again.
                val shownByLayout by remember(pagerState, virtualPage) {
                    androidx.compose.runtime.derivedStateOf { pagerState.layoutInfo.visiblePagesInfo.any { it.index == virtualPage } }
                }
                val isVisible = virtualPage == settledPage || shownByLayout
                Box(
                    Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .testTag(
                            when {
                                virtualPage == settledPage -> "futacha-media-preview-page"
                                isVisible && virtualPage > settledPage -> "futacha-media-preview-next-page"
                                isVisible -> "futacha-media-preview-previous-page"
                                else -> "futacha-media-preview-offscreen-page"
                            }
                        )
                ) {
                    pageContent(page, virtualPage == settledPage, previewSize, turn)
                    if (canNavigate && virtualPage == settledPage && page.isEdgeTapEnabled && !page.isZoomed) {
                        ThreadMediaPreviewNavigationOverlay(
                            navigationKey = "preview-$virtualPage",
                            onNavigateNext = { turn(1) },
                            onNavigatePrevious = { turn(-1) },
                            paddingValues = PaddingValues(
                                start = 8.dp,
                                top = 72.dp,
                                end = 8.dp,
                                bottom = page.swipeBottomPadding
                            )
                        )
                    }
                }
            }
        }
    } } }
}

/**
 * Eats the pager's drag, and its fling, when the touch started in the bottom controls area (the buttons, the seekbar,
 * the volume slider). Any other touch pages with the pager's own fling.
 */
private class ThreadMediaPreviewSwipeStartGuard : NestedScrollConnection {
    var blocked = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (blocked && source == NestedScrollSource.UserInput) available else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity = if (blocked) available else Velocity.Zero
}

/** A downward flick this fast (dp per second) closes the viewer even before 56dp. */
internal const val THREAD_MEDIA_PREVIEW_CLOSE_FLING_DP = 1_000f

/** Swipe down to close: released past [thresholdPx] down, or flicked down at [flingPx] per second. */
internal fun isThreadMediaPreviewCloseRelease(offsetPx: Float, velocityY: Float, thresholdPx: Float, flingPx: Float): Boolean =
    offsetPx >= thresholdPx || (offsetPx > 0f && velocityY >= flingPx)

/** Laps of the attachments in the pager, so a swipe past the last one shows the first (the index always wrapped). */
internal const val THREAD_MEDIA_PREVIEW_WRAP_LAPS = 1000

internal fun threadMediaPreviewVirtualPageCount(pageCount: Int): Int =
    if (pageCount > 1) pageCount * THREAD_MEDIA_PREVIEW_WRAP_LAPS else pageCount.coerceAtLeast(0)

internal fun threadMediaPreviewInitialPage(currentIndex: Int, pageCount: Int): Int =
    if (pageCount > 1) {
        (THREAD_MEDIA_PREVIEW_WRAP_LAPS / 2) * pageCount + currentIndex.coerceIn(0, pageCount - 1)
    } else {
        0
    }

internal fun threadMediaPreviewIndexOfPage(virtualPage: Int, pageCount: Int): Int =
    if (pageCount > 0) virtualPage.mod(pageCount) else 0

/** The pager page nearest [fromPage] that shows attachment [index]. */
internal fun threadMediaPreviewPageNearest(fromPage: Int, index: Int, pageCount: Int): Int {
    if (pageCount <= 1) return 0
    val lapStart = fromPage - fromPage.mod(pageCount)
    val last = threadMediaPreviewVirtualPageCount(pageCount) - 1
    return listOf(lapStart + index - pageCount, lapStart + index, lapStart + index + pageCount)
        .filter { it in 0..last }
        .minBy { abs(it - fromPage) }
}

internal fun isThreadMediaPreviewSaveEnabled(entry: MediaPreviewEntry, isSaveInProgress: Boolean): Boolean =
    com.valoser.futacha.shared.service.isSupportedMediaSaveSource(entry.url) && !isSaveInProgress

@Composable
private fun BoxScope.ThreadMediaPreviewNavigationOverlay(
    navigationKey: String,
    onNavigateNext: () -> Unit,
    onNavigatePrevious: () -> Unit,
    paddingValues: PaddingValues
) {
    // Invisible edge tap zones (the arrows were removed at the user's request; TalkBack uses the custom actions).
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(paddingValues),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ThreadMediaPreviewNavigationZone("$navigationKey-prev", onNavigatePrevious, "futacha-media-preview-edge-previous")
        Spacer(modifier = Modifier.weight(1f))
        ThreadMediaPreviewNavigationZone("$navigationKey-next", onNavigateNext, "futacha-media-preview-edge-next")
    }
}

@Composable
private fun ThreadMediaPreviewNavigationZone(
    navigationKey: String,
    onNavigate: () -> Unit,
    tag: String
) {
    val latestNavigate by rememberUpdatedState(onNavigate)
    Box(
        modifier = Modifier
            .width(72.dp)
            .fillMaxHeight()
            .testTag(tag)
            .pointerInput(navigationKey) {
                detectTapGestures(onTap = { latestNavigate() })
            }
    )
}

/** A video page that is not the settled one: its thumbnail fitted on black, and no player. */
@Composable
internal fun ThreadMediaPreviewPoster(entry: MediaPreviewEntry) {
    val url = entry.previewUrl?.takeIf { it.isNotBlank() }
        ?: entry.url.takeIf { entry.mediaType == MediaType.Image }
        ?: return
    coil3.compose.AsyncImage(
        model = url,
        contentDescription = null,
        imageLoader = com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader.current,
        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun rememberSwipeNavigationThresholdPx(): Float {
    val density = LocalDensity.current
    return remember(density) {
        density.run { 56.dp.toPx() }
    }
}

@Composable
internal fun ThreadMediaPreviewHeader(
    title: String,
    currentIndex: Int,
    totalCount: Int,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color.Black.copy(alpha = 0.6f),
        shape = MaterialTheme.shapes.small,
        tonalElevation = 6.dp,
        modifier = modifier
            .padding(top = 72.dp, start = 16.dp, end = 16.dp)
            .fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${currentIndex + 1}/${totalCount}",
                color = Color.White,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
internal fun ThreadMediaPreviewCloseButton(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onDismiss,
        modifier = modifier.size(40.dp),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Black.copy(alpha = 0.7f),
            contentColor = Color.White
        )
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "プレビューを閉じる"
        )
    }
}
