package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.parser.HtmlEntityDecoder

/** An announcement's body made plain: [text] with the ranges of its [bold] parts and its links (`http`/`https` only). */
internal data class AimogeAnnouncementText(
    val text: String,
    val bold: List<IntRange>,
    val links: List<Pair<IntRange, String>>
)

/**
 * The Markdown (GFM) of an announcement as plain text for the screen. The body is the site's own source and may hold raw
 * HTML, so only what is listed here becomes anything but text: headings and `**…**` are bold, links, pictures and bare
 * addresses open their `http`/`https` address, list marks become 「・」, a table becomes lines of cells. Raw HTML tags are
 * dropped (nothing of them is run or loaded), except in code, which is shown as written.
 *
 * Each line is read once from its start to its end: a mark without its other half is looked for once and then is text.
 */
internal fun aimogeAnnouncementText(markdown: String): AimogeAnnouncementText {
    val out = AnnouncementWriter()
    var fence = false
    var first = true
    for (raw in markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
        val trimmed = raw.trim()
        if (trimmed.startsWith("```")) {
            fence = !fence
            continue
        }
        if (!fence && tableRuleRegex.matches(trimmed)) continue
        if (!first) out.text.append('\n')
        first = false
        if (fence) out.text.append(raw.trimEnd()) else out.line(raw.trimEnd())
    }
    return out.done()
}

private val tableRuleRegex = Regex("""\|([ \t]*:?-{3,}:?[ \t]*\|)+""")
private const val MARKDOWN_PUNCTUATION = "\\`*_{}[]()#+-.!~|<>"
private const val TAG_MAX_CHARS = 2_000

private class AnnouncementWriter {
    val text = StringBuilder()
    private val bold = mutableListOf<IntRange>()
    private val links = mutableListOf<Pair<IntRange, String>>()

    fun done(): AimogeAnnouncementText {
        val end = text.trimEnd().length
        fun kept(range: IntRange) = range.first < end && range.last < end
        return AimogeAnnouncementText(text.substring(0, end), bold.filter(::kept), links.filter { kept(it.first) })
    }

    fun line(line: String) {
        val indent = line.takeWhile { it == ' ' || it == '\t' }
        var rest = line.substring(indent.length)
        val start = text.length
        val hashes = rest.takeWhile { it == '#' }.length
        val heading = hashes in 1..6 && rest.getOrNull(hashes) == ' '
        when {
            heading -> rest = rest.substring(hashes + 1).trim()
            rest.length > 1 && rest[0] in "-*+" && rest[1] == ' ' -> {
                text.append(indent).append("・")
                rest = rest.substring(2)
            }
            rest.length > 1 && rest.startsWith("|") && rest.endsWith("|") ->
                rest = rest.trim('|').split('|').joinToString("　") { it.trim() }
            else -> text.append(indent)
        }
        inline(rest, withLinks = true)
        if (heading && text.length > start) bold += start until text.length
    }

