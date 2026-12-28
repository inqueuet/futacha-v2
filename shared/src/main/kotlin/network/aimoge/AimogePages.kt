package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.text.eachMatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where a tap on 「AIによる要約」 and 「チェスの盤を見る」 goes: a window inside the app, never a browser. */
internal const val AIMOGE_PAGE_LINK_PREFIX = "https://nijiurachan.net/#futacha-page/"
internal const val AIMOGE_AI_SUMMARY_LABEL = "AIによる要約"
internal const val AIMOGE_CHESS_LABEL = "チェスの盤を見る"

/** What one of the lines the app puts under an あいもげ post opens. */
internal sealed interface AimogePage {
    /** The summary the site's AI wrote of a thread; read when it is opened (it is written anew as the thread grows). */
    data class AiSummary(val boardSlug: String, val threadId: String) : AimogePage
    /** [squares] and the side to move as in [AimogeChessPosition]. */
    data class Chess(val squares: String, val whiteToMove: Boolean) : AimogePage

    companion object {
        private val slugRegex = Regex("[a-z0-9][a-z0-9-]{0,31}")
        private val uuidRegex = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        /** The page of an [AIMOGE_PAGE_LINK_PREFIX] link; null for any other address and for one not of the app's making. */
        fun of(url: String): AimogePage? {
            if (!url.startsWith(AIMOGE_PAGE_LINK_PREFIX)) return null
            val parts = url.removePrefix(AIMOGE_PAGE_LINK_PREFIX).split('/')
            return when {
                parts.size == 3 && parts[0] == "ai" && slugRegex.matches(parts[1]) && uuidRegex.matches(parts[2]) -> AiSummary(parts[1], parts[2])
                parts.size == 2 && parts[0] == "chess" -> AimogeChessPosition.read(parts[1])?.let { Chess(it.first, it.second) }
                else -> null
            }
        }
    }
}

/** The one page open over the app ([com.valoser.futacha.shared.ui.aimoge.AimogeWritePromptHost] shows it); the newest tap wins. */
internal object AimogePages {
    private val shown = MutableStateFlow<AimogePage?>(null)
    val open: StateFlow<AimogePage?> = shown.asStateFlow()
    fun show(page: AimogePage) { shown.value = page }
    /** Closes [page], and only it. */
    fun close(page: AimogePage) { val _ = shown.compareAndSet(page, null) }
}

private fun pageLine(address: String, label: String) = "<br><br><a href=\"$AIMOGE_PAGE_LINK_PREFIX$address\">$label</a>"

internal fun aimogeChessHtml(board: AimogeChessPosition?): String =
    if (board == null) "" else pageLine("chess/${board.shownCode()}", AIMOGE_CHESS_LABEL)

/** The line of a thread the site has an AI's summary of; none on a board or thread the link could not name. */
internal fun aimogeAiSummaryHtml(hasSummary: Boolean, boardSlug: String, threadId: String): String {
    val address = "ai/$boardSlug/${threadId.lowercase()}"
    return if (hasSummary && AimogePage.of(AIMOGE_PAGE_LINK_PREFIX + address) != null) pageLine(address, AIMOGE_AI_SUMMARY_LABEL) else ""
}

private val aimogePageAnchorRegex = Regex("""<br><a href="(${Regex.escape(AIMOGE_PAGE_LINK_PREFIX)}[^"]+)">([^<]*)</a>""")

/**
 * The links of the lines the app put under [html]'s body, in the [text] shown from it: a poll's options and the pages. A
 * page's line is the last one that says its label (the body itself may say it too, and that line is no link).
 */
internal fun aimogeInAppLinks(html: String, text: String): List<Pair<IntRange, String>> {
    val added = html.substringAfter(com.valoser.futacha.shared.util.POST_ADDED_LINES_MARK, "")
    if (AIMOGE_PAGE_LINK_PREFIX !in added) return aimogePollOptionLinks(html, text)
    return aimogePollOptionLinks(html, text) + aimogePageAnchorRegex.eachMatch(added).mapNotNull { match ->
        val (url, label) = match.destructured
        val at = text.lastIndexOf("\n$label")
        val end = at + 1 + label.length
        if (at < 0 || (end < text.length && text[end] != '\n')) null else (at + 1 until end) to url
    }
}
