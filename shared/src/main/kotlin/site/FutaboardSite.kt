package com.valoser.futacha.shared.site

/**
 * ふたボード (board.futakuro.com): boards of its own whose addresses have Futaba's shape (`/may/res/123.htm`, numbers as
 * thread ids), so the shared readers ([canonicalizeBoardUrl], [canonicalizeThreadUrl]) read them, and tabs, history,
 * favourites and links work as they do for Futaba. The site itself is another: it is read by its own JSON API and
 * written to by its own rules ([com.valoser.futacha.shared.repo.futaboard.FutaboardRepository]), and a service that knows
 * only Futaba (archives, cache servers, the site's search) is never asked about it ([isOfAnotherSiteThanFutaba]).
 */
const val FUTABOARD_HOST = "board.futakuro.com"

internal const val FUTABOARD_ORIGIN = "https://$FUTABOARD_HOST"

/** One board of ふたボード, as the add-board list offers it. */
data class FutaboardBoard(val slug: String, val name: String) {
    val url: String get() = "$FUTABOARD_ORIGIN/$slug/"
}

/** The site's boards (its `board.dat`, 2026-12-27). A board made since is added by its address. */
val FUTABOARD_BOARDS: List<FutaboardBoard> = listOf(
    FutaboardBoard("may", "may＠ふたボード"),
    FutaboardBoard("img", "img＠ふたボード"),
    FutaboardBoard("sup", "サポート＠ふたボード"),
)

/** Whether [url] is an address on ふたボード (a board, a thread, a picture). */
fun isFutaboardUrl(url: String): Boolean = officialHostOf(url) == FUTABOARD_HOST

/**
 * Whether [url] belongs to a site of its own that is not Futaba (あいもげ, on or off, and ふたボード). The services that know
 * only Futaba (its archives, the cache servers, its post search) are never asked about such an address: they would be told
 * what is read elsewhere, and answer with another board's thread of the same number (FutabaOnlyServicesTest).
 */
fun isOfAnotherSiteThanFutaba(url: String): Boolean = aimogeBoardShapeOf(url) != null || isFutaboardUrl(url)

/** The board's name for a board of ふたボード: the site's own, or its slug's. Null for any other address. */
fun futaboardBoardNameOf(url: String): String? {
    if (!isFutaboardUrl(url)) return null
    val slug = canonicalizeBoardUrl(url)?.removeSuffix("/")?.substringAfterLast('/')
        ?: canonicalizeThreadUrl(url)?.boardPath ?: return null
    if (slug.isEmpty() || slug == FUTABOARD_HOST) return null
    return FUTABOARD_BOARDS.firstOrNull { it.slug == slug }?.name ?: "$slug＠ふたボード"
}