    private fun inline(line: String, withLinks: Boolean) {
        var boldFrom = -1
        // Where the last of each mark's other half is: a mark after it has none, and is text.
        val lastBold = line.lastIndexOf("**")
        val lastStrike = line.lastIndexOf("~~")
        val lastCode = line.lastIndexOf('`')
        val lastLabel = line.lastIndexOf("](")
        val lastParen = line.lastIndexOf(')')
        var striking = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && i + 1 < line.length && line[i + 1] in MARKDOWN_PUNCTUATION -> { text.append(line[i + 1]); i += 2 }
                c == '`' && i < lastCode -> {
                    val end = line.indexOf('`', i + 1)
                    text.append(line, i + 1, end)
                    i = end + 1
                }
                line.startsWith("**", i) && (boldFrom >= 0 || i < lastBold - 1) -> {
                    if (boldFrom < 0) boldFrom = text.length else {
                        if (text.length > boldFrom) bold += boldFrom until text.length
                        boldFrom = -1
                    }
                    i += 2
                }
                line.startsWith("~~", i) && (striking || i < lastStrike - 1) -> { striking = !striking; i += 2 }
                withLinks && (c == '[' || (c == '!' && line.startsWith("![", i))) && i < lastLabel && lastLabel < lastParen -> i = link(line, i)
                withLinks && c == '<' && addressAt(line, i + 1) != null -> {
                    val address = checkNotNull(addressAt(line, i + 1))
                    address(address, address)
                    i += 1 + address.length
                    if (line.getOrNull(i) == '>') i++
                }
                c == '<' -> {
                    val end = tagEnd(line, i)
                    if (end < 0) { text.append(c); i++ } else {
                        if (line.regionMatches(i, "<br", 0, 3, ignoreCase = true)) text.append('\n')
                        i = end + 1
                    }
                }
                withLinks && c == 'h' && addressAt(line, i) != null -> {
                    val address = checkNotNull(addressAt(line, i))
                    address(address, address)
                    i += address.length
                }
                c == '&' -> {
                    val end = line.indexOf(';', i).takeIf { it in (i + 2)..(i + 10) }
                    if (end == null) { text.append(c); i++ } else {
                        text.append(HtmlEntityDecoder.decode(line.substring(i, end + 1)))
                        i = end + 1
                    }
                }
                else -> { text.append(c); i++ }
            }
        }
    }

    /** `[label](address)` or `![label](address)` at [start]; the index after it. Not one of these: its first mark as text. */
    private fun link(line: String, start: Int): Int {
        val picture = line[start] == '!'
        val labelFrom = start + (if (picture) 2 else 1)
        val labelEnd = line.indexOf("](", labelFrom)
        val end = if (labelEnd < 0) -1 else addressEnd(line, labelEnd + 2)
        if (end < 0) {
            text.append(line[start])
            return start + 1
        }
        val label = line.substring(labelFrom, labelEnd)
        // The address ends at a space: what follows it is a title.
        val address = line.substring(labelEnd + 2, end).trim().substringBefore(' ').trim('<', '>')
        val shown = if (picture) "［画像${label.takeIf { it.isNotBlank() && it != "画像" }?.let { "：$it" } ?: ""}］" else label.ifBlank { address }
        if (isWebAddress(address)) address(shown, address) else inline(shown, withLinks = false)
        return end + 1
    }

    /** The `)` that ends an address begun at [start]: a pair inside the address (`x_(y)`) belongs to it. */
    private fun addressEnd(line: String, start: Int): Int {
        var depth = 0
        for (i in start until minOf(line.length, start + TAG_MAX_CHARS)) {
            if (line[i] == '(') depth++
            if (line[i] == ')' && depth-- == 0) return i
        }
        return -1
    }

    private fun address(shown: String, address: String) {
        val from = text.length
        if (shown == address) text.append(shown) else inline(shown, withLinks = false)
        if (text.length > from) links += (from until text.length) to address
    }

    /** The bare address that starts at [start], without the marks a sentence puts after it; null when there is none. */
    private fun addressAt(line: String, start: Int): String? {
        if (!line.startsWith("https://", start) && !line.startsWith("http://", start)) return null
        var end = start
        while (end < line.length && line[end] in '!'..'~' && line[end] !in "<>\"`)|") end++
        while (end > start && line[end - 1] in ".,:;!?*~'") end--
        return line.substring(start, end).takeIf(::isWebAddress)
    }

    private fun isWebAddress(address: String): Boolean =
        (address.startsWith("https://") && address.length > 8) || (address.startsWith("http://") && address.length > 7)

    /** The `>` of the HTML tag or comment at [start], or -1 when it is a plain 「<」. */
    private fun tagEnd(line: String, start: Int): Int {
        val next = line.getOrNull(start + 1) ?: return -1
        if (next != '/' && next != '!' && next !in 'a'..'z' && next !in 'A'..'Z') return -1
        val limit = minOf(line.length, start + TAG_MAX_CHARS)
        var i = start + 1
        while (i < limit) {
            if (line[i] == '>') return i
            if (line[i] == '<') return -1
            i++
        }
        return -1
    }
}
