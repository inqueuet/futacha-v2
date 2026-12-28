package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.parser.HtmlEntityDecoder
import com.valoser.futacha.shared.util.FUTABA_COMPAT_IMAGE_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_VIDEO_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.CanonicalThreadUrl

/** A link range in the text rendered by the compatibility thread view. */
data class ClassicInlineLink(
    val start: Int,
    val endExclusive: Int,
    val url: String
)

sealed interface ClassicInlineUrlRoute {
    data class RegisteredThread(
        val thread: CanonicalThreadUrl,
        val boardKey: String
    ) : ClassicInlineUrlRoute

    data class UnregisteredThread(val thread: CanonicalThreadUrl) : ClassicInlineUrlRoute
    data object External : ClassicInlineUrlRoute
}

/**
 * Mirrors reference app's reply-link routing: Futaba thread URLs stay inside
 * the reader only when their board is registered; every other URL is external.
 */
fun resolveCompatInlineUrlRoute(
    rawUrl: String,
    registeredBoardsByCanonicalUrl: Map<String, String>
): ClassicInlineUrlRoute {
    val thread = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(rawUrl) ?: return ClassicInlineUrlRoute.External
    val boardKey = registeredBoardsByCanonicalUrl[thread.canonicalBoardUrl]
        ?: return ClassicInlineUrlRoute.UnregisteredThread(thread)
    return ClassicInlineUrlRoute.RegisteredThread(thread, boardKey)
}

/**
 * Characters a URL in post text may continue with: printable ASCII except `"`, `'`, `<` and `>`.
 * `\s` does not match the full-width space, so the former `[^\s<>"']` ran on through
 * "https://…/1.jpg　これ" (and through full-width brackets, 。 and any following Japanese text),
 * which broke the extension check and handed a broken URL to the browser.
 */
internal const val CLASSIC_URL_BODY_CHAR_CLASS = "[\\x21\\x23-\\x26\\x28-\\x3B\\x3D\\x3F-\\x7E]"

private val classicInlineUrlRegex = Regex(
    "https?://$CLASSIC_URL_BODY_CHAR_CLASS+",
    RegexOption.IGNORE_CASE
)
// 2ch-style "ttp://" / "ttps://" (leading "h" dropped to avoid auto-linking). The text stays as
// written; only the URL handed to the browser gets the missing "h". The lookbehind keeps the
// "ttp://" inside a normal "http://" from matching.
private val classicSchemelessUrlRegex = Regex(
    "(?<![A-Za-z0-9])ttps?://$CLASSIC_URL_BODY_CHAR_CLASS+",
    RegexOption.IGNORE_CASE
)
private val classicBareApuSmallFileRegex = Regex(
    "(?:^|[^A-Za-z0-9])((?:fu\\p{Nd}+|f\\p{Nd}+)\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))(?![A-Za-z0-9])",
    RegexOption.IGNORE_CASE
)
// あぷ・あぷ小 also hold text, archives, music and documents (`fu1234567.txt`, `f123456.zip`): their bare names open the
// file itself (in the browser), as the media names do. A file number of 4+ digits and an extension starting with a
// letter keep ordinary text such as "f2.50" out.
private val classicBareApuFileRegex = Regex(
    "(?:^|[^A-Za-z0-9])((?:fu\\p{Nd}{4,}|f\\p{Nd}{4,})\\.[a-z][0-9a-z]{1,4})(?![A-Za-z0-9])",
    RegexOption.IGNORE_CASE
)

/** Bare あぷ / あぷ小 file names in [plainText] (any file type), with the file's URL. */
fun classicBareApuFileLinks(plainText: String): List<ClassicInlineLink> =
    classicBareApuFileRegex.eachMatch(plainText).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).mapNotNull { match ->
        val fileName = match.groupValues.getOrNull(1) ?: return@mapNotNull null
        val start = match.range.first + match.value.indexOf(fileName)
        ClassicInlineLink(
            start = start,
            endExclusive = start + fileName.length,
            url = "https://dec.2chan.net/${if (fileName.startsWith("fu", ignoreCase = true)) "up2" else "up"}/src/$fileName"
        )
    }.toList()

