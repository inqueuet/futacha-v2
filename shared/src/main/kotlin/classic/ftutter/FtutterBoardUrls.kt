package com.valoser.futacha.shared.classic.ftutter

import com.valoser.futacha.shared.model.BoardSummary

internal fun ftutterCanonicalThreadUrl(url: String): String {
    val trimmed = url.trim()
    return if (trimmed.startsWith("http://", ignoreCase = true)) "https://" + trimmed.substring(7) else trimmed
}

/**
 * URL（板・カタログ・スレッドのどれでも）の板を、登録した板から探す。スレッドのURLは`/res/`の手前が板。
 * http と https、ホストの大文字小文字は区別しない。
 */
internal fun ftutterBoardForUrl(boards: List<BoardSummary>, url: String): BoardSummary? {
    fun key(u: String): String {
        val base = if (u.contains("/res/")) u.substringBefore("/res/") + "/" else ftutterBoardBaseUrl(u)
        return base.substringAfter("://").lowercase()
    }
    // あいもげのスレ・カタログのURL（/b/{slug}/thread/{uuid}）は、正規の板URLで照らし合わせる。
    val trimmed = url.trim()
    val aimogeSite = com.valoser.futacha.shared.site.BoardSite.AIMOGE
    (com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl(trimmed)?.takeIf { it.site == aimogeSite }?.canonicalBoardUrl
        ?: com.valoser.futacha.shared.site.canonicalizeSiteBoardUrl(trimmed)?.takeIf { it.site == aimogeSite }?.canonicalUrl)
        ?.let { aimoge ->
            return boards.firstOrNull { com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(it.url) == aimoge }
        }
    val wanted = key(url.trim())
    return boards.firstOrNull { key(it.url) == wanted }
}

/** 板のディレクトリのURL（`…/b/`）。`futaba.php` などは取り除く。 */
internal fun ftutterBoardBaseUrl(boardUrl: String): String {
    val withoutQuery = boardUrl.substringBefore('?')
    return if (withoutQuery.endsWith("/")) withoutQuery else withoutQuery.substringBeforeLast('/') + "/"
}
