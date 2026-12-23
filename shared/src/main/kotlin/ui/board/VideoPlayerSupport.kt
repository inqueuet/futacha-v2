package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.cutText



/** The viewer opens media ready for a deliberate user tap, never autoplaying. */
internal const val FUTACHA_VIDEO_PREVIEW_AUTOPLAY: Boolean = false

/** Keep the visible transport buttons and double-tap gesture on the same interval. */
internal const val REFERENCE_VIDEO_SEEK_STEP_MILLIS: Long = 10_000L

internal fun resolveReferenceVideoDoubleTapPosition(
    currentPositionMillis: Long,
    durationMillis: Long,
    tappedRightHalf: Boolean
): Long {
    val upperBound = durationMillis.takeIf { it >= 0L } ?: Long.MAX_VALUE
    val current = currentPositionMillis.coerceIn(0L, upperBound)
    return if (tappedRightHalf) {
        // Difference-based clamping also avoids overflowing Long for a live
        // stream whose duration is not known yet.
        if (upperBound - current < REFERENCE_VIDEO_SEEK_STEP_MILLIS) upperBound
        else current + REFERENCE_VIDEO_SEEK_STEP_MILLIS
    } else {
        (current - REFERENCE_VIDEO_SEEK_STEP_MILLIS).coerceAtLeast(0L)
    }
}

internal data class VideoPreviewChromeState(
    val isBuffering: Boolean,
    val showsError: Boolean,
    val showsCloseButton: Boolean,
    val showsControlPanel: Boolean
)

internal data class VideoPlayerWebSyncState(
    val isMuted: Boolean,
    val volume: Float,
    val areControlsVisible: Boolean,
    /** The mode's loop option (ふたったー風). Other modes leave it off, as the page's default. */
    val loop: Boolean = false
)

/**
 * The player's state from its playback state and whether it plays, read together (Media3's `onEvents`, after every
 * change of one batch is applied). Null for the player's own idle: it comes there only through an error, which the error
 * callback tells (or retries). Before, each of the two callbacks decided alone: a playing video that ran out of buffer
 * was told Buffering and then Idle by the playing flag that came after it, and the spinner went away while it waited.
 *
 * [wasReady]: this player was ready before, so a wait for data is [VideoPlayerState.Rebuffering] (a slow line, a loop's
 * start, a seek), not the video opening.
 */
internal fun videoPlayerStateOf(playbackState: Int, isPlaying: Boolean, wasReady: Boolean): VideoPlayerState? = when (playbackState) {
    androidx.media3.common.Player.STATE_BUFFERING -> if (wasReady) VideoPlayerState.Rebuffering else VideoPlayerState.Buffering
    androidx.media3.common.Player.STATE_READY -> if (isPlaying) VideoPlayerState.Ready else VideoPlayerState.Idle
    androidx.media3.common.Player.STATE_ENDED -> VideoPlayerState.Idle
    else -> null
}

/** What [AppliedVideoControls] asks of the player's own panel. */
internal enum class VideoControlsCommand { SHOW, HIDE, LEAVE }

/**
 * The controls' visibility last put on the player's panel, so it is put there once per change. It was put at every
 * recomposition (a state told, a size learnt, a volume moved): a panel that had hidden itself came up again as if the
 * video had been tapped, and one that was up started its time to hide over.
 */
internal class AppliedVideoControls {
    private var applied: Boolean? = null

    /** The panel is another one, or shows another player: the next [next] puts the visibility on it whatever it was. */
    fun forget() { applied = null }

    fun next(visible: Boolean): VideoControlsCommand {
        if (visible == applied) return VideoControlsCommand.LEAVE
        applied = visible
        return if (visible) VideoControlsCommand.SHOW else VideoControlsCommand.HIDE
    }
}

/**
 * A screen's own flag for the controls after the player told [next]. [settled] is the last state told that was not
 * [VideoPlayerState.Rebuffering]. The controls go away as playing begins and come up as it stops; a wait for data in
 * between, and going on after it, leave them as they were (also when the person has just opened them).
 */
internal fun videoControlsAfter(visible: Boolean, settled: VideoPlayerState, next: VideoPlayerState): Boolean = when (next) {
    VideoPlayerState.Idle, VideoPlayerState.Buffering, VideoPlayerState.Error -> true
    VideoPlayerState.Rebuffering -> visible
    VideoPlayerState.Ready -> visible && settled == VideoPlayerState.Ready
}

internal fun normalizeVideoPlayerVolume(
    volume: Float,
    isMuted: Boolean
): Float = if (isMuted) 0f else volume.coerceIn(0f, 1f)

internal fun resolveVideoPlayerWebSyncState(
    volume: Float,
    isMuted: Boolean,
    areControlsVisible: Boolean,
    loop: Boolean = false
): VideoPlayerWebSyncState = VideoPlayerWebSyncState(
    isMuted = isMuted,
    volume = normalizeVideoPlayerVolume(volume, isMuted),
    areControlsVisible = areControlsVisible,
    loop = loop
)

internal const val WEB_VIDEO_SYNC_APPLIED_RESULT = "applied"

/** The script that keeps the embedded (WKWebView) player in step with the screen's controls and the loop option. */
internal fun buildWebVideoSyncJavaScript(state: VideoPlayerWebSyncState): String = """
    (function(){
        var v=document.querySelector('video');
        if(!v){return 'missing';}
        v.muted=${state.isMuted};
        v.volume=${state.volume};
        v.controls=${state.areControlsVisible};
        v.loop=${state.loop};
        return '$WEB_VIDEO_SYNC_APPLIED_RESULT';
    })()
""".trimIndent()

