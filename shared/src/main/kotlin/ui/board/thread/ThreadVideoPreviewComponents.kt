package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.ui.privacy.privacyMediaFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import com.valoser.futacha.shared.ui.ValueSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import kotlin.math.roundToInt
import com.valoser.futacha.shared.ui.board.LocalVideoPageSwipe
import com.valoser.futacha.shared.ui.board.LocalVideoPlaybackOptions
import com.valoser.futacha.shared.ui.board.PlatformVideoPlayer
import com.valoser.futacha.shared.ui.board.VideoPlaybackError
import com.valoser.futacha.shared.ui.board.VideoPlaybackOptions
import com.valoser.futacha.shared.ui.board.VideoPlayerState
import com.valoser.futacha.shared.ui.board.formatVideoPlaybackError
import com.valoser.futacha.shared.ui.board.resolveVideoPreviewChromeState
import com.valoser.futacha.shared.ui.board.videoControlsAfter

/**
 * One video page of ふたちゃ's viewer ([ThreadMediaPreviewPager]). Only the settled page plays ([isActive]); the others
 * show the thumbnail and hold no player, as the other modes keep only the current page's player.
 */
@Composable
internal fun VideoPreviewPage(
    entry: MediaPreviewEntry,
    isActive: Boolean,
    page: ThreadMediaPreviewPage,
    previewSize: IntSize,
    turn: (Int) -> Unit,
    onDismiss: () -> Unit,
    onSave: (() -> Unit)? = null,
    onShowPost: (() -> Unit)? = null,
    isSaveEnabled: Boolean = true,
    isSaveInProgress: Boolean = false
) {
    if (!isActive) {
        SideEffect {
            page.isZoomed = false
            page.isEdgeTapEnabled = false
        }
        ThreadMediaPreviewPoster(entry)
        return
    }
    ActiveVideoPreviewPage(entry, page, previewSize, turn, onDismiss, onSave, onShowPost, isSaveEnabled, isSaveInProgress)
}

