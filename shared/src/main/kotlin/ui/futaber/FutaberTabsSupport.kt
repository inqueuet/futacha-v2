package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.ui.checkedRows
import com.valoser.futacha.shared.network.registeredBoardOf
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.classic.futaber.futaberHistoryRowsFor
import com.valoser.futacha.shared.classic.futaber.KEY_SEPARATOR

internal fun encodeFutaberTabs(keys: List<FutaberTabKey>): String =
    Json.encodeToString(
        ListSerializer(String.serializer()),
        keys.map { "${it.boardId}$KEY_SEPARATOR${it.threadId}" }
    )

/** Adds the tab at the end, or removes it when already registered (plan B8a, Q3b: no count limit of this mode's own). */
internal fun futaberToggleTab(keys: List<FutaberTabKey>, key: FutaberTabKey): List<FutaberTabKey> =
    if (key in keys) keys - key else keys + key

internal fun futaberRemoveTab(keys: List<FutaberTabKey>, key: FutaberTabKey): List<FutaberTabKey> = keys - key

/** The tab itself and everything before it stay; the tabs to its right go. */
internal fun futaberRemoveTabsToTheRight(keys: List<FutaberTabKey>, key: FutaberTabKey): List<FutaberTabKey> {
    val index = keys.indexOf(key)
    return if (index < 0) keys else keys.take(index + 1)
}

/** Only [key] stays (it stays only if it was a tab). */
internal fun futaberKeepOnlyTab(keys: List<FutaberTabKey>, key: FutaberTabKey): List<FutaberTabKey> =
    if (key in keys) listOf(key) else keys

/** The tabs of threads that fell off the board are dropped. */
internal fun futaberRemoveFallenTabs(keys: List<FutaberTabKey>, fallen: Set<FutaberTabKey>): List<FutaberTabKey> =
    keys.filterNot { it in fallen }

/**
 * The clean-up that runs by itself: drops the tabs of a board that was removed from the board list, and nothing else.
 * A thread missing from the shared history does not lose its tab (the history is emptied or trimmed by the other
 * modes, and a restored backup brings the tabs before the history): such a tab is simply not shown until its row is
 * back ([futaberTabViews]). An empty [boards] list drops nothing, since it cannot tell a removed board from a list
 * that is not there yet.
 */
internal fun futaberPruneTabsOfRemovedBoards(keys: List<FutaberTabKey>, boards: List<BoardSummary>): List<FutaberTabKey> {
    if (boards.isEmpty()) return keys
    val boardIds = boards.mapTo(HashSet()) { it.id }
    return keys.filter { it.boardId in boardIds }
}

/** What one tab shows. */
internal data class FutaberTabView(
    val key: FutaberTabKey,
    val title: String,
    val thumbnailUrl: String,
    val replyCount: Int,
    val boardName: String = "",
    /** The thread fell off the board (the refresh found it gone). */
    val fallen: Boolean = false,
    val status: com.valoser.futacha.shared.model.ThreadStatus? = null
)

internal fun futaberTabViews(
    keys: List<FutaberTabKey>,
    history: List<ThreadHistoryEntry>,
    showStatus: Boolean = false,
    shared: Map<FutaberTabKey, com.valoser.futacha.shared.classic.ClassicTab> = emptyMap()
): List<FutaberTabView> {
    val byKey = futaberHistoryRowsFor(keys.toHashSet(), history)
    return keys.mapNotNull { key ->
        val entry = byKey[key]
        if (entry == null) {
            // Audit F1 (plan B8a): a shared tab whose thread has no history row is shown from the shared tab.
            val tab = shared[key] ?: return@mapNotNull null
            return@mapNotNull FutaberTabView(
                key, tab.title.ifBlank { "(無題)" }, tab.thumbnailUrl.orEmpty(), tab.replyCount + 1, tab.boardName,
                fallen = tab.isDead
            )
        }
        FutaberTabView(
            key, entry.title.ifBlank { "(無題)" }, entry.titleImageUrl, entry.replyCount, entry.boardName,
            fallen = entry.isAutoRefreshDisabled,
            status = entry.threadStatus.takeIf { showStatus }
        )
    }
}

/** The thread to open for a history row, or null when its board is no longer registered. */
internal fun futaberRefForHistory(entry: ThreadHistoryEntry, boards: List<BoardSummary>): FutaberThreadRef? {
    val board = registeredBoardOf(entry.boardId, entry.boardName, entry.boardUrl, boards) ?: return null
    return FutaberThreadRef(board.id, entry.threadId, entry.title.ifBlank { "(無題)" }, entry.titleImageUrl, entry.replyCount)
}

/** How many closed tabs "閉じたタブを元に戻す" remembers. */
internal const val FUTABER_MAX_CLOSED_TABS = 20

/**
 * Key of one history row of the manage panel. An old row may have no board id, so the address is part of the key; the
 * rows of [futaberDistinctHistoryRows] never share one.
 */
internal fun futaberHistoryRowKey(entry: ThreadHistoryEntry): String =
    "${entry.boardId}\n${entry.boardUrl}\n${entry.threadId}"

/** [rows] without a second row of the same key (a lazy list refuses two items with one key). */
internal fun futaberDistinctHistoryRows(rows: List<ThreadHistoryEntry>, ensureActive: () -> Unit): List<ThreadHistoryEntry> =
    rows.checkedRows(ensureActive).distinctBy(::futaberHistoryRowKey).toList()
