package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.ui.board.PlatformVideoPlayer
import com.valoser.futacha.shared.ui.board.VideoPlaybackError
import com.valoser.futacha.shared.ui.board.VideoPlayerState
import com.valoser.futacha.shared.ui.board.formatVideoPlaybackError
import com.valoser.futacha.shared.ui.privacy.PrivacyVideoOverlay
import kotlin.math.roundToInt

/** ビューアの動画の音。ビューアを開いている間は、次の動画へ移っても同じ（最初は端末の音量どおりの100%）。 */
internal data class FtutterViewerSound(val volume: Float = 1f, val muted: Boolean = false) {
    val isSilent: Boolean get() = muted || volume <= 0f

    /** 動かした時は、消音も解く（0まで下げた時は、消音のままにする必要が無い）。 */
    fun at(volume: Float): FtutterViewerSound = FtutterViewerSound(volume.coerceIn(0f, 1f), muted = false)

    /** 消音の切り替え。音量0のまま戻しても聞こえないので、その時は100%にする。 */
    fun toggled(): FtutterViewerSound = if (isSilent) FtutterViewerSound(if (volume <= 0f) 1f else volume, muted = false) else copy(muted = true)
}

/** 下のバーの「音量」で出す行：消音の切り替えと、0〜100%のつまみ（このアプリの追加。利用者の依頼）。 */
@Composable
internal fun FtutterViewerSoundRow(sound: FtutterViewerSound, onChange: (FtutterViewerSound) -> Unit) {
    val colors = LocalFtutterColors.current
    Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 16.dp).testTag("ftutter-viewer-sound"), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onChange(sound.toggled()) }, modifier = Modifier.testTag("ftutter-viewer-mute")) {
            Icon(ftutterSoundIcon(sound), contentDescription = if (sound.isSilent) "音を出す" else "消音", tint = colors.onToolBar)
        }
        Slider(
            value = if (sound.muted) 0f else sound.volume,
            onValueChange = { onChange(sound.at(it)) },
            colors = SliderDefaults.colors(thumbColor = colors.highlight, activeTrackColor = colors.highlight, inactiveTrackColor = colors.outline),
            modifier = Modifier.weight(1f).semantics { contentDescription = "音量" }.testTag("ftutter-viewer-volume")
        )
        Text(if (sound.muted) "消音" else "${(sound.volume * 100).roundToInt()}%", color = colors.onToolBar, fontSize = 13.sp,
            textAlign = TextAlign.End, modifier = Modifier.width(48.dp))
    }
}

internal fun ftutterSoundIcon(sound: FtutterViewerSound) =
    if (sound.isSilent) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp

/** Same player/options as the other modes; status belongs to this URL's active player lifetime. */
@Composable
internal fun FtutterViewerVideoPage(
    videoUrl: String,
    isActive: Boolean,
    privacyAlpha: Float,
    sound: FtutterViewerSound,
    onOpenBrowser: (String) -> Unit
) {
    var state by remember(videoUrl, isActive) { mutableStateOf(VideoPlayerState.Buffering) }
    var error by remember(videoUrl, isActive) { mutableStateOf<VideoPlaybackError?>(null) }
    Box(Modifier.fillMaxSize()) {
        PlatformVideoPlayer(
            videoUrl = videoUrl,
            isActive = isActive,
            modifier = Modifier.fillMaxSize().testTag("ftutter-viewer-video"),
            onStateChanged = { next ->
                state = next
                if (!next.isFailed) error = null
            },
            onPlaybackError = { error = it },
            volume = sound.volume,
            isMuted = sound.muted
        )
        PrivacyVideoOverlay(legacyContentAlpha = privacyAlpha)
        if (isActive && state.waitsForData) {
            Column(
                Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .7f)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.testTag("ftutter-viewer-video-spinner"))
                Text("動画を読み込み中", color = Color.White)
            }
        }
        if (isActive && state.isFailed) {
            Column(
                Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 480.dp)
                    .background(Color.Black.copy(alpha = .85f)).verticalScroll(rememberScrollState())
                    .padding(16.dp).testTag("ftutter-viewer-video-error"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("動画を再生できませんでした", color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
                formatVideoPlaybackError(error)?.let { detail ->
                    Text(detail, color = Color.White, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
                TextButton(
                    onClick = { onOpenBrowser(videoUrl) },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                    modifier = Modifier.testTag("ftutter-viewer-video-open-external")
                ) { Text("ブラウザで開く") }
            }
        }
    }
}
