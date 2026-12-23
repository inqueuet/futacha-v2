package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.threadUrlParameter
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.site.storeCanonicalThreadOf

/**
 * The board an AI command's thread URL names by itself. A thread URL decides its board: a command used to file a thread
 * of board B under the board on screen (A) when it named no board, or under a board it named apart from the URL. Posting
 * and fetching followed the URL while history, own-post marks, scroll and saves went under A. Every mode's AI router
 * reads a thread URL's board here, and a board named apart from it must agree ([agreesWith]).
 */
internal sealed interface AiThreadUrlBoard {
    /** No absolute URL: the board comes from what the command names, or from the screen. */
    data object NotNamed : AiThreadUrlBoard

    /** The URL is on this registered board. */
    data class Registered(val board: BoardSummary) : AiThreadUrlBoard

    /**
     * The URL is on a board that is not registered ([canonicalBoardUrl] when it is a Futaba or あいもげ one); never the
     * one on screen.
     */
    data class Unregistered(val canonicalBoardUrl: String?) : AiThreadUrlBoard

    /** Whether [named], a board the command names apart from the URL (null: none), is this URL's board. */
    fun agreesWith(named: BoardSummary?): Boolean = when (this) {
        NotNamed -> true
        is Registered -> named == null || named.id == board.id
        is Unregistered -> named == null
    }
}

/** Said when a command names a board that is not its thread URL's board. */
internal const val AI_THREAD_BOARD_MISMATCH_MESSAGE = "指定された板とスレのURLの板が違います"

/** Said when a thread URL is on a board that is not in the board list. */
internal const val AI_THREAD_BOARD_NOT_REGISTERED_MESSAGE = "板一覧にない板のスレです。板を追加してから開いてください"

internal fun aiThreadUrlBoard(url: String?, boards: List<BoardSummary>): AiThreadUrlBoard {
    if (url == null || !url.contains("://")) return AiThreadUrlBoard.NotNamed
    // A Futaba or あいもげ thread (the reader of both sites: a registered あいもげ board may be named).
    storeCanonicalThreadOf(url)?.let { thread ->
        val board = boards.firstOrNull { siteCanonicalBoardUrlOf(it.url) == thread.canonicalBoardUrl }
        return if (board != null) AiThreadUrlBoard.Registered(board) else AiThreadUrlBoard.Unregistered(thread.canonicalBoardUrl)
    }
    // A registered board on another host: its URL up to /res/ (or the query) is the board's.
    val base = aiBoardUrlKey(if (url.contains("/res/")) url.substringBefore("/res/") else url)
    val board = boards.firstOrNull { aiBoardUrlKey(it.url) == base }
    return if (board != null) AiThreadUrlBoard.Registered(board) else AiThreadUrlBoard.Unregistered(null)
}

/** A board URL compared without its case, fragment, query, `futaba.php` and trailing slashes. */
internal fun aiBoardUrlKey(value: String): String = value.trim().lowercase()
    .substringBefore('#').substringBefore('?').removeSuffix("futaba.php").trimEnd('/')

/**
 * Whether [needle] occurs in [haystack] ending at a path boundary (the end, or a `/`). A plain `contains` took the board
 * `…/b` for a URL on `…/bb/res/…`.
 */
internal fun aiUrlContainsAtPathEnd(haystack: String, needle: String): Boolean {
    if (needle.isEmpty()) return false
    var at = haystack.indexOf(needle)
    while (at >= 0) {
        val end = at + needle.length
        if (end == haystack.length || haystack[end] == '/') return true
        at = haystack.indexOf(needle, at + 1)
    }
    return false
}

/**
 * The thread an AI command names by its thread keys or its link, read here for every mode (a delete reads more strictly:
 * AiDeleteTarget). A link no thread can be read from is never the same as naming no thread: an あいもげ thread's link, or
 * a damaged one, was taken for none, and the command (a save, a reply draft, reading aloud) went to the thread on screen.
 */
internal sealed interface AiNamedThread {
    /** No thread key and no link: the thread on screen is meant. */
    data object None : AiNamedThread

    data class Named(val threadId: String) : AiNamedThread

    /** Its link names no thread, or its thread key and its link name two. */
    data class Refused(val message: String) : AiNamedThread
}

private val AI_NAMED_THREAD_KEYS = arrayOf("thread", "threadId", "thread_id", "threadNo", "thread_no")

internal fun FutachaAiCommand.namedThread(): AiNamedThread {
    val key = parameter(*AI_NAMED_THREAD_KEYS)?.trim()?.takeIf(String::isNotEmpty)
    val link = threadUrlParameter() ?: return if (key == null) AiNamedThread.None else AiNamedThread.Named(key)
    val ofLink = aiThreadIdOfLink(link)
    return when {
        // With a thread key the link may be the board's own address.
        ofLink == null -> if (key == null) AiNamedThread.Refused(AI_DELETE_URL_WITHOUT_THREAD_MESSAGE) else AiNamedThread.Named(key)
        key != null && key != ofLink -> AiNamedThread.Refused(AI_DELETE_THREAD_CONFLICT_MESSAGE)
        else -> AiNamedThread.Named(ofLink)
    }
}

private val AI_LINK_THREAD_PATH_REGEX = Regex("""/res/(\p{Nd}+)(?:\.html?)?(?:[/?#]|$)""", RegexOption.IGNORE_CASE)
private val AI_LINK_THREAD_QUERY_REGEX = Regex("""[?&]thread(?:Id|_id)?=(\p{Nd}+)""")

/** The thread [link] names: a Futaba or あいもげ thread's, or a registered board's elsewhere in Futaba's form. */
private fun aiThreadIdOfLink(link: String): String? = storeCanonicalThreadOf(link)?.threadId
    ?: AI_LINK_THREAD_PATH_REGEX.find(link)?.groupValues?.get(1)
    ?: AI_LINK_THREAD_QUERY_REGEX.find(link)?.groupValues?.get(1)
