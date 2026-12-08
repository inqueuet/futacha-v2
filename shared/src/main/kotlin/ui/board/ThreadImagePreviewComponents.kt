package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.privacy.privacyMediaFilter
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerEventPass
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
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
import coil3.size.Size
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.rememberViewerImagePainter
import com.valoser.futacha.shared.ui.applyMouseWheelZoom
import com.valoser.futacha.shared.util.rememberUrlLauncher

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
    // The first request is decoded at screen size. Zooming past
    // IMAGE_PREVIEW_ORIGINAL_REQUEST_ZOOM also loads the original (Coil caps it at
    // its max bitmap size) and swaps it in once decoded, so deep zoom is not blurry.
    var wantsOriginalResolution by remember(entry.url) { mutableStateOf(false) }

    val requestSize = remember(previewSize) {
        resolveImagePreviewRequestSize(previewSize)
    }
    val previewRequest = remember(platformContext, entry.url, requestSize) {
        requestSize?.let { size ->
            ImageRequest.Builder(platformContext)
                .data(entry.url)
                // The viewer is an interactive surface. A crossfade keeps the
                // old frame on screen while the new one is already ready and
                // makes a quick swipe feel like loading has stalled.
                .crossfade(false)
                .size(size.width, size.height)
                .build()
        }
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
                .size(requestSize.width, requestSize.height)
                .build()
        }
    }
    val originalRequest = remember(platformContext, entry.url, wantsOriginalResolution) {
        if (!wantsOriginalResolution) {
            null
        } else {
            ImageRequest.Builder(platformContext)
                .data(entry.url)
                .crossfade(false)
                .size(Size.ORIGINAL)
                .build()
        }
    }
    val image = rememberViewerImagePainter(
        request = previewRequest,
        imageLoader = imageLoader,
        animate = !wantsOriginalResolution
    )
    val original = rememberViewerImagePainter(
        request = originalRequest,
        imageLoader = imageLoader,
        animate = wantsOriginalResolution
    )
    val thumbnail = rememberViewerImagePainter(
        request = thumbnailRequest,
        imageLoader = imageLoader
    )
    val painter = image.painter
    val thumbnailPainter = thumbnail.painter
    val painterState = image.state
    val promptMetadata = rememberGenerationMetadata(entry.url, painterState)
    val thumbnailPainterState = thumbnail.state
    val isLoadingState = painterState is AsyncImagePainter.State.Empty || painterState is AsyncImagePainter.State.Loading
    val isErrorState = painterState is AsyncImagePainter.State.Error
    val loadFailureDetail = formatMediaLoadFailure(
        (painterState as? AsyncImagePainter.State.Error)?.result?.throwable
    )
    val targetContentScale by remember(previewSize, painterState) {
        derivedStateOf {
            val imageSize = painter.intrinsicSize
            val containerWidth = previewSize.width.toFloat()
            val containerHeight = previewSize.height.toFloat()
            if (
                imageSize.width > 0f &&
                imageSize.height > 0f &&
                containerWidth > 0f &&
                containerHeight > 0f
            ) {
                val imageAspect = imageSize.width / imageSize.height
                val containerAspect = containerWidth / containerHeight
                if (imageAspect < containerAspect) {
                    ContentScale.FillHeight
                } else {
                    ContentScale.FillWidth
                }
            } else {
                ContentScale.Fit
            }
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        ImagePreviewTransformSurface(
            resetKey = entry.url,
            viewportSize = previewSize,
            // Keep the screen-size frame until the original is ready.
            painter = if (original.state is AsyncImagePainter.State.Success) original.painter else painter,
            thumbnailPainter = thumbnailPainter,
            showThumbnail = thumbnailRequest != null &&
                thumbnailPainterState !is AsyncImagePainter.State.Error &&
                thumbnailPainterState !is AsyncImagePainter.State.Empty,
            contentScale = targetContentScale,
            isTargetError = isErrorState,
            onZoomedChanged = { isZoomed = it },
            onOriginalResolutionNeeded = { wantsOriginalResolution = true }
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

/**
 * Keeps high-frequency pinch/pan state below the dialog and pager.
 * The parent only observes the threshold crossing needed to enable/disable
 * navigation, so pointer samples update a graphics layer rather than the
 * complete preview chrome.
 *
 * Owner 2026-12-09 (standard components): the pinch and the pan are Compose's transformable (it pans only while zoomed,
 * so a one-finger drag on a fitted image still turns the page), a double tap zooms in on the tapped point or back out,
 * a pan released while moving flings (Compose's spline decay), and the pan stops at the edges of the image as shown,
 * not of the screen.
 */
@Composable
private fun ImagePreviewTransformSurface(
    resetKey: String,
    viewportSize: IntSize,
    painter: androidx.compose.ui.graphics.painter.Painter,
    thumbnailPainter: androidx.compose.ui.graphics.painter.Painter,
    showThumbnail: Boolean,
    contentScale: ContentScale,
    isTargetError: Boolean,
    onZoomedChanged: (Boolean) -> Unit,
    onOriginalResolutionNeeded: () -> Unit = {}
) {
    var scale by remember(resetKey) { mutableFloatStateOf(1f) }
    var translation by remember(resetKey) { mutableStateOf(Offset.Zero) }
    val latestZoomedChanged by rememberUpdatedState(onZoomedChanged)
    val latestOriginalNeeded by rememberUpdatedState(onOriginalResolutionNeeded)
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Offset>()
    var motion by remember(resetKey) { mutableStateOf<Job?>(null) }
    val shownSize = imagePreviewShownSize(painter.intrinsicSize, viewportSize)
    val latestShownSize by rememberUpdatedState(shownSize)
    var wasZoomed by remember(resetKey) { mutableStateOf(false) }

    fun clamp(offset: Offset, atScale: Float): Offset = clampImagePreviewPan(offset, latestShownSize, viewportSize, atScale)

    fun applyTransform(newScale: Float, newTranslation: Offset) {
        scale = newScale
        translation = if (newScale <= IMAGE_PREVIEW_ZOOM_THRESHOLD) Offset.Zero else clamp(newTranslation, newScale)
        if (newScale > IMAGE_PREVIEW_ORIGINAL_REQUEST_ZOOM) latestOriginalNeeded()
        val nowZoomed = newScale > IMAGE_PREVIEW_ZOOM_THRESHOLD
        if (nowZoomed != wasZoomed) {
            wasZoomed = nowZoomed
            latestZoomedChanged(nowZoomed)
        }
    }

    val transformState = rememberTransformableState { centroid, zoomChange, panChange, _ ->
        motion?.cancel()
        val oldScale = scale
        val newScale = (oldScale * zoomChange).coerceIn(1f, IMAGE_PREVIEW_MAX_ZOOM)
        val viewportCenter = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
        val focal = if (centroid.isFinite) (centroid - viewportCenter) * (1f - newScale / oldScale) else Offset.Zero
        applyTransform(newScale, translation + panChange + focal)
    }
    val velocityTracker = remember { androidx.compose.ui.input.pointer.util.VelocityTracker() }

    Box(
        modifier = Modifier
            .fillMaxSize().privacyMediaFilter()
            .pointerInput(resetKey) {
                // Only watches the finger's speed for the fling; the touch is left to the gestures below.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var multiTouch = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1) multiTouch = true
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        if (!change.pressed) break
                    }
                    if (multiTouch || scale <= IMAGE_PREVIEW_ZOOM_THRESHOLD) return@awaitEachGesture
                    val velocity = velocityTracker.calculateVelocity()
                    val start = Offset(velocity.x, velocity.y)
                    if (start.getDistance() < 50f) return@awaitEachGesture
                    motion?.cancel()
                    motion = scope.launch {
                        var last = translation
                        AnimationState(Offset.VectorConverter, translation, start).animateDecay(decay) {
                            val clamped = clamp(value, scale)
                            translation = clamped
                            if (clamped == last && clamped != value) cancelAnimation()
                            last = clamped
                        }
                    }
                }
            }
            .pointerInput(resetKey) {
                detectTapGestures(onDoubleTap = { tapped ->
                    motion?.cancel()
                    val fromScale = scale
                    val fromTranslation = translation
                    val toScale = if (fromScale > IMAGE_PREVIEW_ZOOM_THRESHOLD) 1f else IMAGE_PREVIEW_DOUBLE_TAP_ZOOM
                    val viewportCenter = Offset(size.width / 2f, size.height / 2f)
                    // Zooming in keeps the tapped point under the finger; zooming out recentres.
                    val toTranslation = if (toScale == 1f) Offset.Zero
                    else clamp((viewportCenter - tapped) * (toScale - 1f), toScale)
                    motion = scope.launch {
                        animate(0f, 1f) { fraction, _ ->
                            applyTransform(
                                fromScale + (toScale - fromScale) * fraction,
                                fromTranslation + (toTranslation - fromTranslation) * fraction
                            )
                        }
                    }
                })
            }
            .transformable(
                state = transformState,
                canPan = { scale > IMAGE_PREVIEW_ZOOM_THRESHOLD }
            )
            .then(
                // A mouse wheel or trackpad scroll (tablets, Chromebooks; with or without Ctrl)
                // zooms around the pointer. Touch never sends scroll events.
                Modifier.pointerInput(resetKey, viewportSize) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Scroll) continue
                            val change = event.changes.firstOrNull() ?: continue
                            val wheelResult = applyMouseWheelZoom(
                                scale = scale,
                                translationX = translation.x,
                                translationY = translation.y,
                                scrollDeltaY = change.scrollDelta.y,
                                pointerX = change.position.x,
                                pointerY = change.position.y,
                                viewportWidthPx = viewportSize.width.toFloat(),
                                viewportHeightPx = viewportSize.height.toFloat(),
                                maxScale = IMAGE_PREVIEW_MAX_ZOOM,
                                fitThreshold = IMAGE_PREVIEW_ZOOM_THRESHOLD
                            ) ?: continue
                            motion?.cancel()
                            applyTransform(wheelResult.scale, Offset(wheelResult.translationX, wheelResult.translationY))
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            )
    ) {
        if (showThumbnail) {
            Image(
                painter = thumbnailPainter,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = translation.x
                        translationY = translation.y
                    }
            )
        }
        Image(
            painter = painter,
            contentDescription = "プレビュー画像",
            contentScale = contentScale,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = translation.x
                    translationY = translation.y
                    alpha = if (isTargetError) 0f else 1f
                }
        )
    }
}

