package com.valoser.futacha.shared.site

import com.valoser.futacha.shared.util.fnv1a64
import com.valoser.futacha.shared.util.hex16
private val absoluteUrlRegex = Regex("^(https?)://([^/?#]+)(/[^?#]*)?(?:\\?[^#]*)?(?:#.*)?$", RegexOption.IGNORE_CASE)
private val threadFileRegex = Regex("^([0-9]+)\\.htm$", RegexOption.IGNORE_CASE)
private const val COMPAT_URL_MAX_CHARS = 8_192

// The whole authority must be a plain DNS name: `2chan.net` or ASCII labels
// below it. Userinfo (`@`), ports, `%`-escapes and non-ASCII never match.
private val officialFutabaHostRegex = Regex("^(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)*2chan\\.net$")

// ASCII is checked before lowercasing: `lowercase()` maps e.g. the Kelvin sign to `k`. ふたボード has the same addresses
// under a host of its own: exactly that host, no other of its domain.
private fun isOfficialFutabaHost(host: String): Boolean =
    host.all { it.code < 0x80 } && host.lowercase().let { it == FUTABOARD_HOST || officialFutabaHostRegex.matches(it) }

/** The host of [url] in lower case when it is Futaba's or ふたボード's, else null. */
internal fun officialHostOf(url: String): String? = matchOfficialFutabaUrl(url)?.groupValues?.get(2)?.lowercase()

/**
 * Splits [url] into scheme, an official host (Futaba's or ふたボード's) and the path, or null.
 *
 * Ktor, OkHttp and browsers end the authority at `\` too, and browsers drop
 * tabs and newlines inside a URL. `https://evil.com\@may.2chan.net/b/` looked
 * like a 2chan.net host here but was sent to evil.com, so `\`, whitespace and
 * control characters are refused before the query, where they could change
 * what another parser takes as the host or path.
 */
private fun matchOfficialFutabaUrl(url: String): MatchResult? {
    if (url.length > COMPAT_URL_MAX_CHARS) return null
    val trimmed = url.trim()
    val beforeQuery = trimmed.substringBefore('?').substringBefore('#')
    if (beforeQuery.any { it == '\\' || it.isWhitespace() || it.isISOControl() }) return null
    val match = absoluteUrlRegex.matchEntire(trimmed) ?: return null
    if (!isOfficialFutabaHost(match.groupValues[2])) return null
    return match
}

/**
 * [url] with `https://` when it is an `http://` address on a 2chan.net host or ふたボード, else [url] as is (L100, the decision): iOS
 * cannot post over http, and the official pre-submit step runs only on https. Other hosts keep http (Android still
 * allows cleartext for them).
 */
internal fun upgradeOfficialFutabaHttpUrl(url: String): String {
    val trimmed = url.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true)) return url
    matchOfficialFutabaUrl(trimmed) ?: return url
    return "https://" + trimmed.substring("http://".length)
}


data class CanonicalThreadUrl(
    val canonicalUrl: String,
    val canonicalBoardUrl: String,
    val boardPath: String,
    val threadNo: String
)

/**
 * What a Futaba path names: a board (its path segments, none for the host's top) or a thread on a board. The one reader
 * of both shapes, so a thread's board always reads back as that board and the board's `res/{no}.htm` as that thread.
 * A path with a dot segment (`.`, `..`, also as `%2e`) names no board: `a/../b/` would otherwise be a second name of
 * `b/`. A board path never holds a `res` segment, so `b/res/2.htm/res/3.htm` is no thread, nor a board's file name, so
 * `futaba.htm/futaba.php` is no board `futaba.htm/` (which reads back as the host's top).
 */
private sealed interface FutabaPath {
    val board: List<String>
    data class Board(override val board: List<String>) : FutabaPath
    data class Thread(override val board: List<String>, val threadNo: String) : FutabaPath
}

private fun isDotSegment(segment: String): Boolean = segment.replace("%2e", ".", ignoreCase = true).all { it == '.' }

private val boardFileNames = setOf("futaba.php", "futaba.htm")

/** A board path holds neither `res` nor a board's own file name: either would read back as another board. */
private fun isBoardPath(board: List<String>): Boolean =
    board.none { it.equals("res", ignoreCase = true) || it.lowercase() in boardFileNames }

