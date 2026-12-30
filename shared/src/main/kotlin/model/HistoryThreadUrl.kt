package com.valoser.futacha.shared.model

/**
 * The thread a history row names, as both history stores match deletions by it: the canonical thread URL when the board
 * is a known site board and the number is one of its threads; null otherwise. Two rows of one thread under different
 * board ids (the board's own, the address-derived one, a board added again) give the same URL, so a deletion of one
 * stops the other (2026-12-15: the deletions matched by board id and thread number alone, the other mode's store by URL,
 * and a copy under the other board id came back). An unknown board gets no URL and is never taken for another board's
 * thread: such rows match by [historyEntryIdentity] alone.
 */
fun ThreadHistoryEntry.historyThreadUrl(): String? = memo.threadUrl { readHistoryThreadUrl() }

private fun ThreadHistoryEntry.readHistoryThreadUrl(): String? {
    val parsedThreadUrl = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(boardUrl)
        ?: com.valoser.futacha.shared.site.canonicalizeDoubledThreadUrl(boardUrl)
    val board = parsedThreadUrl?.canonicalBoardUrl
        ?: com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(boardUrl)
        ?: return null
    if (!com.valoser.futacha.shared.site.isSiteThreadId(board, threadId)) return null
    return com.valoser.futacha.shared.site.siteThreadUrlOnBoard(board, parsedThreadUrl?.threadNo ?: threadId)
}
