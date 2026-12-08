package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.privacy.privacyWindowFilter

import androidx.compose.foundation.background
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.media.prompt.GenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptInfoAction
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow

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
    onDismiss: () -> Unit,
    onNavigateNext: () -> Unit,
    onNavigatePrevious: () -> Unit,
    onSave: (MediaPreviewEntry) -> Unit,
    onImageSearch: ((MediaPreviewEntry) -> Unit)? = null,
    onShowPost: ((MediaPreviewEntry) -> Unit)? = null,
    onCopyImage: ((MediaPreviewEntry) -> Unit)? = null
) {
    val trackedDismiss = {
        onDismiss()
    }
    val trackedNext = {
        onNavigateNext()
    }
    val trackedPrevious = {
        onNavigatePrevious()
    }
    // Remembered here, above the image and video dialogs, so turning to a video keeps a copy in progress and its notice
    // (re-audit M26: the image dialog left, and the copy stopped without a word).
    val copyImage: (() -> Unit)? = onCopyImage
        ?.takeIf { com.valoser.futacha.shared.ui.image.isImageCopyTarget(state.entry.url) }
        ?.let { copy -> { copy(state.entry) } }
    when (state.entry.mediaType) {
        MediaType.Image -> {
            val displayTitle by rememberMediaPreviewDisplayTitle(state.entry)
            ImagePreviewDialog(
                entry = state.entry,
                displayTitle = displayTitle,
                currentIndex = state.currentIndex,
                totalCount = state.totalCount,
                onDismiss = trackedDismiss,
                onNavigateNext = trackedNext,
                onNavigatePrevious = trackedPrevious,
                onSave = { onSave(state.entry) },
                onShowPost = onShowPost?.let { show -> { show(state.entry) } },
                onImageSearch = onImageSearch?.let { search -> { search(state.entry) } },
                isSaveEnabled = state.isSaveEnabled,
                isSaveInProgress = state.isSaveInProgress,
                copyImage = copyImage,
                previousEntry = state.previousEntry,
                nextEntry = state.nextEntry
            )
        }

        MediaType.Video -> VideoPreviewDialog(
            entry = state.entry,
            currentIndex = state.currentIndex,
            totalCount = state.totalCount,
            onDismiss = trackedDismiss,
            onNavigateNext = trackedNext,
            onNavigatePrevious = trackedPrevious,
            onSave = { onSave(state.entry) },
                onShowPost = onShowPost?.let { show -> { show(state.entry) } },
            isSaveEnabled = state.isSaveEnabled,
            isSaveInProgress = state.isSaveInProgress,
            previousEntry = state.previousEntry,
            nextEntry = state.nextEntry
        )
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

@Composable
internal fun ThreadMediaPreviewDialogFrame(
    navigationKey: String,
    onDismiss: () -> Unit,
    onNavigateNext: () -> Unit,
    onNavigatePrevious: () -> Unit,
    modifier: Modifier = Modifier,
    isSwipeNavigationEnabled: Boolean = true,
    isTapNavigationEnabled: Boolean = true,
    isEdgeTapNavigationEnabled: Boolean = true,
    isNavigationOverlayVisible: Boolean = true,
    navigationOverlayPadding: PaddingValues = PaddingValues(horizontal = 8.dp),
    swipeNavigationPadding: PaddingValues = PaddingValues(),
    /** False when there is only one attachment: a swipe springs back instead of turning the page. */
    canNavigate: Boolean = true,
    /** What slides in from the left/right while the page follows the finger (as in としあき(仮)'s viewer). */
    previousPreview: (@Composable () -> Unit)? = null,
    nextPreview: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.(IntSize) -> Unit
) {
    val windowSize = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    var previewSize by remember(windowSize) { mutableStateOf(windowSize) }
    val swipeThresholdPx = rememberSwipeNavigationThresholdPx()
    val swipeDownToClose = isFutachaPreviewSwipeDownCloseEnabled(
        LocalFutachaSharedFeatures.current?.value(
            "control", "controlViewerSwipeClose", "下にスワイプして閉じる", "縦にスワイプして閉じる"
        )
    )
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val swipeStartPaddingPx = remember(density, layoutDirection, swipeNavigationPadding) {
        with(density) { swipeNavigationPadding.calculateLeftPadding(layoutDirection).toPx() }
    }
    val swipeTopPaddingPx = remember(density, swipeNavigationPadding) {
        with(density) { swipeNavigationPadding.calculateTopPadding().toPx() }
    }
    val swipeEndPaddingPx = remember(density, layoutDirection, swipeNavigationPadding) {
        with(density) { swipeNavigationPadding.calculateRightPadding(layoutDirection).toPx() }
    }
    val swipeBottomPaddingPx = remember(density, swipeNavigationPadding) {
        with(density) { swipeNavigationPadding.calculateBottomPadding().toPx() }
    }
    val touchSlopPx = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
    val pager = remember { ThreadMediaPreviewPageTurner() }
    pager.scope = rememberCoroutineScope()
    pager.width = previewSize.width.toFloat()
    pager.onNext = onNavigateNext
    pager.onPrevious = onNavigatePrevious
    val navigationEnabled = canNavigate && (isSwipeNavigationEnabled || isTapNavigationEnabled)

    FutachaAppLockAwareWindow { Dialog(
        onDismissRequest = {
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .privacyWindowFilter()
                .background(Color.Black)
                .onSizeChanged { previewSize = it }
                .semantics {
                    if (navigationEnabled) {
                        customActions = listOf(
                            CustomAccessibilityAction("前の添付へ移動") { pager.turn(-1); true },
                            CustomAccessibilityAction("次の添付へ移動") { pager.turn(1); true }
                        )
                    }
                }
                .pointerInput(navigationKey, isSwipeNavigationEnabled, swipeNavigationPadding, swipeDownToClose, canNavigate) {
                    if (!isSwipeNavigationEnabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = androidx.compose.ui.input.pointer.PointerEventPass.Final
                        )
                        if (!isSwipeNavigationStartWithinBounds(
                                position = down.position,
                                containerSize = previewSize,
                                startPaddingPx = swipeStartPaddingPx,
                                topPaddingPx = swipeTopPaddingPx,
                                endPaddingPx = swipeEndPaddingPx,
                                bottomPaddingPx = swipeBottomPaddingPx
                            )
                        ) {
                            return@awaitEachGesture
                        }
                        val pointerId = down.id
                        var totalDx = 0f
                        var totalDy = 0f
                        var cancelled = false
                        var following = false
                        var locked = false

                        while (true) {
                            val event = awaitPointerEvent(
                                pass = androidx.compose.ui.input.pointer.PointerEventPass.Final
                            )
                            // Observe after children/native interop. A seekbar, slider,
                            // zoom surface or other control owns the whole gesture once
                            // it consumes any change; it must never page on release.
                            if (event.changes.any { it.isConsumed } || event.changes.count { it.pressed } > 1) {
                                cancelled = true
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pointerId }
                                ?: event.changes.firstOrNull()
                                ?: continue
                            if (!change.pressed || event.changes.none { it.pressed }) {
                                break
                            }
                            val delta = change.positionChange()
                            totalDx += delta.x
                            totalDy += delta.y
                            if (!locked && (abs(totalDx) > touchSlopPx || abs(totalDy) > touchSlopPx)) {
                                locked = true
                                // The page follows the finger only for a horizontal drag.
                                following = canNavigate && abs(totalDx) > abs(totalDy)
                                if (following) pager.grab()
                            }
                            if (following) pager.follow(totalDx)
                        }
                        if (cancelled) {
                            if (following) pager.settle(0)
                            return@awaitEachGesture
                        }
                        when (resolveSwipeNavigationAction(totalDx, totalDy, swipeThresholdPx, swipeDownToClose)) {
                            SwipeNavigationAction.Close -> { pager.settle(0); onDismiss() }
                            SwipeNavigationAction.Next -> if (canNavigate) pager.turn(1) else pager.settle(0)
                            SwipeNavigationAction.Previous -> if (canNavigate) pager.turn(-1) else pager.settle(0)
                            SwipeNavigationAction.None -> pager.settle(0)
                        }
                    }
                }
                .then(modifier)
        ) {
            val offset = pager.offset
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("futacha-media-preview-page")
                    .graphicsLayer { translationX = pager.offset }
            ) {
                content(previewSize)
            }
            if (offset != 0f) {
                previousPreview?.let { preview ->
                    Box(
                        Modifier.fillMaxSize().clipToBounds()
                            .testTag("futacha-media-preview-previous-page")
                            .graphicsLayer { translationX = pager.offset - previewSize.width }
                            .background(Color.Black)
                    ) { preview() }
                }
                nextPreview?.let { preview ->
                    Box(
                        Modifier.fillMaxSize().clipToBounds()
                            .testTag("futacha-media-preview-next-page")
                            .graphicsLayer { translationX = pager.offset + previewSize.width }
                            .background(Color.Black)
                    ) { preview() }
                }
            }
            if (isNavigationOverlayVisible && isTapNavigationEnabled && isEdgeTapNavigationEnabled && canNavigate) {
                ThreadMediaPreviewNavigationOverlay(
                    navigationKey = navigationKey,
                    onNavigateNext = { pager.turn(1) },
                    onNavigatePrevious = { pager.turn(-1) },
                    paddingValues = navigationOverlayPadding
                )
            }
        }
    } }
}