/**
 * Run once when the embedded page has loaded (L116): the loop option, and play() only when the mode asks to play
 * automatically (ふたったー風's setting; other modes never pass it, so their videos still wait for the user).
 */
internal fun buildWebVideoStartJavaScript(loop: Boolean, autoPlay: Boolean): String = """
    (function(){
        var v=document.querySelector('video');
        if(!v){return 'missing';}
        v.loop=$loop;
        ${if (autoPlay) "var p=v.play(); if(p&&p.catch){p.catch(function(){});}" else ""}
        return '$WEB_VIDEO_SYNC_APPLIED_RESULT';
    })()
""".trimIndent()

internal fun shouldApplyVideoPlayerWebSyncState(
    appliedState: VideoPlayerWebSyncState?,
    pendingState: VideoPlayerWebSyncState?,
    nextState: VideoPlayerWebSyncState
): Boolean {
    return nextState != appliedState && nextState != pendingState
}

internal fun resolveVideoPreviewChromeState(
    playbackState: VideoPlayerState,
    controlsVisible: Boolean = playbackState.holdsControls
): VideoPreviewChromeState {
    val isBuffering = playbackState.waitsForData
    val showsError = playbackState.isFailed
    val showsPlaybackChrome = playbackState.holdsControls || controlsVisible
    return VideoPreviewChromeState(
        isBuffering = isBuffering,
        showsError = showsError,
        showsCloseButton = showsPlaybackChrome,
        showsControlPanel = showsPlaybackChrome
    )
}

internal fun extractVideoUrlExtension(videoUrl: String): String =
    parseMediaUrlInfo(videoUrl)?.extension.orEmpty()

internal enum class IosVideoPlaybackBackend {
    AV_PLAYER,
    WEB_VIEW
}

/** AVPlayer handles Apple-native containers; WebM keeps the established WKWebView path. */
internal fun resolveIosVideoPlaybackBackend(videoUrl: String): IosVideoPlaybackBackend =
    when (extractVideoUrlExtension(videoUrl)) {
        "mp4", "m4v", "mov" -> IosVideoPlaybackBackend.AV_PLAYER
        else -> IosVideoPlaybackBackend.WEB_VIEW
    }

internal fun formatVideoPlaybackError(error: VideoPlaybackError?): String? {
    if (error == null) return null
    val code = error.code.orEmpty().trim().cutText(80)
    val message = error.message.orEmpty()
        .replace('\n', ' ')
        .replace('\r', ' ')
        .trim()
        .cutText(180)
    return listOfNotNull(
        code.takeIf(String::isNotBlank)?.let { "エラー: $it" },
        message.takeIf(String::isNotBlank)
    ).joinToString(" / ").ifBlank { null }
}

internal fun formatVideoMediaInfoLines(info: VideoMediaInfo): List<String> = buildList {
    info.videoCodec?.let { add("映像コーデック: $it") }
    info.codecId?.let { add("Codec ID: $it") }
    info.profile?.let { add("Profile: $it") }
    info.level?.let { add("Level: $it") }
    if (info.width != null && info.height != null) add("解像度: ${info.width} × ${info.height}")
    info.frameRate?.let { add("フレームレート: ${it.toInt()} fps") }
    info.bitrate?.let { add("ビットレート: ${it / 1_000} kbps") }
    info.audioCodec?.let { add("音声コーデック: $it") }
    info.sampleRate?.let { add("サンプルレート: ${it} Hz") }
    info.channelCount?.let { add("チャンネル数: $it") }
    info.durationMillis?.let { add("長さ: ${it / 1_000.0} 秒") }
}

internal data class VideoCodecProfileLevel(val profile: String?, val level: String?)

internal fun parseVideoCodecProfileLevel(codecId: String?): VideoCodecProfileLevel {
    val codec = codecId?.substringBefore(',')?.trim().orEmpty()
    val parts = codec.split('.')
    return when (parts.firstOrNull()?.lowercase()) {
        "avc1", "avc2" -> {
            val hex = parts.getOrNull(1).orEmpty()
            val profileCode = hex.cutText(2).toIntOrNull(16)
            val levelCode = hex.drop(4).cutText(2).toIntOrNull(16)
            VideoCodecProfileLevel(
                profile = when (profileCode) {
                    0x42 -> "Baseline"
                    0x4D -> "Main"
                    0x58 -> "Extended"
                    0x64 -> "High"
                    0x6E -> "High 10"
                    0x7A -> "High 4:2:2"
                    0xF4 -> "High 4:4:4"
                    else -> profileCode?.toString()
                },
                level = levelCode?.let { "${it / 10}.${it % 10}" }
            )
        }
        "vp09" -> VideoCodecProfileLevel(
            profile = parts.getOrNull(1)?.toIntOrNull()?.toString(),
            level = parts.getOrNull(2)?.toIntOrNull()?.let { "${it / 10}.${it % 10}" }
        )
        "hvc1", "hev1" -> VideoCodecProfileLevel(
            profile = parts.getOrNull(1),
            level = parts.firstOrNull { it.startsWith("L", true) || it.startsWith("H", true) }
                ?.drop(1)
                ?.toIntOrNull()
                ?.let { "${it / 30}.${(it % 30) / 3}" }
        )
        else -> VideoCodecProfileLevel(profile = null, level = null)
    }
}