private const val IMAGE_PREVIEW_ZOOM_THRESHOLD = 1.05f
private const val IMAGE_PREVIEW_MAX_ZOOM = 6f
private const val IMAGE_PREVIEW_ORIGINAL_REQUEST_ZOOM = 1.5f
private const val IMAGE_PREVIEW_DOUBLE_TAP_ZOOM = 2.5f

/** The image's size on screen at scale 1: fitted inside the viewport (the page picks FillWidth/FillHeight to fit). */
internal fun imagePreviewShownSize(intrinsic: androidx.compose.ui.geometry.Size, viewport: IntSize): androidx.compose.ui.geometry.Size {
    val width = viewport.width.toFloat()
    val height = viewport.height.toFloat()
    if (width <= 0f || height <= 0f) return androidx.compose.ui.geometry.Size.Zero
    if (!intrinsic.isSpecified || intrinsic.width <= 0f || intrinsic.height <= 0f ||
        !intrinsic.width.isFinite() || !intrinsic.height.isFinite()
    ) {
        return androidx.compose.ui.geometry.Size(width, height)
    }
    val fit = minOf(width / intrinsic.width, height / intrinsic.height)
    return androidx.compose.ui.geometry.Size(intrinsic.width * fit, intrinsic.height * fit)
}

/**
 * The pan kept inside the zoomed image as shown: on an axis where it is wider than the viewport its edge may come to
 * the viewport's edge and no further; on an axis where it is still narrower it stays centred.
 */
internal fun clampImagePreviewPan(
    offset: Offset,
    shown: androidx.compose.ui.geometry.Size,
    viewport: IntSize,
    scale: Float
): Offset {
    if (!offset.isFinite) return Offset.Zero
    val maxX = ((shown.width * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val maxY = ((shown.height * scale - viewport.height) / 2f).coerceAtLeast(0f)
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

internal fun resolveImagePreviewRequestSize(previewSize: IntSize): IntSize? {
    return previewSize.takeIf { it.width > 0 && it.height > 0 }
}
