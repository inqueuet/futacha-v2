package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.parser.HtmlEntityDecoder
import com.valoser.futacha.shared.util.replaceHtmlBreakTags
import com.valoser.futacha.shared.util.stripHtmlTagsLinear
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelHtml
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelText

internal fun messageHtmlToLines(html: String): List<String> {
    val normalized = replaceHtmlBreakTags(normalizeFutabaArchiveApuViewLabelHtml(html))
    val withoutTags = stripHtmlTagsLinear(normalized)
    val decoded = normalizeFutabaArchiveApuViewLabelText(HtmlEntityDecoder.decode(withoutTags))
    return decoded.lines()
}

internal fun messageHtmlToPlainText(html: String): String {
    return messageHtmlToLines(html)
        .joinToString("\n") { it.trimEnd() }
}
