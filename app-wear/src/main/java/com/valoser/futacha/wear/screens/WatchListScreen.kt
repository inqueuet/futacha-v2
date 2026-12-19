package com.valoser.futacha.wear.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.watch.WatchList
import com.valoser.futacha.shared.watch.WatchListItem
import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.wear.sync.PendingWatchListRemoval
import com.valoser.futacha.wear.sync.items

internal const val WATCH_LIST_TITLE = "監視の一覧"
internal const val WATCH_LIST_HIDDEN_NOTICE = "スマホのアプリにロックが掛かっている間は、一覧を出しません"

/** The label of the home screen's button to the list: how many each heading holds on the phone. */
internal fun watchListButtonLabel(list: WatchList): String =
    "$WATCH_LIST_TITLE（監視ワード ${list.watchWordMatchTotal} / 巡回 ${list.patrolTotal}）"

private const val WATCH_LIST_REMOVE_LABEL_TITLE_CHARS = 16

/** The delete's label: says which item it removes (a screen reader reads the button alone). */
internal fun watchListRemoveLabel(item: WatchListItem): String = "消す：${item.title.ifBlank { "題名なし" }.cutText(WATCH_LIST_REMOVE_LABEL_TITLE_CHARS)}"

/**
 * The delete's name for a screen reader, which reads the button alone: the whole title, the board and the thread's
 * number, so two items with the same title's start, or with none, are told apart. Before, it was the shown label, the
 * title's first 16 units.
 */
internal fun watchListRemoveSpokenLabel(item: WatchListItem): String =
    listOf("消す：${item.title.ifBlank { "題名なし" }}", item.boardName, "No.${item.threadId}").filter { it.isNotBlank() }.joinToString("、")

/** What one heading says under its items when the phone holds more than were sent. */
internal fun watchListMoreLabel(sent: Int, total: Int): String? = (total - sent).takeIf { it > 0 }?.let { "ほか $it 件はスマホで見てください" }

/**
 * What a heading with no row says: "なし" only when the phone has none. A heading whose items were all left out (an address
 * too long to send, the size limit) has a total and says to look on the phone; before, it said "なし".
 */
internal fun watchListEmptyLabel(total: Int): String = if (total > 0) "$total 件はスマホで見てください" else "なし"

/**
 * What the phone watches: ふたちゃ's watch-word matches and the patrol's results, each with "スマホで開く" (the row) and a
 * delete. A delete waits for the phone's answer with the row marked; the row goes once a list from the phone leaves it out.
 */
@Composable
internal fun WatchListView(
    list: WatchList,
    removing: List<PendingWatchListRemoval>,
    isPhoneReachable: Boolean?,
    statusMessage: String?,
    onOpenOnPhone: (WatchListItem) -> Unit,
    onRemove: (WatchListKind, WatchListItem) -> Unit,
    onRequestSync: () -> Unit,
) {
    WearListScreen {
        item { ScreenTitle(WATCH_LIST_TITLE) }
        watchStatusItems(isPhoneReachable = isPhoneReachable, statusMessage = statusMessage)
        item { ActionButton(label = "最新の一覧を要求", onClick = onRequestSync) }
        if (list.titlesHidden) {
            item { CenterText(WATCH_LIST_HIDDEN_NOTICE, maxLines = 3) }
            item { CenterText("監視ワード ${list.watchWordMatchTotal} / 巡回 ${list.patrolTotal}") }
        } else {
            for ((kind, heading, total) in listOf(
                Triple(WatchListKind.WatchWordMatch, "監視ワード", list.watchWordMatchTotal),
                Triple(WatchListKind.Patrol, "巡回", list.patrolTotal),
            )) {
                watchListSection(kind, heading, list.items(kind), total, removing, onOpenOnPhone, onRemove)
            }
        }
    }
}

private fun TransformingLazyColumnScope.watchListSection(
    kind: WatchListKind,
    heading: String,
    items: List<WatchListItem>,
    total: Int,
    removing: List<PendingWatchListRemoval>,
    onOpenOnPhone: (WatchListItem) -> Unit,
    onRemove: (WatchListKind, WatchListItem) -> Unit,
) {
    item { SectionTitle(heading) }
    if (items.isEmpty()) {
        item { MutedText(watchListEmptyLabel(total)) }
        return
    }
    // Each row, then its delete right under it (hidden while the delete waits for the phone's answer).
    for (item in items) {
        val isRemoving = removing.any { it.kind == kind && it.key == item.key }
        item(key = "${kind.name}:${item.key}") { WatchListRow(item, isRemoving, onOpen = { onOpenOnPhone(item) }) }
        if (!isRemoving) {
            item(key = "${kind.name}:${item.key}:remove") {
                ActionButton(label = watchListRemoveLabel(item), spokenLabel = watchListRemoveSpokenLabel(item), onClick = { onRemove(kind, item) })
            }
        }
    }
    watchListMoreLabel(items.size, total)?.let { more -> item { MutedText(more) } }
}

@Composable
private fun TransformingLazyColumnItemScope.WatchListRow(item: WatchListItem, isRemoving: Boolean, onOpen: () -> Unit) {
    val (modifier, transformation) = surfaceModifier()
    TitleCard(
        onClick = onOpen,
        modifier = modifier,
        transformation = transformation,
        title = { Text(text = item.title.ifBlank { "（題名なし）" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    ) {
        Text(
            text = listOf(item.boardName, item.word).filter { it.isNotBlank() }.joinToString(" / "),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!item.alive) Text(text = "落ち", style = MaterialTheme.typography.bodySmall, maxLines = 1)
        if (isRemoving) Text(text = "消しています", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