/**
 * Drives the horizontal page offset of the ふたちゃ viewer: the page follows the finger, then slides out while the
 * neighbour slides in, and only then is the index changed (so one Dialog hosts every page and no two windows animate).
 */
@androidx.compose.runtime.Stable
internal class ThreadMediaPreviewPageTurner {
    var offset by mutableFloatStateOf(0f)
        private set
    var scope: kotlinx.coroutines.CoroutineScope? = null
    var width: Float = 0f
    var onNext: () -> Unit = {}
    var onPrevious: () -> Unit = {}
    private var job: kotlinx.coroutines.Job? = null
    private var turning = false

    fun grab() {
        if (turning) return
        job?.cancel()
    }

    fun follow(dx: Float) {
        if (turning) return
        offset = if (width > 0f) dx.coerceIn(-width, width) else dx
    }

    fun settle(target: Int) {
        if (turning) return
        job?.cancel()
        val start = offset
        if (start == 0f) return
        job = scope?.launch {
            androidx.compose.animation.core.animate(start, 0f, animationSpec = tween(180)) { value, _ -> offset = value }
        } ?: run { offset = 0f; null }
    }

    /** [direction] 1 = next, -1 = previous. */
    fun turn(direction: Int) {
        if (turning) return
        job?.cancel()
        val launchScope = scope
        if (launchScope == null || width <= 0f) {
            offset = 0f
            if (direction > 0) onNext() else onPrevious()
            return
        }
        turning = true
        val start = offset
        val target = -direction * width
        job = launchScope.launch {
            try {
                androidx.compose.animation.core.animate(start, target, animationSpec = tween(220)) { value, _ -> offset = value }
            } finally {
                // Change the page and recentre in the same frame: the neighbour that slid in becomes the page.
                if (direction > 0) onNext() else onPrevious()
                offset = 0f
                turning = false
            }
        }
    }
}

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
    Box(
        modifier = Modifier
            .width(72.dp)
            .fillMaxHeight()
            .testTag(tag)
            .pointerInput(navigationKey) {
                detectTapGestures(onTap = { onNavigate() })
            }
    )
}

/** The neighbour shown sliding in during a swipe: its thumbnail (or the image itself), fitted on black. */
@Composable
internal fun ThreadMediaNeighborPreview(entry: MediaPreviewEntry) {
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
