package com.valoser.futacha.shared.classic.futaber

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.BoardUrlResolver

/**
 * `boardUrl` of a history row holds the thread's own address, as the ふたちゃ visit record does,
 * so both modes read the same row. A board address the resolver rejects falls back to the board.
 */
internal fun futaberHistoryThreadUrl(board: BoardSummary, threadId: String): String =
    runCatching { BoardUrlResolver.resolveThreadUrl(board.url, threadId) }.getOrDefault(board.url)
