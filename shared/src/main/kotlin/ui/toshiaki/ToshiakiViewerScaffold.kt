@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.ZoomOut
import com.valoser.futacha.shared.ui.util.ScrollableToolbarRow
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptInfoAction
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.ui.board.PlatformVideoPlayer
import com.valoser.futacha.shared.ui.board.VideoMediaInfo
import com.valoser.futacha.shared.ui.board.VideoPlaybackError
import com.valoser.futacha.shared.ui.board.VideoPlayerState
import com.valoser.futacha.shared.ui.board.formatVideoPlaybackError
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlin.math.abs
import android.content.Context
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.snapshots.SnapshotStateMap
import coil3.ImageLoader
import com.valoser.futacha.shared.util.StateRef
@Composable
internal fun ToshiakiViewerScaffold(
    canDismissVertically: Boolean,
    chromeVisibleRef: StateRef<Boolean>,
    currentViewerFileName: String?,
    doubleTapZoom: Boolean,
    imageLoader: ImageLoader,
    isZoomedRef: StateRef<Boolean>,
    latestOnBackRef: StateRef<() -> Unit>,
    latestPageCountRef: StateRef<Int>,
    launchScreenAction: (suspend kotlinx.coroutines.CoroutineScope.() -> Unit) -> Job,
    mediaDimensions: MutableMap<String, Pair<Int, Int>>,
    onBack: () -> Unit,
    onOpenCommonSettings: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenSettings: () -> Unit,
    onToolbarEdit: () -> Unit,
    openUrl: (String) -> Unit,
    pagerKeys: List<String>,
    pagerState: PagerState,
    platformContext: Context,
    posts: List<ClassicPostSnapshot>,
    quickMenuRef: StateRef<Boolean>,
    switchWebmToMp4: Boolean,
    tab: ClassicTab,
    threadPrivacyAlpha: Float,
    threadPrivacyEnabled: Boolean,
    toolbarItemsRef: StateRef<List<ClassicToolbarItem>>,
    toolbarOverflowOpenRef: StateRef<Boolean>,
    topOverflowOpenRef: StateRef<Boolean>,
    verticalDismissAnimatingRef: StateRef<Boolean>,
    verticalRawOffsetRef: StateRef<Float>,
    verticalResetJobRef: StateRef<Job?>,
    verticalVelocityTracker: VelocityTracker,
    videoMediaInfo: SnapshotStateMap<String, VideoMediaInfo>,
    videoMutedRef: StateRef<Boolean>,
    viewerActions: Map<String, () -> Unit>,
    viewerBehaviour: ToshiakiViewerBehaviour,
    viewerReloadTokensRef: StateRef<Map<String, Long>>,
    viewerTopOverflowLabels: List<String>,
) {
    var chromeVisible by chromeVisibleRef
    var isZoomed by isZoomedRef
    val latestOnBack by latestOnBackRef
    val latestPageCount by latestPageCountRef
    var quickMenu by quickMenuRef
    var toolbarItems by toolbarItemsRef
    var toolbarOverflowOpen by toolbarOverflowOpenRef
    var topOverflowOpen by topOverflowOpenRef
    var verticalDismissAnimating by verticalDismissAnimatingRef
    var verticalRawOffset by verticalRawOffsetRef
    var verticalResetJob by verticalResetJobRef
    var videoMuted by videoMutedRef
    var viewerReloadTokens by viewerReloadTokensRef
    Scaffold(
        containerColor = Color.Black,
        topBar = {
            if (chromeVisible) {
                TopAppBar(
                    expandedHeight = 56.dp,
                    title = {
                        if (posts.isEmpty()) {
                            Text("画像", modifier = Modifier.padding(start = 16.dp))
                        } else {
                            Column(modifier = Modifier.padding(start = 16.dp)) {
                                Text(tab.title, maxLines = 1, fontSize = 16.sp)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        currentViewerFileName ?: "画像",
                                        maxLines = 1,
                                        fontSize = 13.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(" (", fontSize = 13.sp)
                                    // Keep the counter as its own semantics node;
                                    // the reference UI renders the same value
                                    // inside parentheses, while TalkBack/tests
                                    // must be able to address the exact `1/N`.
                                    Text(
                                        "${pagerState.currentPage + 1}/${posts.size.coerceAtLeast(1)}",
                                        maxLines = 1,
                                        fontSize = 13.sp
                                    )
                                    Text(")", fontSize = 13.sp)
                                }
                            }
                        }
                    },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") } },
                    actions = {
                        Box {
                            IconButton(onClick = { topOverflowOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "その他") }
                            DropdownMenu(
                                expanded = topOverflowOpen,
                                onDismissRequest = { topOverflowOpen = false },
                                shape = RoundedCornerShape(2.dp),
                                containerColor = toshiakiPopupSurface(LocalCompatibilityPalette.current),
                                tonalElevation = 0.dp,
                                shadowElevation = 8.dp
                            ) {
                                DropdownMenuItem(text = { Text(viewerTopOverflowLabels[0]) }, colors = toshiakiMenuItemColors(), onClick = {
                                    topOverflowOpen = false
                                    onOpenSettings()
                                })
                                DropdownMenuItem(
                                    text = { Text(viewerTopOverflowLabels[1]) },
                                    colors = toshiakiMenuItemColors(),
                                    onClick = { topOverflowOpen = false; onToolbarEdit() }
                                )
                                DropdownMenuItem(
                                    text = { Text(viewerTopOverflowLabels[2]) },
                                    colors = toshiakiMenuItemColors(),
                                    onClick = { topOverflowOpen = false; onOpenCommonSettings() }
                                )
                                DropdownMenuItem(
                                    text = { Text(viewerTopOverflowLabels[3]) },
                                    colors = toshiakiMenuItemColors(),
                                    onClick = { topOverflowOpen = false; onOpenHelp() }
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Black,
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White,
                        actionIconContentColor = Color.White
                    )
                )
            }
        },
        bottomBar = {
            if (chromeVisible) {
                Column(
                    Modifier.fillMaxWidth().background(Color.Black).navigationBarsPadding()
                        .testTag("compat-viewer-bottom-bar")
                ) {
                    ScrollableToolbarRow(itemCount = toolbarItems.count { it.active } + 1, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                        toolbarItems.filter(ClassicToolbarItem::active).sortedBy(ClassicToolbarItem::position).forEach { item ->
                            ViewerButton(
                                icon = secondaryToolbarIcon(ClassicToolbarSurface.VIEWER, item.key),
                                label = toshiakiToolbarLabel(ClassicToolbarSurface.VIEWER, item.key),
                                testTag = "compat-viewer-toolbar-icon-${item.key}",
                                enabled = viewerActions[item.key] != null,
                                onClick = { viewerActions[item.key]?.invoke() }
                            )
                        }
                        ViewerButton(
                            secondaryToolbarIcon(ClassicToolbarSurface.VIEWER, "other"),
                            "その他",
                            "compat-viewer-toolbar-icon-other",
                            true
                        ) { toolbarOverflowOpen = true }
                    }
                }
            }
        }
    ) { padding ->
        HorizontalPager(
            state = pagerState,
            key = { page -> pagerKeys.getOrNull(page) ?: page },
            // Owner 2026-12-09 (standard parts): the page follows the finger with the pager's own drag and fling, and
            // turns past TOSHIAKI_VIEWER_PAGE_SWIPE_FRACTION of the page as the hand-made swipe did. The image is one
            // Telephoto node from the first frame (no thumbnail-to-original swap that used to drop a reverse swipe).
            // Zoomed, the image pans instead. A video page keeps its own swipe below (the player eats touches).
            userScrollEnabled = !isZoomed,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pagerState,
                snapPositionalThreshold = TOSHIAKI_VIEWER_PAGE_SWIPE_FRACTION
            ),
            modifier = Modifier.fillMaxSize().padding(padding).graphicsLayer {
                // Read the drag offset only in the layer block: reading it in
                // the screen body recomposed the whole viewer on every frame
                // of a vertical swipe-to-close.
                val renderedVerticalOffset = renderCompatViewerVerticalOffset(
                    rawOffsetPx = verticalRawOffset,
                    dismissalAnimating = verticalDismissAnimating
                )
                translationY = renderedVerticalOffset
                alpha = (1f - abs(renderedVerticalOffset) / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
            }.pointerInput(canDismissVertically) {
                if (canDismissVertically) {
                    // A list change restarts this detector mid-drag without
                    // onDragEnd/onDragCancel; the page then stayed offset and
                    // translucent (E-9). Settle such an abandoned drag here.
                    var dragInProgress = false
                    try {
                        detectVerticalDragGestures(
                            onDragStart = {
                                dragInProgress = true
                                verticalResetJob?.cancel()
                                verticalDismissAnimating = false
                                verticalVelocityTracker.resetTracking()
                            },
                            onVerticalDrag = { change, amount ->
                                change.consume()
                                verticalVelocityTracker.addPosition(change.uptimeMillis, change.position)
                                verticalRawOffset += amount
                            },
                            onDragEnd = {
                                dragInProgress = false
                                val velocity = verticalVelocityTracker.calculateVelocity().y
                                val viewportHeight = size.height.toFloat()
                                if (shouldDismissCompatViewer(verticalRawOffset, velocity, viewportHeight)) {
                                    val direction = if (verticalRawOffset < 0f) -1f else 1f
                                    val startOffset = verticalRawOffset
                                    verticalDismissAnimating = true
                                    verticalResetJob = launchScreenAction {
                                        Animatable(startOffset).animateTo(
                                            targetValue = direction * viewportHeight,
                                            animationSpec = spring(stiffness = TOSHIAKI_VIEWER_RESET_SPRING_STIFFNESS)
                                        ) { verticalRawOffset = value }
                                        // The reference app's dismiss callback runs after the
                                        // dismissal animation reaches the outside.
                                        latestOnBack()
                                    }
                                } else {
                                    val startOffset = verticalRawOffset
                                    verticalResetJob = launchScreenAction {
                                        Animatable(startOffset).animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(stiffness = TOSHIAKI_VIEWER_RESET_SPRING_STIFFNESS)
                                        ) { verticalRawOffset = value }
                                        verticalDismissAnimating = false
                                    }
                                }
                            },
                            onDragCancel = {
                                dragInProgress = false
                                val startOffset = verticalRawOffset
                                verticalResetJob = launchScreenAction {
                                    Animatable(startOffset).animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(stiffness = TOSHIAKI_VIEWER_RESET_SPRING_STIFFNESS)
                                    ) { verticalRawOffset = value }
                                    verticalDismissAnimating = false
                                }
                            }
                        )
                    } finally {
                        if (dragInProgress && !verticalDismissAnimating) {
                            verticalResetJob?.cancel()
                            verticalRawOffset = 0f
                        }
                    }
                }
            }
        ) { page ->
            val post = posts.getOrNull(page)
            val mediaUrl = post?.let(::resolveCompatViewerMediaUrl)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Native player controls own consumed gestures. Observe at Final
                    // so seeking never becomes a page swipe on release; unconsumed
                    // background drags may still move mixed image/video attachments.
                    // Restart when a composed adjacent page becomes current; the
                    // page count is read when the swipe ends (not a key).
                    .pointerInput(mediaUrl, page, page == pagerState.currentPage) {
                        if (mediaUrl == null || !isCompatVideoMediaUrl(mediaUrl) ||
                            page != pagerState.currentPage
                        ) {
                            return@pointerInput
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = androidx.compose.ui.input.pointer.PointerEventPass.Final
                            )
                            // The platform player marks every touch it receives as consumed, which silently stopped the page
                            // swipe on a video. Only a touch that starts on its control bar (the lower part) is left to it.
                            val startedOnControls = down.position.y > size.height * 0.72f
                            var horizontalDragDistance = 0f
                            var verticalDragDistance = 0f
                            var cancelled = false
                            do {
                                val event = awaitPointerEvent(
                                    pass = androidx.compose.ui.input.pointer.PointerEventPass.Final
                                )
                                val pointerCount = event.changes.count { it.pressed }
                                if ((startedOnControls && event.changes.any { it.isConsumed }) || pointerCount >= 2) {
                                    cancelled = true
                                    break
                                }
                                if (pointerCount == 0) break
                                val pan = event.calculatePan()
                                horizontalDragDistance += pan.x
                                verticalDragDistance += pan.y
                            } while (event.changes.any { it.pressed })

                            // Only when the pager did not take the drag itself (it
                            // follows the finger where the player leaves a touch).
                            if (!cancelled && !pagerState.isScrollInProgress &&
                                pagerState.currentPageOffsetFraction == 0f &&
                                kotlin.math.abs(horizontalDragDistance) > kotlin.math.abs(verticalDragDistance)
                            ) {
                                val target = toshiakiViewerSwipeTarget(
                                    currentPage = pagerState.currentPage,
                                    dragDistancePx = horizontalDragDistance,
                                    viewportWidthPx = size.width.toFloat(),
                                    pageCount = latestPageCount
                                ) ?: return@awaitEachGesture
                                val _ = launchScreenAction { pagerState.animateScrollToPage(target) }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val reloadToken = mediaUrl?.let(viewerReloadTokens::get)
                val reloadSuffix = reloadToken?.let { "#compat-reload=$it" }.orEmpty()
                if (mediaUrl != null && isCompatVideoMediaUrl(mediaUrl)) {
                    val videoCandidates = remember(mediaUrl, switchWebmToMp4) {
                        toshiakiVideoPlaybackCandidates(mediaUrl, switchWebmToMp4)
                    }
                    var videoCandidateIndex by remember(mediaUrl, switchWebmToMp4) { mutableIntStateOf(0) }
                    var playbackState by remember(mediaUrl, switchWebmToMp4) { mutableStateOf(VideoPlayerState.Buffering) }
                    var playbackError by remember(mediaUrl, switchWebmToMp4) { mutableStateOf<VideoPlaybackError?>(null) }
                    val playingUrl = videoCandidates[videoCandidateIndex.coerceIn(0, videoCandidates.lastIndex)]
                    com.valoser.futacha.shared.ui.board.PlatformKeepScreenOnEffect(
                        toshiakiViewerKeepsScreenOn(page == pagerState.currentPage, playbackState)
                    )
                    // aimg seq46: with 「動画の操作パネルを自動で隠す」 ON the panel and bars go away once the video plays,
                    // instead of waiting for a tap (the player's own timer was reset by every recomposition).
                    val autoHideMillis = viewerBehaviour.videoOptions.controlsAutoHideMillis ?: 0
                    LaunchedEffect(page == pagerState.currentPage, playbackState.holdsControls, chromeVisible, autoHideMillis) {
                        if (toshiakiViewerShouldAutoHideVideoChrome(
                                isCurrentPage = page == pagerState.currentPage,
                                state = playbackState,
                                chromeVisible = chromeVisible,
                                autoHideMillis = autoHideMillis
                            )
                        ) {
                            kotlinx.coroutines.delay(autoHideMillis.toLong())
                            chromeVisible = false
                        }
                    }
                    val videoPromptMetadata = rememberGenerationMetadata(playingUrl,
                        visible = page == pagerState.currentPage && !threadPrivacyEnabled)
                    val posterUrl = post.thumbnailUrl
                        ?.takeIf { it.isNotBlank() && it != mediaUrl }
                    val privacyOverlayAlpha = 1f - com.valoser.futacha.shared.ui.privacy.privacyImageContentAlpha(
                        toshiakiPrivacyRenderAlpha(threadPrivacyEnabled, threadPrivacyAlpha)
                    )
                    // may 1447425813: a video can be zoomed too. A button steps 1x→2x→3x; while zoomed a drag moves it.
                    var videoZoom by remember(mediaUrl) { mutableStateOf(com.valoser.futacha.shared.ui.board.AttachmentZoom()) }
                    var videoBox by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                    // aimg seq46: turn a landscape video 90° so it fills the screen (the screen goes landscape).
                    var videoRotated by remember(mediaUrl) { mutableStateOf(false) }
                    // mediaDimensions is a plain map (no recomposition), so the button reads this state.
                    var videoSize by remember(mediaUrl) { mutableStateOf(mediaDimensions[mediaUrl]) }
                    val isCurrentVideoPage = page == pagerState.currentPage
                    if (videoRotated && isCurrentVideoPage) ToshiakiVideoLandscapeEffect()
                    Box(modifier = Modifier.fillMaxSize().onSizeChanged { videoBox = it }) {
                        Box(Modifier.fillMaxSize().graphicsLayer {
                            scaleX = videoZoom.scale; scaleY = videoZoom.scale
                            translationX = videoZoom.offset.x; translationY = videoZoom.offset.y
                        }) {
                        CompositionLocalProvider(com.valoser.futacha.shared.ui.board.LocalVideoPlaybackOptions provides
                            viewerBehaviour.videoOptions,
                            com.valoser.futacha.shared.ui.board.LocalVideoPageSwipe provides { forward ->
                            val target = pagerState.currentPage + if (forward) 1 else -1
                            if (target in posts.indices && !pagerState.isScrollInProgress) {
                                val _ = launchScreenAction { pagerState.animateScrollToPage(target) }
                            }
                        }) { PlatformVideoPlayer(
                            videoUrl = playingUrl + reloadSuffix,
                            isActive = page == pagerState.currentPage,
                            modifier = Modifier.fillMaxSize(),
                            onStateChanged = { state ->
                                playbackState = state
                                if (!state.isFailed) playbackError = null
                                if (state.isFailed && videoCandidateIndex < videoCandidates.lastIndex) {
                                    videoCandidateIndex++
                                }
                            },
                            onVideoSizeKnown = { width, height ->
                                if (width > 0 && height > 0) { mediaDimensions[mediaUrl] = width to height; videoSize = width to height }
                            },
                            onMediaInfoKnown = { info -> videoMediaInfo[mediaUrl] = info },
                            onPlaybackError = { playbackError = it },
                            areControlsVisible = chromeVisible,
                            onControlsVisibilityChanged = { visible -> chromeVisible = visible },
                            isMuted = videoMuted
                        ) }
                        }
                        if (videoZoom.scale > 1f) {
                            Box(Modifier.fillMaxSize().testTag("compat-video-zoom-pan").pointerInput(mediaUrl) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    videoZoom = videoZoom.transformed(Offset(videoBox.width / 2f, videoBox.height / 2f), drag, 1f, videoBox)
                                }
                            })
                        }
                        if (page == pagerState.currentPage && chromeVisible) {
                            Row(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(top = 56.dp, start = 4.dp)) {
                                IconButton(onClick = { videoMuted = !videoMuted }, modifier = Modifier.testTag("compat-video-mute")
                                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)) {
                                    Icon(if (videoMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = if (videoMuted) "音を出す" else "消音", tint = Color.White)
                                }
                                Spacer(Modifier.width(8.dp))
                                IconButton(onClick = { videoZoom = toshiakiNextVideoZoom(videoZoom, videoBox) },
                                    modifier = Modifier.testTag("compat-video-zoom")
                                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)) {
                                    Icon(if (videoZoom.scale >= TOSHIAKI_VIDEO_ZOOM_STEPS.last()) Icons.Rounded.ZoomOut else Icons.Rounded.ZoomIn,
                                        contentDescription = "動画を拡大（${toshiakiVideoZoomLabel(videoZoom)}）", tint = Color.White)
                                }
                                if (toshiakiShowVideoRotateButton(toshiakiCanForceLandscape, videoSize, videoRotated)) {
                                    Spacer(Modifier.width(8.dp))
                                    IconButton(onClick = { videoRotated = !videoRotated },
                                        modifier = Modifier.testTag("compat-video-rotate")
                                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)) {
                                        Icon(Icons.Rounded.ScreenRotation,
                                            contentDescription = if (videoRotated) "縦に戻す" else "横にして全画面", tint = Color.White)
                                    }
                                }
                            }
                        }
                        if (posterUrl != null && playbackState.showsPoster) {
                            // Bounded by the window it fills: the poster was decoded at its own size, however large.
                            val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
                            val posterRequest = remember(platformContext, posterUrl, window) {
                                ImageRequest.Builder(platformContext)
                                    .data(posterUrl)
                                    .crossfade(false)
                                    .size(window.width.coerceAtLeast(1), window.height.coerceAtLeast(1)).scale(coil3.size.Scale.FIT)
                                    .precision(coil3.size.Precision.INEXACT)
                                    .build()
                            }
                            val posterPainter = rememberAsyncImagePainter(model = posterRequest, imageLoader = imageLoader)
                            Image(
                                painter = posterPainter,
                                contentDescription = post.let { "No.${it.postNo}の動画プレビュー" },
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (privacyOverlayAlpha > 0f) {
                            // PlayerView/AVPlayer/WKWebView are native interop
                            // surfaces and do not consistently inherit a
                            // Compose blur/alpha layer. Draw the legacy
                            // viewer's inverse-alpha privacy veil above the
                            // video (and its buffering poster) instead.
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = privacyOverlayAlpha))
                            )
                        }
                        if (page == pagerState.currentPage && !threadPrivacyEnabled) {
                            PromptInfoAction(videoPromptMetadata, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 72.dp))
                        }
                    }
                    if (playbackState.isFailed) {
                        Column(
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.72f)).padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("動画を再生できませんでした", color = Color.White)
                            formatVideoPlaybackError(playbackError)?.let { detail ->
                                Text(
                                    text = detail,
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center
                                )
                            }
                            TextButton(onClick = { openUrl(mediaUrl) }) {
                                Text("外部で開く", color = Color.White)
                            }
                        }
                    }
                } else {
                    ToshiakiViewerImagePage(
                        post = post,
                        mediaUrl = mediaUrl,
                        reloadSuffix = reloadSuffix,
                        isCurrentPage = page == pagerState.currentPage,
                        resetKey = if (page == pagerState.currentPage) pagerState.currentPage else -1,
                        privacyEnabled = threadPrivacyEnabled,
                        privacyAlpha = threadPrivacyAlpha,
                        onZoomedChanged = { zoomed ->
                            if (page == pagerState.currentPage) isZoomed = zoomed
                        },
                        onDimensionsKnown = { width, height ->
                            if (mediaUrl != null) {
                                val dimensions = width to height
                                mediaDimensions[mediaUrl] = dimensions
                            }
                        },
                        onClick = { if (viewerBehaviour.tapTogglesToolbar) chromeVisible = !chromeVisible },
                        onLongClick = { quickMenu = true },
                        onDoubleTapZoom = if (doubleTapZoom) { _ -> } else null
                    )
                }
            }
        }
    }
}
