package com.valoser.futacha.shared.classic.futaber

import com.valoser.futacha.shared.model.BoardSummary

/**
 * The tabs as the screens use them (board ids of the board list). A stored key whose board is not registered stays as it
 * was stored: the automatic clean-up ([futaberPruneTabsOfRemovedBoards]) then drops it as the tab of a removed board, as
 * it always did; one of a registered board, in the old form or the new, is kept.
 */
internal fun futaberTabsFromStore(stored: String?, boards: List<BoardSummary>): List<FutaberTabKey> {
    val index = futaberStoredBoardIndex(boards)
    return decodeFutaberTabs(stored).map { key -> FutaberTabKey(index[key.boardId] ?: key.boardId, key.threadId) }.distinct()
}

/**
 * Stored board id -> the id of the registered board it names. A board's own id wins over a shared key (they cannot look
 * alike: the shared keys start with `compat_board_`).
 */
internal fun futaberStoredBoardIndex(boards: List<BoardSummary>): Map<String, String> {
    val index = HashMap<String, String>()
    boards.forEach { board -> futaberNgScopeKey(board)?.let { key -> if (key !in index) index[key] = board.id } }
    boards.forEach { board -> index[board.id] = board.id }
    return index
}
