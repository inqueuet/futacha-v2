package com.valoser.futacha.wear.screens

import com.valoser.futacha.wear.NotificationAskState
import androidx.compose.runtime.Composable
import androidx.wear.compose.foundation.lazy.items
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary

@Composable
internal fun HomeView(
    snapshot: WatchSnapshot,
    nowMillis: Long,
    isPhoneReachable: Boolean?,
    statusMessage: String?,
    onBoardSelected: (WatchBoard) -> Unit,
    onThreadSelected: (WatchThreadSummary) -> Unit,
    onRefresh: () -> Unit,
    onRequestSync: () -> Unit,
    notificationAsk: NotificationAskState? = null,
    onOpenWatchList: () -> Unit = {},
) {
    val watchMatches = snapshot.threads.filter { it.isWatchWordMatch }
    val unreadThreads = snapshot.threads.filter { it.newReplyCount > 0 }
    val activeReadAloudThread = snapshot.threads.firstOrNull { it.freshReadAloudStatus(nowMillis) != null }
    val syncLabel = buildSnapshotSyncLabel(snapshot.generatedAtMillis, nowMillis)
    WearListScreen {
        item { ScreenTitle("futacha") }
        item { CenterText("新着 ${snapshot.unreadTotal} / 監視 ${snapshot.watchMatchTotal}", maxLines = 2) }
        item { CenterText("$syncLabel / ${snapshot.boards.size}板 / ${snapshot.threads.size}スレ") }
        watchStatusItems(isPhoneReachable = isPhoneReachable, statusMessage = statusMessage)
        notificationAskItems(notificationAsk)
        item { ActionButton(label = "スマホで更新", onClick = onRefresh) }
        item { ActionButton(label = "同期を要求", onClick = onRequestSync) }
        // Only a phone that sends the list takes its deletes; an older one sends none and the button is not there.
        snapshot.watchList?.let { list -> item { ActionButton(label = watchListButtonLabel(list), onClick = onOpenWatchList) } }
        activeReadAloudThread?.let { thread ->
            item { SectionTitle("読み上げ中") }
            item { ThreadRow(thread = thread, nowMillis = nowMillis, onClick = { onThreadSelected(thread) }) }
        }
        item { SectionTitle("板") }
        if (snapshot.boards.isEmpty()) {
            item { MutedText("板なし") }
        } else {
            items(snapshot.boards) { board ->
                BoardRow(
                    board = board,
                    threadCount = snapshot.threads.count { it.boardId == board.id },
                    unreadCount = snapshot.threads.count { it.boardId == board.id && it.newReplyCount > 0 },
                    onClick = { onBoardSelected(board) }
                )
            }
        }
        threadSection("スレ", snapshot.threads, "履歴なし", nowMillis, onThreadSelected)
        threadSection("監視", watchMatches.take(3), "一致なし", nowMillis, onThreadSelected)
        threadSection("新着", unreadThreads.take(5), "新着なし", nowMillis, onThreadSelected)
    }
}

internal fun androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope.threadSection(
    title: String,
    threads: List<WatchThreadSummary>,
    emptyLabel: String,
    nowMillis: Long,
    onThreadSelected: (WatchThreadSummary) -> Unit
) {
    item { SectionTitle(title) }
    if (threads.isEmpty()) {
        item { MutedText(emptyLabel) }
    } else {
        items(threads) { thread ->
            ThreadRow(thread = thread, nowMillis = nowMillis, onClick = { onThreadSelected(thread) })
        }
    }
}
