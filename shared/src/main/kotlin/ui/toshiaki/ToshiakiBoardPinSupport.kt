package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.boards.toggleBoardSummaryPinned

/*
 * Board pins for としあき(仮) (feature-parity batch 2). The pin is the AppState's own [BoardSummary.pinned], the one
 * ふたちゃ shows on its board cards, so a pin set here shows there and the other way round. The compatibility store
 * has no pin field and its schema stays as it is: the pin is kept (and, for a board that is renamed here, preserved by
 * synchronizeModernBoardsFromCompatibility) in the AppState. It only marks the board; the order is not changed.
 * Known limits: the pin is not in the compatibility settings backup, and a board that is deleted and added again
 * starts unpinned.
 */

/** The compatibility board key a modern board stands for, or null when its URL is neither a Futaba nor an あいもげ board's. */
internal fun BoardSummary.toshiakiPinKey(): String? =
    siteCanonicalBoardUrlOf(url)?.let(::compatBoardKey)

/** Keys of the compatibility boards whose AppState board is pinned. */
internal fun toshiakiPinnedBoardKeys(boards: List<BoardSummary>): Set<String> =
    boards.filter { it.pinned }.mapNotNullTo(linkedSetOf()) { it.toshiakiPinKey() }

/** [boards] with the pin of the board [compatKey] flipped; unchanged when no board stands for that key. */
internal fun toggleCompatBoardPinned(boards: List<BoardSummary>, compatKey: String): List<BoardSummary> {
    val index = boards.indexOfFirst { it.toshiakiPinKey() == compatKey }
    return if (index < 0) boards else toggleBoardSummaryPinned(boards, index)
}

/** Long-press choices of a board row: the two that always exist, then the pin (only where it can be saved). */
internal fun toshiakiBoardContextChoices(pinned: Boolean, pinAvailable: Boolean): List<String> = buildList {
    add("名前を変更")
    add("削除する")
    if (pinAvailable) add(if (pinned) TOSHIAKI_BOARD_UNPIN_CHOICE else TOSHIAKI_BOARD_PIN_CHOICE)
}

internal const val TOSHIAKI_BOARD_PIN_CHOICE = "ピン留め"
internal const val TOSHIAKI_BOARD_UNPIN_CHOICE = "ピン留めを解除"

internal class ToshiakiBoardPins(val pinnedKeys: Set<String>, val toggle: (ClassicBoard) -> Unit)

/**
 * The pins of the AppState boards for the board list, or null without an [stateStore] (tests, special hosts), where
 * the list offers no pin. [launch] runs the write the way the host runs its other store writes.
 */
@Composable
internal fun rememberCompatBoardPins(
    stateStore: AppStateStore?,
    launch: (suspend () -> Unit) -> Unit
): ToshiakiBoardPins? {
    if (stateStore == null) return null
    val boards by stateStore.boards.collectAsStateWithLifecycle(emptyList())
    val latestLaunch by rememberUpdatedState(launch)
    val keys = remember(boards) { toshiakiPinnedBoardKeys(boards) }
    return remember(stateStore, keys) {
        ToshiakiBoardPins(keys) { board ->
            latestLaunch {
                // Not saved: thrown, so the host says 「ピン留めを保存できませんでした」 as for its other failures.
                check(stateStore.updateBoards { toggleCompatBoardPinned(it, board.key) }) { "the pin was not saved" }
            }
        }
    }
}

/** The board name with a small pin after it; used only for a pinned board, so an unpinned row is unchanged. */
@Composable
internal fun ToshiakiPinnedBoardName(name: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, fontSize = 18.sp, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
        Icon(
            Icons.Filled.PushPin,
            contentDescription = "ピン留め",
            modifier = Modifier.padding(start = 4.dp).size(16.dp).testTag("compat-board-pin-mark"),
            tint = LocalContentColor.current
        )
    }
}
