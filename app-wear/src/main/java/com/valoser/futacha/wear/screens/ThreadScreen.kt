package com.valoser.futacha.wear.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource
import androidx.wear.compose.material3.Icon
import com.valoser.futacha.wear.R
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalIconButton
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.whatIsReadHidden

@Composable
internal fun ThreadDetailView(
    thread: WatchThreadSummary,
    nowMillis: Long,
    isPhoneReachable: Boolean?,
    statusMessage: String?,
    onRequestSync: () -> Unit,
    onOpenThreadOnPhone: (WatchThreadSummary) -> Unit,
    onStartReadAloudOnPhone: (WatchThreadSummary) -> Unit,
    onPauseReadAloudOnPhone: (WatchThreadSummary) -> Unit,
    onStopReadAloudOnPhone: (WatchThreadSummary) -> Unit,
    onNextReadAloudOnPhone: (WatchThreadSummary) -> Unit,
    onPreviousReadAloudOnPhone: (WatchThreadSummary) -> Unit,
    /** Marks the replies read; offered only while what is read is hidden (opening the thread then marks nothing). */
    onMarkRead: (WatchThreadSummary) -> Unit,
) {
    val readAloudStatus = thread.freshReadAloudStatus(nowMillis)
    val isSpeaking = readAloudStatus?.state == WatchReadAloudPlaybackState.Speaking
    WearListScreen(
        // Play and pause share the edge button: pause while the phone is reading, play otherwise.
        edgeButton = {
            EdgeButton(
                onClick = {
                    if (isSpeaking) onPauseReadAloudOnPhone(thread) else onStartReadAloudOnPhone(thread)
                }
            ) {
                // The edge button is narrow at the round edge: an icon only, the label is for TalkBack.
                Icon(
                    painter = painterResource(if (isSpeaking) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = if (isSpeaking) "一時停止" else "読み上げ"
                )
            }
        }
    ) {
        item { ScreenTitle(thread.title) }
        item { CenterText("レス ${thread.replyCount} / 新着 ${thread.newReplyCount}", maxLines = 1) }
        item { CenterText(thread.boardName, maxLines = 1) }
        watchStatusItems(isPhoneReachable = isPhoneReachable, statusMessage = statusMessage)
        readAloudStatus?.let { status ->
            item { CenterText(status.label(), color = ReadAloudColor) }
        }
        item {
            // Three equal 48dp buttons (the minimum touch target) with tight spacing fit inside
            // the circle on small round screens; the row shrinks at the edges like the other items.
            Row(
                modifier = transformingItemModifier(),
                horizontalArrangement = Arrangement.spacedBy(READ_ALOUD_BUTTON_SPACING, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReadAloudIconButton(R.drawable.ic_skip_previous, "前へ") { onPreviousReadAloudOnPhone(thread) }
                ReadAloudIconButton(R.drawable.ic_stop, "停止") { onStopReadAloudOnPhone(thread) }
                ReadAloudIconButton(R.drawable.ic_skip_next, "次へ") { onNextReadAloudOnPhone(thread) }
            }
        }
        if (thread.whatIsReadHidden) item { ActionButton(label = "既読にする", onClick = { onMarkRead(thread) }) }
        item { ActionButton(label = "スマホで開く", onClick = { onOpenThreadOnPhone(thread) }) }
        item { ActionButton(label = "同期を要求", onClick = onRequestSync) }
        item { SectionTitle("プレビュー") }
        if (thread.previewPosts.isEmpty()) {
            item { MutedText("保存済みプレビューなし") }
        } else {
            items(thread.previewPosts) { post -> PreviewPostRow(post) }
        }
    }
}

internal val READ_ALOUD_BUTTON_SIZE = 48.dp
internal val READ_ALOUD_BUTTON_SPACING = 6.dp

@Composable
private fun ReadAloudIconButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = Modifier.size(READ_ALOUD_BUTTON_SIZE)
    ) {
        Icon(painter = painterResource(icon), contentDescription = description)
    }
}
