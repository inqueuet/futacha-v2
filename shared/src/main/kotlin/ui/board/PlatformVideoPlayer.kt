package com.valoser.futacha.shared.ui.board


import com.valoser.futacha.shared.ui.awaitShown
import com.valoser.futacha.shared.util.OwnedResources
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.valoser.futacha.shared.media.source.*
import com.valoser.futacha.shared.media.video.VideoEditPlayback
import com.valoser.futacha.shared.ui.image.LocalOriginalMediaSource
import kotlinx.coroutines.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import android.view.MotionEvent
import android.view.GestureDetector
import android.os.Build
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.datasource.DataSource
import com.valoser.futacha.shared.media.source.AndroidOriginalMediaDataSource
import com.valoser.futacha.shared.media.source.OriginalMediaPlayback
import com.valoser.futacha.shared.media.video.MosaicEffect
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

data class VideoPlaybackOptions(
    val autoPlay: Boolean = false,
    val loop: Boolean = false,
    /** How long the playing video's control panel stays before hiding; 0 keeps it, null is the platform's own (Android). */
    val controlsAutoHideMillis: Int? = null,
    /** The panel's own show/hide is reported through onControlsVisibilityChanged, so the screen's bars follow it (Android). */
    val controlsFollowChrome: Boolean = false,
    /**
     * Android, ふたちゃ only (owner 2026-12-09: standard components): how far the native panel's seekbar top is above
     * the player's bottom edge, in pixels, reported after each layout of the shown panel.
     */
    val onControllerExtentKnown: ((Int) -> Unit)? = null
)

val LocalVideoPlaybackOptions = staticCompositionLocalOf<VideoPlaybackOptions?> { null }


/**
 * What the player does now. A screen asks what it needs from the properties, not by comparing with one state
 * (`PlayerStateArchitectureTest`): "anything but [Ready]" took a playing video waiting a moment for data for a stopped
 * one, and the controls came up over it as if it had been tapped.
 */
enum class VideoPlayerState {
    /** Paused or ended (or not yet asked to play). */
    Idle,

    /** Opening: nothing of the video has been shown yet. */
    Buffering,

    /** Waiting for data after the video was ready once: its picture stays, and it goes on by itself. */
    Rebuffering,

    /** Playing. */
    Ready,
    Error;

    /** Nothing plays, so the controls stay up. Not while [Rebuffering]: the controls stay as they were. */
    val holdsControls: Boolean
        get() = when (this) {
            Idle, Buffering, Error -> true
            Rebuffering, Ready -> false
        }

    /** The spinner is shown. */
    val waitsForData: Boolean
        get() = when (this) {
            Buffering, Rebuffering -> true
            Idle, Ready, Error -> false
        }

    /** The still picture stands in for the video, which has none of its own to show yet. */
    val showsPoster: Boolean
        get() = when (this) {
            Buffering -> true
            Idle, Rebuffering, Ready, Error -> false
        }

    val isPlaying: Boolean
        get() = when (this) {
            Ready -> true
            Idle, Buffering, Rebuffering, Error -> false
        }

    val isFailed: Boolean
        get() = when (this) {
            Error -> true
            Idle, Buffering, Rebuffering, Ready -> false
        }
}

data class VideoMediaInfo(
    val videoCodec: String? = null,
    val codecId: String? = null,
    val profile: String? = null,
    val level: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Float? = null,
    val bitrate: Int? = null,
    val audioCodec: String? = null,
    val sampleRate: Int? = null,
    val channelCount: Int? = null,
    val durationMillis: Long? = null
)

data class VideoPlaybackError(
    val code: String? = null,
    val message: String? = null
)

/**
 * A screen that pages between media provides this; `true` asks for the next page. iOS needs it because
 * the native player takes the touches before Compose sees them. Other platforms' Compose gestures do the work.
 */
val LocalVideoPageSwipe = androidx.compose.runtime.staticCompositionLocalOf<((Boolean) -> Unit)?> { null }

