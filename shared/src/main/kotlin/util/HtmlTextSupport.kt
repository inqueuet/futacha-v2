package com.valoser.futacha.shared.util

private const val MAX_HTML_TAG_SCAN_CHARS = 768

/** HTML's white space: space, tab, line feed, form feed, carriage return. */
private fun isHtmlSpace(char: Char): Boolean = char == ' ' || char == '\t' || char == '\n' || char == '\u000C' || char == '\r'

/**
 * The name of a tag from what is between its angle brackets: up to the first HTML white space or '/', with an end tag's
 * '/' kept in front ("br" for `br\tclass=x /`, "/p" for `/p\n`). Before, only a space ended the name, so `<br\tclass=x>`
 * was no break and the text before a quote ran into it.
 */
internal fun htmlTagName(inside: String): String {
    val text = inside.trimStart(::isHtmlSpace)
    val end = text.startsWith('/')
    val start = if (end) 1 else 0
    var index = start
    while (index < text.length && !isHtmlSpace(text[index]) && text[index] != '/') index++
    return (if (end) "/" else "") + text.substring(start, index)
}

internal fun replaceHtmlBreakTags(
    value: String,
    lineBreakReplacement: String = "\n",
    paragraphReplacement: String = "\n\n"
): String {
    if (value.indexOf('<') == -1) return value
    val builder = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        if (value[index] == '<') {
            val tagEnd = findBoundedHtmlTagEnd(value, index)
            if (tagEnd != -1) {
                val tag = htmlTagName(value.substring(index + 1, tagEnd))
                when {
                    tag.equals("br", ignoreCase = true) -> {
                        builder.append(lineBreakReplacement)
                        index = tagEnd + 1
                        continue
                    }

                    tag.equals("/p", ignoreCase = true) -> {
                        builder.append(paragraphReplacement)
                        index = tagEnd + 1
                        continue
                    }
                }
            }
        }
        builder.append(value[index])
        index += 1
    }
    return builder.toString()
}

internal fun stripHtmlTagsLinear(value: String): String {
    if (value.indexOf('<') == -1) return value
    val builder = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        if (value[index] == '<') {
            val tagEnd = findBoundedHtmlTagEnd(value, index)
            if (tagEnd != -1) {
                index = tagEnd + 1
                continue
            }
        }
        builder.append(value[index])
        index += 1
    }
    return builder.toString()
}

private fun findBoundedHtmlTagEnd(value: String, startIndex: Int): Int {
    val limit = minOf(value.length, startIndex + MAX_HTML_TAG_SCAN_CHARS + 1)
    var index = startIndex + 1
    while (index < limit) {
        when (value[index]) {
            '>' -> return index
            '<' -> return -1
        }
        index += 1
    }
    return -1
}
