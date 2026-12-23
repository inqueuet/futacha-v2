package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN

private const val FUTABA_ARCHIVE_APU_VIEW_OPEN_BRACKET_PATTERN =
    "(?:\\[|［|&#0*91;|&#x0*5b;|&lbrack;)"
private const val FUTABA_ARCHIVE_APU_VIEW_CLOSE_BRACKET_PATTERN =
    "(?:\\]|］|&#0*93;|&#x0*5d;|&rbrack;)"
private val futabaLinkLabelTextRegex = Regex(
    "(?iu)$FUTABA_ARCHIVE_APU_VIEW_OPEN_BRACKET_PATTERN[${REGEX_SPACE}]*link[${REGEX_SPACE}]*" +
        FUTABA_ARCHIVE_APU_VIEW_CLOSE_BRACKET_PATTERN,
)
// Preserve tags (especially href/src attributes) while removing visible labels.
private val futabaLinkLabelHtmlRegex = Regex(
    "<[^>]*>|${futabaLinkLabelTextRegex.pattern}",
    RegexOption.IGNORE_CASE,
)

private val futabaArchiveApuViewSpanRegex = Regex(
    pattern =
        "(?ius)(<a(?![A-Za-z0-9_])[^>]{0,1000}>[${REGEX_SPACE}]*((?:fu|f)\\p{Nd}+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))" +
            "[${REGEX_SPACE}]*</a[${REGEX_SPACE}]*>)[${REGEX_SPACE}]*<span(?![A-Za-z0-9_])[^>]{0,1000}>[${REGEX_SPACE}]*" +
            "$FUTABA_ARCHIVE_APU_VIEW_OPEN_BRACKET_PATTERN[${REGEX_SPACE}]*見る[${REGEX_SPACE}]*" +
            "$FUTABA_ARCHIVE_APU_VIEW_CLOSE_BRACKET_PATTERN[${REGEX_SPACE}]*</span[${REGEX_SPACE}]*>",
)
private val futabaArchiveApuViewAdjacentRegex = Regex(
    pattern =
        "(?iu)((?:fu|f)\\p{Nd}+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))" +
            "([${REGEX_SPACE}]*</a[${REGEX_SPACE}]*>)?[${REGEX_SPACE}]*" +
            "$FUTABA_ARCHIVE_APU_VIEW_OPEN_BRACKET_PATTERN[${REGEX_SPACE}]*見る[${REGEX_SPACE}]*" +
            "$FUTABA_ARCHIVE_APU_VIEW_CLOSE_BRACKET_PATTERN" +
            "(?=[${REGEX_SPACE}]*(?:</a[${REGEX_SPACE}]*>|<br(?![A-Za-z0-9_])[^>]*>|</?(?:font|span|blockquote|div|p|td)(?![A-Za-z0-9_])[^>]*>|$))",
)
private val futabaArchiveApuViewPlainTextRegex = Regex(
    pattern =
        "(?iu)((?:fu|f)\\p{Nd}+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))[${REGEX_SPACE}]*" +
            "$FUTABA_ARCHIVE_APU_VIEW_OPEN_BRACKET_PATTERN[${REGEX_SPACE}]*見る[${REGEX_SPACE}]*" +
            "$FUTABA_ARCHIVE_APU_VIEW_CLOSE_BRACKET_PATTERN(?=[${REGEX_SPACE}]*(?:\\r?\\n|$))",
)

/**
 * Removes FTBucket's generated preview control from an あぷ／あぷ小 filename.
 *
 * Current captures use `<a>fu123.png</a><span ...>[見る]</span>`, while older
 * snapshots can contain the label inside the anchor or as bare text. Keep
 * ordinary prose and unrelated links intact by requiring both an uploader
 * filename and an HTML line/block boundary.
 */
fun normalizeFutabaArchiveApuViewLabelHtml(messageHtml: String): String {
    val withoutLinkLabel = futabaLinkLabelHtmlRegex.replace(messageHtml) { match ->
        if (match.value.startsWith('<')) match.value else ""
    }
    val withoutPreviewSpan = futabaArchiveApuViewSpanRegex.replace(withoutLinkLabel) { match ->
        match.groupValues[1]
    }
    return futabaArchiveApuViewAdjacentRegex.replace(withoutPreviewSpan) { match ->
        match.groupValues[1] + match.groupValues[2]
    }
}

/** Presentation fallback for legacy snapshots whose HTML tags were already removed. */
internal fun normalizeFutabaArchiveApuViewLabelText(text: String): String =
    futabaArchiveApuViewPlainTextRegex.replace(text) { match -> match.groupValues[1] }
        .replace(futabaLinkLabelTextRegex, "")