@Composable
fun PlatformVideoPlayer(
    videoUrl: String,
    modifier: Modifier = Modifier,
    onStateChanged: (VideoPlayerState) -> Unit = {},
    onVideoSizeKnown: (width: Int, height: Int) -> Unit = { _, _ -> },
    areControlsVisible: Boolean = true,
    onControlsVisibilityChanged: (Boolean) -> Unit = {},
    volume: Float = 1f,
    isMuted: Boolean = false,
    onMediaInfoKnown: (VideoMediaInfo) -> Unit = {},
    // No default: each place that shows a video decides what a failure to play means there (the video editor's check of
    // an export passed none, and a video that could not play reached no one).
    onPlaybackError: (VideoPlaybackError) -> Unit,
    isActive: Boolean = true,
    fallbackVideoUrls: List<String> = emptyList(),
    onPlaybackSourceChanged: (String) -> Unit = {}
) {
    val source = LocalOriginalMediaSource.current
    key(videoUrl, source, isActive, fallbackVideoUrls) {
        val candidates = remember { videoPlaybackSources(videoUrl, fallbackVideoUrls) }
        var candidateIndex by remember { mutableIntStateOf(0) }
        val currentIndex = candidateIndex
        val currentUrl = candidates[currentIndex]
        LaunchedEffect(currentUrl) { onPlaybackSourceChanged(currentUrl) }
        if (!isActive) Box(modifier)
        else key(currentUrl) {
            var candidateError by remember { mutableStateOf<VideoPlaybackError?>(null) }
            var terminal by remember { mutableStateOf(false) }
            if (terminal) Box(modifier)
            else VideoPlayerContent(currentUrl, source, modifier, { state ->
                if (!terminal && currentIndex == candidateIndex) {
                    if (state == VideoPlayerState.Error) {
                        terminal = true
                        if (currentIndex < candidates.lastIndex) {
                            candidateIndex++
                            onMediaInfoKnown(VideoMediaInfo())
                            onStateChanged(VideoPlayerState.Buffering)
                        } else {
                            candidateError?.let(onPlaybackError)
                            onStateChanged(VideoPlayerState.Error)
                        }
                    } else onStateChanged(state)
                }
            }, onVideoSizeKnown, areControlsVisible, onControlsVisibilityChanged, volume, isMuted,
                onMediaInfoKnown, { candidateError = it })
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun VideoPlayerContent(
    videoUrl: String,
    source: OriginalMediaSource?,
    modifier: Modifier,
    onStateChanged: (VideoPlayerState) -> Unit,
    onVideoSizeKnown: (Int, Int) -> Unit,
    areControlsVisible: Boolean,
    onControlsVisibilityChanged: (Boolean) -> Unit,
    volume: Float,
    isMuted: Boolean,
    onMediaInfoKnown: (VideoMediaInfo) -> Unit,
    onPlaybackError: (VideoPlaybackError) -> Unit
) {
    val unsupported = platformVideoPlaybackCapabilityError(videoUrl)
    if (unsupported != null) {
        UnsupportedVideoPlayerContent(videoUrl, unsupported, modifier, onStateChanged, onPlaybackError)
        return
    }
    var legacy by remember { mutableStateOf(source == null || !isSharedOriginalVideoUrl(videoUrl)) }
    var playback by remember { mutableStateOf<OriginalMediaPlayback?>(null) }
    var alive by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    val stateCallback by rememberUpdatedState(onStateChanged)
    val errorCallback by rememberUpdatedState(onPlaybackError)
    DisposableEffect(Unit) { onDispose { alive = false } }
    LaunchedEffect(Unit) {
        if (legacy) return@LaunchedEffect
        var owned: OriginalMediaPlayback? = null
        try {
            stateCallback(VideoPlayerState.Buffering)
            val prepared = prepareVideoPlaybackResource(videoUrl) {
                requireNotNull(source).acquireForPlayback(originalVideoRequest(videoUrl))
            }
            owned = prepared
            val info = withTimeout(20_000) { prepared.info() }
            prepareVideoPlaybackResource(videoUrl, info) { playback = prepared }
            // Completion registers this very revision for metadata, only if that setting is ON.
            // The native player reads the growing prefix concurrently and owns its own pin.
            prepared.complete().close()
            awaitCancellation()
        } catch (unsupported: UnsupportedVideoPlayback) {
            owned?.rejectAsUnsupported()
            failed = true
            if (alive) {
                errorCallback(unsupported.error)
                stateCallback(VideoPlayerState.Error)
            }
        } catch (_: OriginalMediaCacheUnavailable) {
            // The store's own files cannot be used (not opened, or full): the legacy player fetches.
            legacy = true
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            failed = true
            if (alive) {
                errorCallback(VideoPlaybackError("original_media", "動画データを読み込めませんでした"))
                stateCallback(VideoPlayerState.Error)
            }
        } finally { playback = null; owned?.close() }
    }
    if (legacy || playback != null) {
        NativePlatformVideoPlayer(videoUrl, playback, modifier,
            onStateChanged = { if (alive && !failed) stateCallback(it) },
            onVideoSizeKnown = { w, h -> if (alive && !failed) onVideoSizeKnown(w, h) },
            areControlsVisible = areControlsVisible,
            onControlsVisibilityChanged = { if (alive && !failed) onControlsVisibilityChanged(it) },
            volume = volume, isMuted = isMuted,
            onMediaInfoKnown = { if (alive && !failed) onMediaInfoKnown(it) },
            onPlaybackError = { if (alive && !failed) errorCallback(it) })
    } else Box(modifier)
}

@Composable
internal fun UnsupportedVideoPlayerContent(
    videoUrl: String,
    error: VideoPlaybackError,
    modifier: Modifier,
    onStateChanged: (VideoPlayerState) -> Unit,
    onPlaybackError: (VideoPlaybackError) -> Unit
) {
    LaunchedEffect(videoUrl, error) {
        onPlaybackError(error)
        onStateChanged(VideoPlayerState.Error)
    }
    Box(modifier)
}


/**
 * How long the iOS player status loop may wait before checking again. While
 * loading or playing it polls every 200 ms; once paused or finished with its
 * media info reported it waits up to 2 seconds, and AVPlayer rate / end
 * notifications wake it earlier, so a paused viewer does not poll 5 times a second.
 */
internal fun avPlayerStatusPollDelayMillis(
    state: VideoPlayerState?,
    itemReady: Boolean,
    mediaInfoReported: Boolean
): Long = if (state == VideoPlayerState.Idle && itemReady && mediaInfoReported) 2_000L else 200L

/** The panel's auto-hide time for [autoHideMillis] (null: the platform player's own; 0: never hides). */
@UnstableApi
internal fun videoControllerShowTimeoutMillis(autoHideMillis: Int?): Int =
    autoHideMillis ?: androidx.media3.ui.PlayerControlView.DEFAULT_SHOW_TIMEOUT_MS

@UnstableApi
@Composable
internal fun NativePlatformVideoPlayer(
    videoUrl: String,
    playback: OriginalMediaPlayback?,
    modifier: Modifier,
    onStateChanged: (VideoPlayerState) -> Unit,
    onVideoSizeKnown: (width: Int, height: Int) -> Unit,
    areControlsVisible: Boolean,
    onControlsVisibilityChanged: (Boolean) -> Unit,
    volume: Float,
    isMuted: Boolean,
    onMediaInfoKnown: (VideoMediaInfo) -> Unit,
    onPlaybackError: (VideoPlaybackError) -> Unit,
    editing: VideoEditPlayback? = null
) {
    val options = LocalVideoPlaybackOptions.current ?: VideoPlaybackOptions()
    val context = LocalContext.current
    val currentCallback by rememberUpdatedState(onStateChanged)
    val currentSizeCallback by rememberUpdatedState(onVideoSizeKnown)
    val currentControlsCallback by rememberUpdatedState(onControlsVisibilityChanged)
    val currentMediaInfoCallback by rememberUpdatedState(onMediaInfoKnown)
    val currentErrorCallback by rememberUpdatedState(onPlaybackError)
    var player by remember(context) { mutableStateOf<ExoPlayer?>(null) }
    // What the screen drives: the player, with its audio focus and this app's reading aloud handled (L117).
    var videoAudio by remember(context) { mutableStateOf<AppVideoAudio?>(null) }
    // A hardware decoder that fails while decoding (not at start-up, which the decoder fallback
    // covers) gets one retry with the software decoders from where playback stopped (2026-11-19).
    var softwareRetry by remember(context, videoUrl, playback, editing) { mutableStateOf<SoftwareDecoderRetry?>(null) }

    DisposableEffect(context, videoUrl, playback, editing, softwareRetry != null) {
        // The pins, the player and its audio are owned as each is made: a failure part way closes what was made, and on
        // dispose every one is closed (latest first) even when one before it fails.
        val opened = OwnedResources.open {
            val pin = playback?.retain()?.let { own(it) { pinned -> pinned.close() } }
            editing?.retain()?.let { own(it) { pinned -> pinned.close() } }
            val renderersFactory = DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                .apply {
                    // API 37 emulator images currently expose goldfish hardware decoders that
                    // advertise support but fail while queueing the first buffers. Prefer the
                    // platform software codecs there; physical devices retain hardware decode.
                    if (isAndroidEmulator() || softwareRetry != null) {
                        setMediaCodecSelector(MediaCodecSelector.PREFER_SOFTWARE)
                        forceDisableMediaCodecAsynchronousQueueing()
                    }
                }
            val createdPlayer = own(
                ExoPlayer.Builder(context, renderersFactory)
                    .setMediaSourceFactory(
                        DefaultMediaSourceFactory(
                            if (pin != null) DataSource.Factory { AndroidOriginalMediaDataSource(pin) }
                            else AndroidVideoPlaybackCache.createDataSourceFactory(context)
                        )
                    )
                    // Media3 defaults to an asymmetric 5-second rewind and 15-second
                    // fast-forward.  The reference viewer's gesture is ±10 seconds;
                    // make the visible controller buttons obey that same contract.
                    .setSeekBackIncrementMs(REFERENCE_VIDEO_SEEK_STEP_MILLIS)
                    .setSeekForwardIncrementMs(REFERENCE_VIDEO_SEEK_STEP_MILLIS)
                    .build()
            ) { made -> made.release() }
            val createdAudio = own(AppVideoAudio(createdPlayer, audible = normalizeVideoPlayerVolume(volume, isMuted) > 0f)) { made ->
                made.release()
            }
            createdAudio.player.playWhenReady = options.autoPlay
            createdPlayer to createdAudio
        }
        val (createdPlayer, createdAudio) = opened.value
        player = createdPlayer
        videoAudio = createdAudio
        onDispose {
            if (player === createdPlayer) {
                player = null
            }
            if (videoAudio === createdAudio) videoAudio = null
            opened.resources.close()
        }
    }

    val mediaItem = remember(videoUrl, playback) {
        val extension = videoUrl.substringBefore('#').substringBefore('?').substringAfterLast('.').lowercase()
        MediaItem.fromUri(if (playback == null) videoUrl else "futacha-original://media/asset.$extension")
    }

    // Read when a video is prepared, not a reason to prepare it again (audit 64: changing the setting set the same
    // video up from the start); the new value applies to the next video.
    val currentAutoPlay by rememberUpdatedState(options.autoPlay)
    // Read by the panel's listener, so a change of the setting takes effect on the open player (audit 65).
    val currentFollowChrome by rememberUpdatedState(options.controlsFollowChrome)
    val currentControllerExtent by rememberUpdatedState(options.onControllerExtentKnown)
    val screenShown = com.valoser.futacha.shared.ui.rememberScreenShown()
    LaunchedEffect(mediaItem, player, editing) {
        val activePlayer = player ?: return@LaunchedEffect
        currentCallback(VideoPlayerState.Buffering)
        // The legacy viewer opens a video on its first frame.  Preparing the
        // player must not be interpreted as a request to start playback.
        editing?.let { activePlayer.setVideoEffects(listOf(MosaicEffect(AtomicReference(it.document), it.info.frames.timeAt(0)))) }
        activePlayer.setMediaItem(mediaItem)
        val retry = softwareRetry
        val start = videoStartOf(
            editingStartMs = editing?.let { ((it.startUs - it.info.frames.timeAt(0)).coerceAtLeast(0)) / 1000 },
            retryPositionMs = retry?.positionMs, retryWasPlaying = retry?.wasPlaying,
            autoPlay = currentAutoPlay, screenShown = screenShown.value,
        )
        start.seekMs?.let { activePlayer.seekTo(it) }
        (videoAudio?.player ?: activePlayer).playWhenReady = start.playWhenReady
        activePlayer.prepare()
    }

    LaunchedEffect(player, editing) {
        val preview = editing ?: return@LaunchedEffect
        val activePlayer = player ?: return@LaunchedEffect
        preview.pausePlayer = {
            activePlayer.pause()
            preview.position(activePlayer.currentPosition * 1000 + 999 + preview.info.frames.timeAt(0))
        }
        try {
            while (isActive && preview.isActive) {
                // Not while the screen is stopped (the player is paused then); the preview stays set up for the stop.
                screenShown.awaitShown()
                preview.position(activePlayer.currentPosition * 1000 + 999 + preview.info.frames.timeAt(0))
                if (activePlayer.playbackState == Player.STATE_ENDED) { preview.ended(); break }
                delay(33)
            }
        } finally { preview.pausePlayer = null }
    }

    LaunchedEffect(player, options.loop) {
        player?.repeatMode = if (options.loop && editing == null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    LaunchedEffect(volume, isMuted, player) {
        val normalized = normalizeVideoPlayerVolume(volume, isMuted)
        player?.volume = normalized
        videoAudio?.setAudible(normalized > 0f)
    }

    // Leaving the app must not keep the video and its sound running, as iOS
    // already pauses on didEnterBackground. ON_STOP (not ON_PAUSE) keeps
    // multi-window playback; returning does not resume automatically.
    val appliedControls = remember { AppliedVideoControls() }
    PlatformBackgroundLifecycleEffect {
        val activePlayer = player ?: return@PlatformBackgroundLifecycleEffect
        editing?.pausePlayer?.invoke() ?: activePlayer.pause()
    }

    AndroidView(
        factory = {
            lateinit var targetView: PlayerView
            val doubleTapDetector = GestureDetector(
                context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(event: MotionEvent): Boolean = true

                    override fun onDoubleTap(event: MotionEvent): Boolean {
                        val activePlayer = player ?: return false
                        activePlayer.seekTo(
                            resolveReferenceVideoDoubleTapPosition(
                                currentPositionMillis = activePlayer.currentPosition,
                                durationMillis = activePlayer.duration,
                                tappedRightHalf = event.x >= (targetView.width / 2f)
                            )
                        )
                        currentControlsCallback(true)
                        return true
                    }
                }
            )
            PlayerView(context).apply {
                appliedControls.forget()
                targetView = this
                useController = editing == null
                controllerShowTimeoutMs = videoControllerShowTimeoutMillis(options.controlsAutoHideMillis)
                // Always set; it reports only while the panel follows the bars, read at each change (audit 65).
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                    if (currentFollowChrome) currentControlsCallback(visibility == android.view.View.VISIBLE)
                })
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                this.player = videoAudio?.player ?: player
                setOnTouchListener { _, event ->
                    doubleTapDetector.onTouchEvent(event)
                    if (event.action == MotionEvent.ACTION_DOWN) {
                        currentControlsCallback(true)
                    }
                    false
                }
                addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                    val report = currentControllerExtent ?: return@addOnLayoutChangeListener
                    val seekbar = view.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_progress)
                        ?.takeIf { it.isShown } ?: return@addOnLayoutChangeListener
                    val bounds = android.graphics.Rect()
                    seekbar.getDrawingRect(bounds)
                    (view as android.view.ViewGroup).offsetDescendantRectToMyCoords(seekbar, bounds)
                    report((view.height - bounds.top).coerceAtLeast(0))
                }
            }
        },
        update = { view ->
            // The auto-hide time follows the setting on the open player (audit 65), not only the one it opened with.
            val timeout = videoControllerShowTimeoutMillis(options.controlsAutoHideMillis)
            if (view.controllerShowTimeoutMs != timeout) view.controllerShowTimeoutMs = timeout
            val shown = videoAudio?.player ?: player
            if (view.player !== shown) {
                view.player = shown
                appliedControls.forget()
            }
            when (appliedControls.next(areControlsVisible)) {
                VideoControlsCommand.SHOW -> view.showController()
                VideoControlsCommand.HIDE -> view.hideController()
                VideoControlsCommand.LEAVE -> Unit
            }
        },
        modifier = modifier
    )

    DisposableEffect(player) {
        val activePlayer = player ?: return@DisposableEffect onDispose {}
        var wasReady = false
        val listener = object : Player.Listener {
            // The state and the playing flag are read together once a batch of changes is applied, whatever order
            // their own callbacks would come in. The player's idle comes only through an error, told by onPlayerError.
            override fun onEvents(player: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)) return
                if (player.playbackState == Player.STATE_READY) wasReady = true
                videoPlayerStateOf(player.playbackState, player.isPlaying, wasReady)?.let(currentCallback)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (softwareRetry == null && error.errorCode in RETRYABLE_DECODER_ERRORS) {
                    softwareRetry = SoftwareDecoderRetry(
                        positionMs = activePlayer.currentPosition.coerceAtLeast(0L),
                        wasPlaying = activePlayer.playWhenReady
                    )
                    currentCallback(VideoPlayerState.Buffering)
                    return
                }
                currentErrorCallback(
                    VideoPlaybackError(
                        code = "${error.errorCodeName} (${error.errorCode})",
                        message = error.message ?: error.cause?.message
                    )
                )
                currentCallback(VideoPlayerState.Error)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                currentSizeCallback(videoSize.width, videoSize.height)
                currentMediaInfoCallback(activePlayer.toVideoMediaInfo())
            }

            override fun onTracksChanged(tracks: Tracks) {
                currentMediaInfoCallback(activePlayer.toVideoMediaInfo())
            }
        }
        activePlayer.addListener(listener)
        onDispose {
            activePlayer.removeListener(listener)
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun ExoPlayer.toVideoMediaInfo(): VideoMediaInfo {
    val video = videoFormat
    val audio = audioFormat
    val profileLevel = parseVideoCodecProfileLevel(video?.codecs)
    return VideoMediaInfo(
        videoCodec = video?.sampleMimeType,
        codecId = video?.codecs,
        profile = profileLevel.profile,
        level = profileLevel.level,
        width = video?.width?.takeIf { it > 0 },
        height = video?.height?.takeIf { it > 0 },
        frameRate = video?.frameRate?.takeIf { it > 0f },
        bitrate = video?.bitrate?.takeIf { it > 0 },
        audioCodec = audio?.sampleMimeType,
        sampleRate = audio?.sampleRate?.takeIf { it > 0 },
        channelCount = audio?.channelCount?.takeIf { it > 0 },
        durationMillis = duration.takeIf { it != C.TIME_UNSET && it >= 0L }
    )
}

private fun isAndroidEmulator(): Boolean {
    val fingerprint = Build.FINGERPRINT.lowercase()
    val model = Build.MODEL.lowercase()
    val product = Build.PRODUCT.lowercase()
    return fingerprint.startsWith("generic") ||
        fingerprint.contains("emulator") ||
        model.contains("sdk_gphone") ||
        model.contains("emulator") ||
        product.contains("sdk_gphone")
}

private class SoftwareDecoderRetry(val positionMs: Long, val wasPlaying: Boolean)

/** Where a (re)built player starts, and whether it plays. */
internal data class VideoStart(val seekMs: Long?, val playWhenReady: Boolean)

/**
 * The start of a player, built first or again after its decoder failed. A rebuilt one starts where the one it replaces
 * was and plays only when that one did (a paused video restarted with sound because auto-play was on; an edit preview
 * went back to where it began and played, even after the person or the stopped screen had paused it). A first start
 * opens an edit preview where it was asked and plays it, and a video by the auto-play setting. Nothing plays while the
 * screen is stopped (it does not resume by itself on return).
 */
internal fun videoStartOf(editingStartMs: Long?, retryPositionMs: Long?, retryWasPlaying: Boolean?, autoPlay: Boolean,
    screenShown: Boolean): VideoStart = VideoStart(
    seekMs = retryPositionMs ?: editingStartMs,
    playWhenReady = screenShown && (retryWasPlaying ?: (editingStartMs != null || autoPlay)),
)

private val RETRYABLE_DECODER_ERRORS = setOf(
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
)

/** Whether a player with no [LocalVideoPlaybackOptions] starts by itself (the desktop does). */
internal val platformVideoAutoPlayByDefault: Boolean = false
