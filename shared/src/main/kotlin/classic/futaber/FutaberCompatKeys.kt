package com.valoser.futacha.shared.classic.futaber

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.site.isSiteThreadId
import com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.site.siteThreadUrlOnBoard

internal fun futaberCompatBoardKey(board: BoardSummary): String =
    compatBoardKey(futaberCanonicalBoardUrl(board))

/**
 * The board key the shared NG rules of [board] are kept under, or null for a board the shared store has no place for
 * (an address that is not an official board, such as the bundled tutorial board). Rules are kept per board, and a board
 * is in the shared store only when it is an official one.
 */
internal fun futaberNgScopeKey(board: BoardSummary): String? =
    siteCanonicalBoardUrlOf(board.url)?.let(::compatBoardKey)

/**
 * The compatibility store identifies a board and a thread by a hash of the canonical URL
 * (`https://host/b/` and `https://host/b/res/123.htm`), the same way the other modes do.
 * Rules and settings are shared through these keys, so a key built from the raw board
 * address (`.../futaba.php`) would match nothing the other modes saved.
 */
internal fun futaberCanonicalBoardUrl(board: BoardSummary): String =
    siteCanonicalBoardUrlOf(board.url) ?: board.url

/** Address of the thread in the canonical form; for a board that is not an official one, its own resolved address. */
internal fun futaberCompatThreadUrl(board: BoardSummary, threadId: String): String =
    siteCanonicalBoardUrlOf(board.url)?.takeIf { isSiteThreadId(it, threadId) }?.let { siteThreadUrlOnBoard(it, threadId) }
        ?: futaberHistoryThreadUrl(board, threadId)

internal fun futaberCompatTabKey(board: BoardSummary, threadId: String): String =
    compatTabKey(futaberCompatThreadUrl(board, threadId))
