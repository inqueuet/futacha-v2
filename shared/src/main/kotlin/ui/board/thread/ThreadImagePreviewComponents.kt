package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.privacy.privacyMediaFilter
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata

import androidx.compose.foundation.Image
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.rememberViewerImagePainter
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.painter.ColorPainter
import coil3.request.SuccessResult
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.HardwareShortcutDetector
import me.saket.telephoto.zoomable.HardwareShortcutsSpec
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import com.valoser.futacha.shared.ui.board.formatMediaLoadFailure
/** One image page of ふたちゃ's viewer ([ThreadMediaPreviewPager]). */
@Composable
internal fun ImagePreviewPage(
    entry: MediaPreviewEntry,
    displayTitle: String = entry.title,
    currentIndex: Int,
    totalCount: Int,
    page: ThreadMediaPreviewPage,
    previewSize: IntSize,
    onDismiss: () -> Unit,
    onSave: (() -> Unit)? = null,
    onShowPost: (() -> Unit)? = null,
    onImageSearch: (() -> Unit)? = null,
    isSaveEnabled: Boolean = true,
    isSaveInProgress: Boolean = false,
    /** "画像をコピー" (Desktop), remembered above the viewer so turning to a video does not stop a copy (re-audit M26). */
    copyImage: (() -> Unit)? = null
) {
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalFutachaImageLoader.current
    val urlLauncher = rememberUrlLauncher()
    var bottomActionsHeightPx by remember(entry.url) { mutableIntStateOf(0) }
    val navigationBottomPadding = with(LocalDensity.current) { bottomActionsHeightPx.toDp() } + 32.dp
    var isZoomed by remember { mutableStateOf(false) }
    LaunchedEffect(entry.url) { isZoomed = false }
    // The pager stops paging while zoomed (the image pans), and a swipe from the bottom buttons area never pages.
    SideEffect {
        page.isZoomed = isZoomed
        page.swipeBottomPadding = navigationBottomPadding
        page.isEdgeTapEnabled = true
    }
    // Owner 2026-12-09 (standard parts or well-known OSS): the image is Telephoto's ZoomableAsyncImage. It decodes the
    // screen-size frame first and, once zoomed, only the tiles in view at the resolution needed (sub-sampling), so a
    // large image never has to be decoded and redrawn whole. The old Size.ORIGINAL swap is gone with it.
    var loadState by remember(entry.url) { mutableStateOf<ImagePreviewLoadState>(ImagePreviewLoadState.Loading) }
    val zoomRequest = remember(platformContext, entry.url) {
        ImageRequest.Builder(platformContext)
            .data(entry.url)
            // The viewer is an interactive surface. A crossfade keeps the
            // old frame on screen while the new one is already ready and
            // makes a quick swipe feel like loading has stalled.
            .crossfade(false)
            .listener(
                onStart = { loadState = ImagePreviewLoadState.Loading },
                onError = { _, result -> loadState = ImagePreviewLoadState.Failed(result.throwable) },
                onSuccess = { _, result -> loadState = ImagePreviewLoadState.Loaded(result) }
            )
            .build()
    }
    val requestSize = remember(previewSize) {
        resolveImagePreviewRequestSize(previewSize)
    }
    val thumbnailUrl = entry.previewUrl
        ?.takeIf { it.isNotBlank() && it != entry.url }
    val thumbnailRequest = remember(platformContext, thumbnailUrl, requestSize) {
        if (thumbnailUrl == null || requestSize == null) {
            null
        } else {
            ImageRequest.Builder(platformContext)
                .data(thumbnailUrl)
                .crossfade(false)
                .size(requestSize.width, requestSize.height).scale(coil3.size.Scale.FIT)
                .build()
        }
    }
    val thumbnail = rememberViewerImagePainter(
        request = thumbnailRequest,
        imageLoader = imageLoader
    )
    val thumbnailPainter = thumbnail.painter
    val painterState = (loadState as? ImagePreviewLoadState.Loaded)?.let {
        AsyncImagePainter.State.Success(ColorPainter(Color.Transparent), it.result)
    }
    val promptMetadata = rememberGenerationMetadata(entry.url, painterState)
    val thumbnailPainterState = thumbnail.state
    val isLoadingState = loadState is ImagePreviewLoadState.Loading
    val isErrorState = loadState is ImagePreviewLoadState.Failed
    val loadFailureDetail = formatMediaLoadFailure((loadState as? ImagePreviewLoadState.Failed)?.throwable)
    Box(modifier = Modifier.fillMaxSize()) {
        ImagePreviewZoomSurface(
            resetKey = entry.url,
            request = zoomRequest,
            imageLoader = imageLoader,
            thumbnailPainter = thumbnailPainter,
            showThumbnail = thumbnailRequest != null &&
                thumbnailPainterState !is AsyncImagePainter.State.Error &&
                thumbnailPainterState !is AsyncImagePainter.State.Empty,
            isTargetError = isErrorState,
            onZoomedChanged = { isZoomed = it }
        )
        if (isLoadingState) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (isErrorState) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "画像を読み込めませんでした",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center
                )
                loadFailureDetail?.let { detail ->
                    Text(
                        text = detail,
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                }
                TextButton(onClick = {
                    urlLauncher(entry.url)
                }) {
                    Text("ブラウザで開く")
                }
            }
        }
        ThreadMediaPreviewHeader(
            title = displayTitle,
            currentIndex = currentIndex,
            totalCount = totalCount,
            modifier = Modifier.align(Alignment.TopStart)
        )
        ThreadMediaPreviewBottomActions(
            metadata = promptMetadata,
            onShowPost = onShowPost,
            onOpenBrowser = { urlLauncher(entry.url) },
            onCopyImage = copyImage,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                .onSizeChanged { bottomActionsHeightPx = it.height }
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onImageSearch != null && threadImageSearchTargets(entry.url).isNotEmpty()) {
                FilledTonalButton(
                    onClick = onImageSearch,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.5f),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) { Text("画像検索") }
            }
            if (onSave != null) {
                FilledTonalButton(
                    onClick = {
                        onSave()
                    },
                    enabled = isSaveEnabled && !isSaveInProgress,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.5f),
                        contentColor = Color.White,
                        disabledContainerColor = Color.Black.copy(alpha = 0.35f),
                        disabledContentColor = Color.White.copy(alpha = 0.55f)
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(if (isSaveInProgress) "保存中..." else "保存")
                }
            }
            ThreadMediaPreviewCloseButton(onDismiss = onDismiss)
        }
    }
}