private fun futabaPathOf(path: String): FutabaPath? {
    val segments = path.split('/').filter { it.isNotEmpty() }
    if (segments.any(::isDotSegment)) return null
    val threadNo = segments.lastOrNull()?.let { threadFileRegex.matchEntire(it)?.groupValues?.get(1) }
    if (threadNo != null && segments.size >= 3 && segments[segments.size - 2].equals("res", ignoreCase = true)) {
        val board = segments.dropLast(2)
        return if (isBoardPath(board)) FutabaPath.Thread(board, threadNo) else null
    }
    val board = if (segments.lastOrNull()?.lowercase() in boardFileNames) segments.dropLast(1) else segments
    return if (isBoardPath(board)) FutabaPath.Board(board) else null
}

private fun canonicalFutabaBoardUrl(host: String, board: List<String>): String =
    if (board.isEmpty()) "https://$host/" else "https://$host/${board.joinToString("/")}/"

/**
 * The canonical address of a Futaba board, or null. A canonical address longer than a key holds is null too, so
 * every board this accepts has a key ([compatBoardKey]); the input limit alone let an 8,192-character http address
 * grow past it by the https and the closing slash.
 */
fun canonicalizeBoardUrl(url: String): String? {
    val match = matchOfficialFutabaUrl(url) ?: return null
    val path = futabaPathOf(match.groupValues[3]) as? FutabaPath.Board ?: return null
    return canonicalFutabaBoardUrl(match.groupValues[2].lowercase(), path.board).takeIf { it.length <= COMPAT_URL_MAX_CHARS }
}

/** The canonical thread and its board, or null; both fit a key, as for [canonicalizeBoardUrl]. */
fun canonicalizeThreadUrl(url: String): CanonicalThreadUrl? {
    val match = matchOfficialFutabaUrl(url) ?: return null
    val path = futabaPathOf(match.groupValues[3]) as? FutabaPath.Thread ?: return null
    if (path.board.isEmpty()) return null
    val boardUrl = canonicalFutabaBoardUrl(match.groupValues[2].lowercase(), path.board)
    val threadUrl = "${boardUrl}res/${path.threadNo}.htm"
    if (threadUrl.length > COMPAT_URL_MAX_CHARS) return null
    return CanonicalThreadUrl(
        canonicalUrl = threadUrl,
        canonicalBoardUrl = boardUrl,
        boardPath = path.board.joinToString("/"),
        threadNo = path.threadNo
    )
}

/**
 * The thread an address names that an older version damaged by adding the thread's path again
 * (`b/res/123.htm/res/123.htm`), or null. Only repeats of one thread are read (`b/res/2.htm/res/3.htm` names none),
 * and the thread is read by [canonicalizeThreadUrl] itself, so it gets the key every other form of it gets.
 */
fun canonicalizeDoubledThreadUrl(url: String): CanonicalThreadUrl? {
    val match = matchOfficialFutabaUrl(url) ?: return null
    val segments = match.groupValues[3].split('/').filter { it.isNotEmpty() }
    val first = segments.indexOfFirst { it.equals("res", ignoreCase = true) }
    if (first < 1) return null
    val repeats = segments.drop(first).chunked(2)
    if (repeats.size < 2 || repeats.any { it.size != 2 || !it[0].equals("res", ignoreCase = true) }) return null
    if (repeats.map { it[1].lowercase() }.distinct().size != 1) return null
    return canonicalizeThreadUrl("https://${match.groupValues[2]}/${(segments.take(first) + repeats.first()).joinToString("/")}")
}

fun compatBoardKey(canonicalBoardUrl: String): String =
    "compat_board_" + stableCompatHash(requireKeyableUrl(canonicalBoardUrl))

fun compatTabKey(canonicalThreadUrl: String): String =
    "compat_tab_" + stableCompatHash(requireKeyableUrl(canonicalThreadUrl))

/** Every canonical address the readers above return passes; a longer one was never accepted as an address. */
private fun requireKeyableUrl(url: String): String =
    url.also { require(it.length <= COMPAT_URL_MAX_CHARS) { "Compatibility URL is too long" } }

/**
 * A stable 16-hex-digit hash of [value], of any length: the same value as before for every value the old URL limit
 * allowed (NG ids and file names keep their names). The URL limit is the keys' own ([compatBoardKey]).
 */
internal fun stableCompatHash(value: String): String = fnv1a64(value.encodeToByteArray()).hex16()