private val classicBareSioFileRegex = Regex(
    "(?:^|[^A-Za-z0-9])(s[apusqz]\\p{Nd}{5,10}(?:\\.[0-9a-z]{2,4})?)(?![A-Za-z0-9])",
    RegexOption.IGNORE_CASE
)
private val classicBareVoirodaFileRegex = Regex(
    "(?:^|[^A-Za-z0-9])(vo\\p{Nd}{1,6}\\.(?:mp3|wav|webm|mp4|ccs))(?![A-Za-z0-9])",
    RegexOption.IGNORE_CASE
)
private val classicAnchorRegex = Regex(
    """(?ius)<a(?![A-Za-z0-9_])[^>]*(?<![A-Za-z0-9_])href[${REGEX_SPACE}]*=[${REGEX_SPACE}]*(['\"])(.*?)\1[^>]*>(.*?)</a[${REGEX_SPACE}]*>"""
)
private val classicInlineUrlSchemes = setOf("http://", "https://")
private const val CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN = 256
private const val CLASSIC_INLINE_LINK_MAX_RESULTS = 512

/**
 * Finds URLs that are visible in a post body, including normal Futaba
 * autolinks whose `<a>` label is not itself the URL. The returned offsets are
 * offsets in [String.toCompatPlainText], which is the text shown by Compose.
 */
fun classicInlineLinks(messageHtml: String): List<ClassicInlineLink> {
    val plainText = postBodyHtmlFor(messageHtml, PostTextUse.ON_SCREEN).toCompatPlainTextCached()
    if (plainText.isBlank()) return emptyList()

    val links = mutableListOf<ClassicInlineLink>()
    classicInlineUrlRegex.eachMatch(plainText).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).forEach { match ->
        val url = normalizeCompatInlineUrl(match.value) ?: return@forEach
        val end = match.range.first + url.length
        links += ClassicInlineLink(match.range.first, end, url)
    }
    classicSchemelessUrlRegex.eachMatch(plainText).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).forEach { match ->
        val opened = normalizeCompatInlineUrl("h${match.value}") ?: return@forEach
        // `opened` carries one extra leading "h"; the displayed range is the original text.
        val end = match.range.first + opened.length - 1
        links += ClassicInlineLink(match.range.first, end, opened)
    }

    // up2 often displays only `fu1234567.jpg` in the post body. Keep that
    // filename tappable even when the cached HTML has no anchor or image tag.
    classicBareApuSmallFileRegex.eachMatch(plainText).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).forEach { match ->
        val fileName = match.groupValues.getOrNull(1) ?: return@forEach
        val start = match.range.first + match.value.indexOf(fileName)
        links += ClassicInlineLink(
            start = start,
            endExclusive = start + fileName.length,
            url = "https://dec.2chan.net/${if (fileName.startsWith("fu", ignoreCase = true)) "up2" else "up"}/src/$fileName"
        )
    }

    // Any other file of the uploaders (txt, zip, mp3, pdf…): the media names above already took theirs.
    links += classicBareApuFileLinks(plainText)

    classicBareSioFileRegex.eachMatch(plainText).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).forEach { match ->
        val fileName = match.groupValues.getOrNull(1) ?: return@forEach
        val start = match.range.first + match.value.indexOf(fileName)
        links += ClassicInlineLink(
            start = start,
            endExclusive = start + fileName.length,
            url = buildCompatSioUrl(fileName)
        )
    }
    classicBareVoirodaFileRegex.eachMatch(plainText).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).forEach { match ->
        val fileName = match.groupValues.getOrNull(1) ?: return@forEach
        val start = match.range.first + match.value.indexOf(fileName)
        links += ClassicInlineLink(
            start = start,
            endExclusive = start + fileName.length,
            url = "https://voiroda.git-server.com/v/$fileName"
        )
    }

    var labelSearchStart = 0
    classicAnchorRegex.eachMatch(messageHtml).take(CLASSIC_INLINE_LINK_MAX_MATCHES_PER_PATTERN).forEach { match ->
        val url = normalizeCompatInlineUrl(match.groupValues[2]) ?: return@forEach
        // あいもげ's poll options and pages are found on their own lines below (a same word earlier in the body is not one).
        if (url.startsWith(com.valoser.futacha.shared.network.aimoge.AIMOGE_POLL_LINK_PREFIX) ||
            url.startsWith(com.valoser.futacha.shared.network.aimoge.AIMOGE_PAGE_LINK_PREFIX)) return@forEach
        val label = match.groupValues[3].toCompatPlainText().trim()
        if (label.isBlank()) return@forEach
        // The label is looked for only from where the text before this anchor ends: the same words earlier in the body
        // are not the anchor's (they took its link before). Where the shown text rewrites across the anchor (an あぷ
        // label), the search starts where the two still agree.
        val before = postBodyHtmlFor(messageHtml, PostTextUse.ON_SCREEN).substring(0, match.range.first).toCompatPlainText()
        val agreed = before.commonPrefixWith(plainText).length
        val labelStart = plainText.indexOf(label, maxOf(labelSearchStart, agreed))
        if (labelStart < 0) return@forEach
        labelSearchStart = labelStart + label.length
        links += ClassicInlineLink(labelStart, labelStart + label.length, url)
    }

    // A poll option keeps its characters over an address its label may look like: pressing it answers the poll.
    val pollOptions = com.valoser.futacha.shared.network.aimoge.aimogeInAppLinks(messageHtml, plainText)
    val polls = com.valoser.futacha.shared.util.TakenRanges.covering(pollOptions.map { it.first }, Unit)
    links.removeAll { polls.touches(it.start, it.endExclusive) }
    pollOptions.forEach { (range, url) -> links += ClassicInlineLink(range.first, range.last + 1, url) }

    val sorted = links
        .distinct()
        .sortedWith(compareBy<ClassicInlineLink> { it.start }.thenByDescending { it.endExclusive })
    val accepted = ArrayList<ClassicInlineLink>(minOf(sorted.size, CLASSIC_INLINE_LINK_MAX_RESULTS))
    var previousAcceptedEnd = -1
    for (link in sorted) {
        if (accepted.size >= CLASSIC_INLINE_LINK_MAX_RESULTS) break
        // Sorting by start (and longest first for equal starts) means only the
        // last accepted end is needed to reject every overlapping range.
        if (link.start >= previousAcceptedEnd) {
            accepted += link
            previousAcceptedEnd = link.endExclusive
        }
    }
    return accepted
}