internal sealed interface ImagePreviewLoadState {
    data object Loading : ImagePreviewLoadState
    data class Loaded(val result: SuccessResult) : ImagePreviewLoadState
    data class Failed(val throwable: Throwable?) : ImagePreviewLoadState
}

/**
 * ふたちゃ's zoomable image (owner 2026-12-09: standard parts or well-known OSS): Telephoto's ZoomableAsyncImage.
 * - Pinch, pan with a fling, and the pan stopping at the image's edges are Telephoto's. Unzoomed, a one-finger drag is
 *   left to the pager (turn the page) and to the swipe down to close.
 * - The zoom goes up to [IMAGE_PREVIEW_MAX_ZOOM] times the fitted image; a double tap zooms to
 *   [IMAGE_PREVIEW_DOUBLE_TAP_ZOOM] times around the tapped point, or back out.
 * - A mouse wheel or trackpad scroll zooms around the pointer, as before (tablets, Chromebooks).
 * - The thumbnail stays under it until the image is shown.
 */
@Composable
private fun ImagePreviewZoomSurface(
    resetKey: String,
    request: ImageRequest,
    imageLoader: coil3.ImageLoader,
    thumbnailPainter: androidx.compose.ui.graphics.painter.Painter,
    showThumbnail: Boolean,
    isTargetError: Boolean,
    onZoomedChanged: (Boolean) -> Unit
) {
    val zoomableState = key(resetKey) {
        rememberZoomableState(
            zoomSpec = FutachaViewerZoomSpec,
            hardwareShortcutsSpec = HardwareShortcutsSpec(shortcutDetector = FutachaViewerShortcutDetector)
        )
    }
    val imageState = rememberZoomableImageState(zoomableState)
    val latestZoomedChanged by rememberUpdatedState(onZoomedChanged)
    LaunchedEffect(zoomableState) {
        snapshotFlow { (zoomableState.zoomFraction ?: 0f) > IMAGE_PREVIEW_ZOOMED_FRACTION }
            .collect { latestZoomedChanged(it) }
    }
    Box(modifier = Modifier.fillMaxSize().privacyMediaFilter()) {
        if (showThumbnail && !imageState.isImageDisplayed) {
            Image(
                painter = thumbnailPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        ZoomableAsyncImage(
            model = request,
            contentDescription = "プレビュー画像",
            state = imageState,
            imageLoader = imageLoader,
            alpha = if (isTargetError) 0f else 1f,
            contentScale = ContentScale.Fit,
            onDoubleClick = FutachaViewerDoubleTap,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** Zoom limit: [IMAGE_PREVIEW_MAX_ZOOM] times the fitted image, whatever the image's own pixel size. */
private val FutachaViewerZoomSpec = DynamicZoomSpec { inputs ->
    ZoomSpec(maxZoomFactor = futachaViewerMaxZoomFactor(inputs.unscaledContentSize, inputs.scaledContentBounds.size))
}

/** Telephoto counts zoom against the image's own pixel size: the fitted scale times [IMAGE_PREVIEW_MAX_ZOOM]. */
internal fun futachaViewerMaxZoomFactor(
    unscaled: androidx.compose.ui.geometry.Size,
    fitted: androidx.compose.ui.geometry.Size
): Float {
    if (!unscaled.isSpecified || !fitted.isSpecified || unscaled.maxDimension <= 0f || fitted.maxDimension <= 0f) {
        return IMAGE_PREVIEW_MAX_ZOOM
    }
    val fittedScale = fitted.maxDimension / unscaled.maxDimension
    return if (fittedScale.isFinite() && fittedScale > 0f) fittedScale * IMAGE_PREVIEW_MAX_ZOOM else IMAGE_PREVIEW_MAX_ZOOM
}

/** A double tap zooms in [IMAGE_PREVIEW_DOUBLE_TAP_ZOOM] times around the tapped point, or back out when zoomed. */
private val FutachaViewerDoubleTap = DoubleClickToZoomListener { state, centroid ->
    val scale = state.contentTransformation.takeIf { it.isSpecified }?.scale?.let { maxOf(it.scaleX, it.scaleY) }
    if (scale == null || (state.zoomFraction ?: 0f) > IMAGE_PREVIEW_ZOOMED_FRACTION) {
        state.resetZoom()
    } else {
        state.zoomTo(zoomFactor = scale * IMAGE_PREVIEW_DOUBLE_TAP_ZOOM, centroid = centroid)
    }
}

/** Keys as Telephoto's default; a plain mouse wheel zooms (Telephoto's default wants Alt held). */
private object FutachaViewerShortcutDetector : HardwareShortcutDetector {
    override fun detectKey(event: androidx.compose.ui.input.key.KeyEvent) = HardwareShortcutDetector.Default.detectKey(event)

    override fun detectScroll(event: androidx.compose.ui.input.pointer.PointerEvent): HardwareShortcutDetector.ShortcutEvent? {
        val scrollY = event.changes.fold(0f) { acc, change -> acc + change.scrollDelta.y }
        if (scrollY == 0f) return null
        val pointer = event.changes.firstOrNull()?.position ?: Offset.Unspecified
        return HardwareShortcutDetector.ShortcutEvent.Zoom(
            direction = if (scrollY < 0f) HardwareShortcutDetector.ShortcutEvent.ZoomDirection.In
            else HardwareShortcutDetector.ShortcutEvent.ZoomDirection.Out,
            zoomFactor = (HardwareShortcutDetector.ShortcutEvent.DefaultZoomFactor / 2f) * kotlin.math.abs(scrollY),
            centroid = pointer
        )
    }
}

/** Zoomed past 1% of the way to the limit (about 1.05 times): the pager stops paging and the image pans. */
private const val IMAGE_PREVIEW_ZOOMED_FRACTION = 0.01f
private const val IMAGE_PREVIEW_MAX_ZOOM = 6f
private const val IMAGE_PREVIEW_DOUBLE_TAP_ZOOM = 2.5f

internal fun resolveImagePreviewRequestSize(previewSize: IntSize): IntSize? {
    return previewSize.takeIf { it.width > 0 && it.height > 0 }
}
