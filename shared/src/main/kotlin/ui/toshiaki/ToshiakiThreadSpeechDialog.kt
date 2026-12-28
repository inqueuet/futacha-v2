package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import kotlin.math.roundToInt

@Composable
internal fun ToshiakiThreadSpeechDialog(
    post: ClassicPostSnapshot?,
    message: String?,
    fontSize: Int,
    currentIndex: Int,
    postCount: Int,
    playing: Boolean,
    onSeek: (Int) -> Unit,
    onSeekToVisible: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onDismiss: () -> Unit,
    follow: Boolean = false,
    showThumbnails: Boolean = false,
    onFollowChange: (Boolean) -> Unit = {},
    onThumbnailsChange: (Boolean) -> Unit = {},
    onHide: () -> Unit = {}
) {
    val lastIndex = (postCount - 1).coerceAtLeast(0)
    var seekPosition by remember(currentIndex, postCount) { mutableFloatStateOf(currentIndex.coerceIn(0, lastIndex).toFloat()) }
    FutachaAppLockAwareWindow { AlertDialog(
        modifier = Modifier.testTag("compat-thread-speech-dialog"),
        onDismissRequest = onDismiss,
        title = { Text("読み上げ") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                // The controls in as few rows as fit, each as tall as before to press: the rest is for the picture and the body.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onSeek(currentIndex - 1) }, enabled = currentIndex > 0) { Text("前のレス") }
                    Text("${if (postCount == 0) 0 else seekPosition.roundToInt() + 1} / $postCount レス",
                        Modifier.weight(1f), textAlign = TextAlign.Center)
                    TextButton(onClick = { onSeek(currentIndex + 1) }, enabled = currentIndex < lastIndex) { Text("次のレス") }
                }
                Slider(
                    value = seekPosition,
                    onValueChange = { seekPosition = it },
                    onValueChangeFinished = { onSeek(seekPosition.roundToInt()) },
                    valueRange = 0f..lastIndex.coerceAtLeast(1).toFloat(),
                    enabled = postCount > 1,
                    modifier = Modifier.testTag("compat-speech-position")
                )
                FlowRow {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(follow, onFollowChange, Modifier.toshiakiControlLabel("読み上げ中のレスへ追従"))
                        Text("レスへ追従", Modifier.toshiakiLabelReadByControl())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(showThumbnails, onThumbnailsChange, Modifier.toshiakiControlLabel("サムネイルを表示"))
                        Text("サムネイル", Modifier.toshiakiLabelReadByControl())
                    }
                }
                FlowRow {
                    TextButton(onClick = onHide) { Text("本文を見ながら続ける") }
                    TextButton(onClick = onSeekToVisible, enabled = postCount > 0) { Text("表示中のレスから") }
                }
                message?.let { Text(it, modifier = Modifier.testTag("compat-speech-status")) }
                post?.let {
                    Text(it.toshiakiSpeechHeader(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = (fontSize - 2).coerceAtLeast(8).sp)
                    if (showThumbnails && !it.thumbnailUrl.isNullOrBlank()) coil3.compose.AsyncImage(
                        model = it.thumbnailUrl, imageLoader = com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader.current,
                        contentDescription = "読み上げ中のレスの添付画像", modifier = Modifier.size(120.dp))
                    Text(postBodyHtmlFor(it.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText(), fontSize = fontSize.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = if (playing) onPause else onPlay, enabled = postCount > 0) {
                Text(if (playing) "一時停止" else "再開")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("停止して閉じる") } }
    ) }
}

private fun ClassicPostSnapshot.toshiakiSpeechHeader(): String = buildString {
    subject?.takeIf(String::isNotBlank)?.let { append(it).append(' ') }
    author?.takeIf(String::isNotBlank)?.let { append(it).append(' ') }
    mail?.takeIf(String::isNotBlank)?.let { append('[').append(it).append("] ") }
    append(timestamp)
    if (isNotEmpty()) append(' ')
    append("No.").append(postNo)
    posterId?.takeIf(String::isNotBlank)?.let { identity ->
        append(' ')
        if (identity.startsWith("ID:") || identity.startsWith("IP:")) append(identity)
        else append("ID:").append(identity)
    }
}

internal fun toshiakiReadAloudReloadTimer(remainingSeconds: Int): String =
    "自動リロードまで${remainingSeconds.coerceAtLeast(0)}秒"