@Composable
private fun ActiveVideoPreviewPage(
    entry: MediaPreviewEntry,
    page: ThreadMediaPreviewPage,
    previewSize: IntSize,
    turn: (Int) -> Unit,
    onDismiss: () -> Unit,
    onSave: (() -> Unit)?,
    onShowPost: (() -> Unit)?,
    isSaveEnabled: Boolean,
    isSaveInProgress: Boolean
) {
    var playbackState by remember(entry.url) { mutableStateOf(VideoPlayerState.Buffering) }
    // The last state that was not a wait in the middle of the video: what the controls' visibility is decided from.
    var settledState by remember(entry.url) { mutableStateOf(VideoPlayerState.Buffering) }
    var areControlsVisible by remember(entry.url) { mutableStateOf(true) }
    var isMuted by remember(entry.url) { mutableStateOf(false) }
    var volume by remember(entry.url) { mutableFloatStateOf(0.9f) }
    var videoSize by remember(entry.url) { mutableStateOf<IntSize?>(null) }
    var playbackError by remember(entry.url) { mutableStateOf<VideoPlaybackError?>(null) }
    var controlPanelHeightPx by remember { mutableIntStateOf(0) }
    // Where the native panel's seekbar is (owner 2026-12-09: standard components): a landscape video on a portrait
    // screen has it well above the page's bottom controls.
    var playerBottomGapPx by remember(entry.url) { mutableIntStateOf(0) }
    var nativeSeekbarExtentPx by remember(entry.url) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val urlLauncher = rememberUrlLauncher()
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalFutachaImageLoader.current
    val navigationBottomPadding = with(density) {
        val panel = if (controlPanelHeightPx > 0) controlPanelHeightPx.toDp() + 48.dp else 180.dp
        val seekbar = if (nativeSeekbarExtentPx > 0) (playerBottomGapPx + nativeSeekbarExtentPx).toDp() + 24.dp else 0.dp
        maxOf(panel, seekbar)
    }
    val chromeState = resolveVideoPreviewChromeState(playbackState, areControlsVisible)
    val promptMetadata = rememberGenerationMetadata(entry.url)
    // A swipe pages whether or not the controls are shown (owner report 2026-12-09). It never starts in the bottom
    // controls area (the seekbar, the volume slider), and no edge-tap strip covers the native player's controls.
    SideEffect {
        page.isZoomed = false
        page.isEdgeTapEnabled = false
        page.swipeBottomPadding = navigationBottomPadding
    }

    val videoContentModifier by remember(previewSize, videoSize) {
        derivedStateOf {
            val containerWidth = previewSize.width.toFloat()
            val containerHeight = previewSize.height.toFloat()
            val size = videoSize
            if (containerWidth <= 0f || containerHeight <= 0f || size == null || size.width <= 0 || size.height <= 0) {
                Modifier.fillMaxSize()
            } else {
                val videoAspect = size.width.toFloat() / size.height.toFloat()
                val containerAspect = containerWidth / containerHeight
                if (videoAspect < containerAspect) {
                    Modifier
                        .fillMaxHeight()
                        .aspectRatio(videoAspect, matchHeightConstraintsFirst = true)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoAspect)
                }
            }
        }
    }
    // One source of truth for the controls (owner 2026-12-09: standard components): the native player's panel. It
    // hides itself 4 s after the last touch and reports each show/hide; a tap on the hidden panel reaches the player
    // (no catcher above it), so the first tap shows it and a double tap seeks ±10 s.
    val baseOptions = LocalVideoPlaybackOptions.current
    val playbackOptions = remember(baseOptions, entry.url) {
        (baseOptions ?: VideoPlaybackOptions()).copy(
            controlsAutoHideMillis = 4_000,
            controlsFollowChrome = true,
            onControllerExtentKnown = { nativeSeekbarExtentPx = it }
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalVideoPageSwipe provides { forward -> turn(if (forward) 1 else -1) },
            LocalVideoPlaybackOptions provides playbackOptions
        ) { PlatformVideoPlayer(
            videoUrl = entry.url,
            modifier = videoContentModifier
                .align(Alignment.Center)
                .onGloballyPositioned { coordinates ->
                    val pageHeight = coordinates.parentLayoutCoordinates?.size?.height ?: return@onGloballyPositioned
                    val bottom = coordinates.positionInParent().y + coordinates.size.height
                    playerBottomGapPx = (pageHeight - bottom).roundToInt().coerceAtLeast(0)
                }
                .privacyMediaFilter(),
            onStateChanged = { state ->
                playbackState = state
                if (!state.isFailed) playbackError = null
                areControlsVisible = videoControlsAfter(areControlsVisible, settledState, state)
                if (state != VideoPlayerState.Rebuffering) settledState = state
            },
            onVideoSizeKnown = { width, height ->
                videoSize = if (width > 0 && height > 0) IntSize(width, height) else null
            },
            areControlsVisible = chromeState.showsControlPanel,
            onControlsVisibilityChanged = { isVisible ->
                areControlsVisible = isVisible || playbackState.holdsControls
            },
            volume = volume,
            isMuted = isMuted,
            onPlaybackError = { playbackError = it }
        ) }
        // Show the already small thread thumbnail while the player prepares
        // metadata/network. Playback remains paused until the user taps the
        // native controls.
        val posterUrl = entry.previewUrl?.takeIf { it.isNotBlank() && it != entry.url }
        if (posterUrl != null && playbackState.showsPoster) {
            AsyncImage(
                model = ImageRequest.Builder(platformContext)
                    .data(posterUrl)
                    .crossfade(false)
                    .build(),
                imageLoader = imageLoader,
                contentDescription = "動画プレビュー",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (chromeState.isBuffering) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (chromeState.showsError) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "動画を再生できませんでした",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center
                )
                formatVideoPlaybackError(playbackError)?.let { detail ->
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
        if (chromeState.showsCloseButton) {
            ThreadMediaPreviewCloseButton(
                onDismiss = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .fillMaxWidth()
                .onSizeChanged { controlPanelHeightPx = it.height },
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThreadMediaPreviewBottomActions(
                metadata = promptMetadata,
                onShowPost = onShowPost,
                onOpenBrowser = { urlLauncher(entry.url) }
            )
            if (chromeState.showsControlPanel) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = MaterialTheme.shapes.medium,
                    tonalElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        val enabled = isMuted
                                        isMuted = !isMuted
                                    },
                                    colors = IconButtonDefaults.iconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.2f),
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(
                                        imageVector = if (isMuted || volume <= 0f) {
                                            Icons.AutoMirrored.Rounded.VolumeOff
                                        } else {
                                            Icons.AutoMirrored.Rounded.VolumeUp
                                        },
                                        contentDescription = if (isMuted) "ミュート解除" else "ミュート",
                                        tint = Color.White
                                    )
                                }
                                Text(
                                    text = if (isMuted) "ミュート中" else "音量 ${(volume * 100).roundToInt()}%",
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            TextButton(onClick = {
                                volume = 1f
                                isMuted = false
                            }) {
                                Text(
                                    text = "リセット",
                                    color = Color.White
                                )
                            }
                        }
                        ValueSlider(
                            value = volume,
                            onValueChange = {
                                volume = it
                                if (isMuted && it > 0f) {
                                    isMuted = false
                                }
                            },
                            onValueChangeFinished = {
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                            )
                        )
                        if (onSave != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    onClick = {
                                        onSave()
                                    },
                                    enabled = isSaveEnabled && !isSaveInProgress,
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = Color.White,
                                        disabledContentColor = Color.White.copy(alpha = 0.5f)
                                    )
                                ) {
                                    Text(if (isSaveInProgress) "保存中..." else "この動画を保存")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
