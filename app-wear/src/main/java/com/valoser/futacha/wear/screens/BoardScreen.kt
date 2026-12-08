package com.valoser.futacha.wear.screens

import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary

@Composable
internal fun BoardThreadsView(
    board: WatchBoard,
    snapshot: WatchSnapshot,
    nowMillis: Long,
    isPhoneReachable: Boolean?,
    statusMessage: String?,
    onRequestSync: () -> Unit,
    onOpenBoardOnPhone: (WatchBoard) -> Unit,
    onThreadSelected: (WatchThreadSummary) -> Unit
) {
    val threads = snapshot.threads.filter { it.boardId == board.id }
    WearListScreen {
        item { ScreenTitle(board.name) }
        item { CenterText("${threads.size}スレ", maxLines = 1) }
        watchStatusItems(isPhoneReachable = isPhoneReachable, statusMessage = statusMessage)
        item { ActionButton(label = "スマホで板を開く", onClick = { onOpenBoardOnPhone(board) }) }
        item { ActionButton(label = "同期を要求", onClick = onRequestSync) }
        threadSection("スレ", threads, "履歴なし", nowMillis, onThreadSelected)
    }
}