private fun buildCompatSioUrl(fileName: String): String {
    val lower = fileName.lowercase()
    val base = when {
        lower.startsWith("sa") -> "http://www.nijibox6.com/futabafiles/001/src/"
        lower.startsWith("sp") -> "http://www.nijibox2.com/futabafiles/003/src/"
        lower.startsWith("su") -> "http://www.nijibox5.com/futabafiles/tubu/src/"
        lower.startsWith("ss") -> "http://www.nijibox5.com/futabafiles/kobin/src/"
        lower.startsWith("sq") -> "http://www.nijibox6.com/futabafiles/mid/src/"
        else -> "http://www.siokarabin.com/futabafiles/big/src/"
    }
    val extension = fileName.substringAfterLast('.', "").lowercase()
    val canOpenAsMedia = extension in (FUTABA_COMPAT_IMAGE_EXTENSIONS + FUTABA_COMPAT_VIDEO_EXTENSIONS)
    return if (canOpenAsMedia) "$base$fileName" else "$base$fileName.html"
}

private fun normalizeCompatInlineUrl(raw: String): String? {
    val decoded = HtmlEntityDecoder.decode(raw.trim())
    if (classicInlineUrlSchemes.none { decoded.startsWith(it, ignoreCase = true) }) return null
    val value = trimCompatInlineUrlEnd(decoded)
    return value.takeIf { it.length > "https://".length }
}

/**
 * Do not make sentence punctuation part of the browser URL. Keep balanced
 * parentheses because they are common in Wikipedia and documentation URLs
 * (`.../wiki/A_(B)`), but drop a closing one that has no opener (`(see https://x/y)`).
 */
internal fun trimCompatInlineUrlEnd(raw: String): String {
    var value = raw
    while (value.isNotEmpty() && value.last() in ".,!?;:、。，．！？」』".toCharArray()) {
        value = value.dropLast(1)
    }
    while (value.endsWith(")") && value.count { it == ')' } > value.count { it == '(' }) {
        value = value.dropLast(1)
    }
    return value
}
