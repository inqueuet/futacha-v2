package com.valoser.futacha.shared.ui.media

import com.valoser.futacha.shared.util.cleanUpBestEffort
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.valoser.futacha.shared.media.video.*
import com.valoser.futacha.shared.ui.board.*
import kotlinx.coroutines.*

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun EditedVideoPreview(source: VideoEditSource, playback: VideoEditPlayback, modifier: Modifier,
    onState: (VideoPlayerState) -> Unit, onError: (String) -> Unit) {
    var ready by remember(playback) { mutableStateOf(false) }
    val error by rememberUpdatedState(onError)
    DisposableEffect(playback) { onDispose { playback.close() } }
    LaunchedEffect(source, playback) {
        try {
            source.useFile {
                ready = true
                try { awaitCancellation() }
                finally { cleanUpBestEffort("the preview player") { playback.close(); playback.awaitReleased() } }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error(failure.message ?: "編集プレビューを開けません") }
        finally { ready = false }
    }
    if (!ready) Box(modifier) else NativePlatformVideoPlayer(
        videoUrl = com.valoser.futacha.shared.media.localMediaFileUri(source.path), playback = null, modifier = modifier,
        onStateChanged = { if (playback.isActive) {
            if (it.isFailed) error("編集プレビューを再生できません。コマ表示へ戻ります。") else onState(it)
        } },
        onVideoSizeKnown = { _, _ -> }, areControlsVisible = false, onControlsVisibilityChanged = {},
        volume = 1f, isMuted = false, onMediaInfoKnown = {},
        onPlaybackError = { if (playback.isActive) error(it.message ?: "編集プレビューを再生できません") }, editing = playback)
}
