package com.valoser.futacha.shared.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A thread URL typed in the app (may 1447453911: a thread found elsewhere, e.g. an isolated one, could only be opened
 * from a link handed in by the OS). The app's root takes it the way of an OS link, so every mode opens it as it opens
 * those links (and asks before adding a board that is not registered).
 */
object InAppThreadLinks {
    private val state = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = state.asStateFlow()

    /** Null when [raw] is not a thread address of Futaba, ふたボード or あいもげ; the trimmed address otherwise. */
    fun normalized(raw: String): String? {
        val text = raw.trim()
        if (text.length > 2048) return null
        val withScheme = if (text.startsWith("http://") || text.startsWith("https://")) text else "https://$text"
        val futaba = Regex("^https?://$NUMBERED_HOST/[^/]+/res/[0-9]+\\.htm/?(#.*)?$", RegexOption.IGNORE_CASE)
        val aimoge = Regex("^https?://nijiurachan\\.net/b/[^/]+/thread/[0-9a-f-]+/?(#.*)?$", RegexOption.IGNORE_CASE)
        // The board's own `futaba.php?res=N` form opens the same page (its canonical link is /res/N.htm), so it is
        // read as that page (may 1449258130).
        val form = Regex("^(https?://$NUMBERED_HOST/[^/]+/)futaba\\.php\\?res=([0-9]+)(#.*)?$", RegexOption.IGNORE_CASE)
        form.matchEntire(withScheme)?.let { match -> return "${match.groupValues[1]}res/${match.groupValues[2]}.htm" }
        return withScheme.takeIf { futaba.matches(it) || aimoge.matches(it) }
    }

    /**
     * The first thread address in a shared text (a browser shares "title https://…"); null when there is none
     * (may 1449258130).
     */
    fun firstIn(text: String): String? {
        if (text.length > 16_384) return null
        return addressCandidates(text).firstNotNullOfOrNull { normalized(it.trimEnd('.', ',', ')', '、', '。')) }
    }

    /**
     * The pieces of [text] that look like an address on a Futaba or あいもげ host, in order, without overlapping: an
     * optional `http://` or `https://`, host labels, the host, `/` and the rest up to a space, `<`, `>`, a quote or a
     * closing bracket. A regular expression for this tried every start in a long run of letters (most of a second
     * for a clipboard of 16,384); this starts from where a host name is and looks around it only.
     */
    private fun addressCandidates(text: String): Sequence<String> = sequence {
        var searchFrom = 0
        var nextFree = 0
        while (true) {
            val (at, host) = text.findAnyOf(ADDRESS_HOSTS, searchFrom) ?: break
            searchFrom = at + 1
            if (at < nextFree) continue
            val slash = at + host.length
            if (slash + 1 >= text.length || text[slash] != '/' || !isAddressChar(text[slash + 1])) continue
            var end = slash + 1
            while (end < text.length && isAddressChar(text[end])) end++
            var start = at
            // Host labels before the host: "may." in "may.2chan.net".
            while (start >= 2 && text[start - 1] == '.' && isLabelChar(text[start - 2])) {
                var labelStart = start - 2
                while (labelStart > 0 && isLabelChar(text[labelStart - 1])) labelStart--
                start = labelStart
            }
            start -= ADDRESS_SCHEMES.firstOrNull { text.startsWith(it, start - it.length) }?.length ?: 0
            nextFree = end
            yield(text.substring(start, end))
        }
    }

    private val ADDRESS_HOSTS = listOf("2chan.net", "nijiurachan.net", com.valoser.futacha.shared.site.FUTABOARD_HOST)
    /** The hosts whose threads are `/{board}/res/{number}.htm`, for a pattern. */
    private const val NUMBERED_HOST = "(?:[a-z0-9]+\\.2chan\\.net|board\\.futakuro\\.com)"
    private val ADDRESS_SCHEMES = listOf("https://", "http://")

    private fun isLabelChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-'

    private fun isAddressChar(c: Char): Boolean = c !in UNICODE_WHITE_SPACE && c !in ADDRESS_STOP_CHARS

    /** What `\s` is on Android (ICU: Unicode White_Space), so an address ends where it ended before. */
    private const val UNICODE_WHITE_SPACE =
        "\t\n\u000B\u000C\r \u0085\u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A" +
            "\u2028\u2029\u202F\u205F\u3000"

    private const val ADDRESS_STOP_CHARS = "<>\"'）」』】"

    /** False when [raw] is not a thread address. */
    fun open(raw: String): Boolean {
        val url = normalized(raw) ?: return false
        state.value = url
        return true
    }

    internal fun consume(url: String) { state.compareAndSet(url, null) }
}
