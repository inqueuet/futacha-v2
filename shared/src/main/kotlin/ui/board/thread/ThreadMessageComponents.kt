package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.text.eachMatch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.CLASSIC_URL_BODY_CHAR_CLASS
import com.valoser.futacha.shared.classic.trimCompatInlineUrlEnd
import kotlinx.coroutines.sync.Mutex
import com.valoser.futacha.shared.parser.messageHtmlToLines
import com.valoser.futacha.shared.ui.board.AIMOGE_SPOILER_TAG
import com.valoser.futacha.shared.ui.board.BodyLink
import com.valoser.futacha.shared.ui.board.BodyLinkTouches
import com.valoser.futacha.shared.util.TakenRanges
import com.valoser.futacha.shared.ui.board.rememberBodyLinks
import com.valoser.futacha.shared.ui.board.rememberBodyLongPress
import com.valoser.futacha.shared.ui.board.aimogeHiddenTextSemantics
import com.valoser.futacha.shared.ui.board.DiceColorState
import com.valoser.futacha.shared.ui.board.LocalFutabaThreadColors
import com.valoser.futacha.shared.ui.board.aimogeTextDecorations
import com.valoser.futacha.shared.ui.board.toggleAimogeSpoiler
import com.valoser.futacha.shared.ui.board.withAimogeDecorations

private const val QUOTE_ANNOTATION_TAG = "quote"

internal const val URL_ANNOTATION_TAG = "url"

private const val THREAD_MESSAGE_ANNOTATION_CACHE_MAX_ENTRIES = 512

private const val THREAD_MESSAGE_ANNOTATION_CACHE_MAX_BYTES = 2 * 1024 * 1024

private const val THREAD_MESSAGE_URL_ANNOTATION_MAX_MATCHES = 64

private const val THREAD_MESSAGE_QUOTE_REFERENCE_MAX_COUNT = 512

private const val THREAD_MESSAGE_QUOTE_TARGET_MAX_COUNT = 256

// ASCII URL characters only: a full-width space, 。, full-width brackets or following Japanese text
// end the URL. Closing parentheses and sentence punctuation are trimmed like the としあき(仮) links.
private val URL_REGEX = Regex("https?://$CLASSIC_URL_BODY_CHAR_CLASS+", RegexOption.IGNORE_CASE)

// The lookbehind keeps the "ttps://" inside a normal "https://" from being linked a second time.
private val SCHEMELESS_URL_REGEX = Regex("(?<![A-Za-z0-9])ttps?://$CLASSIC_URL_BODY_CHAR_CLASS+", RegexOption.IGNORE_CASE)

private val URL_LINK_TEXT_REGEX = Regex("""URL(?:ﾘﾝｸ|リンク)\(([^)]+)\)""", RegexOption.IGNORE_CASE)

private data class UrlMatch(
    val url: String,
    val range: IntRange
)

private data class ThreadMessageQuoteCacheKey(
    val text: String,
    val targetPostIds: List<String>
)

private class ThreadMessageTextLayoutHolder {
    var value: TextLayoutResult? = null
}

private data class ThreadMessageAnnotationCacheKey(
    val messageHtml: String,
    val quoteReferences: List<ThreadMessageQuoteCacheKey>,
    val quoteColor: Color,
    val linkColor: Color
)

private class ThreadMessageAnnotationCache(
    private val maxEntries: Int,
    private val maxBytes: Int
) {
    // A text too large for the cache is used once and pushes nothing out (SizedLru checks the one item first).
    private val entries = com.valoser.futacha.shared.util.SizedLru<ThreadMessageAnnotationCacheKey, AnnotatedString>(
        maxEntries, maxBytes.toLong(), ::estimateEntryBytes
    )
    private val mutex = Mutex()

    fun peek(key: ThreadMessageAnnotationCacheKey): AnnotatedString? {
        if (!mutex.tryLock()) return null
        // A hit becomes the most recently used, so eviction stays least-recently-used.
        return try { entries.get(key) } finally { mutex.unlock() }
    }

    fun getOrBuild(key: ThreadMessageAnnotationCacheKey, build: () -> AnnotatedString): AnnotatedString {
        peek(key)?.let { return it }
        val value = build()
        if (mutex.tryLock()) {
            try { val _ = entries.put(key, value) } finally { mutex.unlock() }
        }
        return value
    }

    private fun estimateEntryBytes(
        key: ThreadMessageAnnotationCacheKey,
        value: AnnotatedString
    ): Long {
        val quoteChars = key.quoteReferences.fold(0L) { total, quote ->
            quote.targetPostIds.fold(total + quote.text.length.toLong()) { nestedTotal, id ->
                (nestedTotal + id.length.toLong()).coerceAtMost(Long.MAX_VALUE / 2L)
            }
        }
        val totalChars = (key.messageHtml.length.toLong() + value.text.length.toLong() + quoteChars)
            .coerceAtMost(Long.MAX_VALUE / 2L)
        return totalChars * 2L
    }
}

private val threadMessageAnnotationBaseCache = ThreadMessageAnnotationCache(
    maxEntries = THREAD_MESSAGE_ANNOTATION_CACHE_MAX_ENTRIES,
    maxBytes = THREAD_MESSAGE_ANNOTATION_CACHE_MAX_BYTES
)

@Composable
internal fun ThreadMessageText(
    messageHtml: String,
    isDeleted: Boolean,
    quoteReferences: List<QuoteReference>,
    onQuoteClick: (QuoteReference) -> Unit,
    onUrlClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    highlightRanges: List<IntRange> = emptyList(),
    bodyTextSize: ThreadBodyTextSize = ThreadBodyTextSize.Standard,
    // A link takes its touch-down, so the enclosing clickable never sees a press on one: a long press on a link that
    // is neither a URL nor an opening quote (a spoiler, or a quote under 関連レス) is handed back through this. Presses
    // off the links reach the enclosing clickable (the post card) unless [onPlainTap] installs a tap detector here.
    onPlainLongPress: (() -> Unit)? = null,
    quoteLongPressOpensMenu: Boolean = false,
    onPlainTap: (() -> Unit)? = null
) {
    val latestPlainLongPress = rememberUpdatedState(onPlainLongPress)
    val latestPlainTap = rememberUpdatedState(onPlainTap)
    val threadColors = LocalFutabaThreadColors.current
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.secondary.copy(alpha = 0.32f)
    )
    val annotationCacheKey = remember(
        messageHtml,
        quoteReferences,
        threadColors.quote,
        threadColors.link
    ) {
        buildThreadMessageAnnotationCacheKey(
            messageHtml,
            quoteReferences,
            quoteColor = threadColors.quote,
            linkColor = threadColors.link
        )
    }
    val baseAnnotated = remember(annotationCacheKey) {
        threadMessageAnnotationBaseCache.getOrBuild(annotationCacheKey) {
            buildAnnotatedMessageBase(messageHtml,
                quoteReferences.take(THREAD_MESSAGE_QUOTE_REFERENCE_MAX_COUNT),
                quoteColor = threadColors.quote, linkColor = threadColors.link)
        }
    }
    var revealedSpoilers by remember(messageHtml) { mutableStateOf(emptySet<Int>()) }
    val aimogeDecorations = remember(messageHtml) { aimogeTextDecorations(messageHtml) }
    val spoilerCover = MaterialTheme.colorScheme.onSurfaceVariant
    val diceColor = DiceColorState.color
    val annotated = remember(baseAnnotated, isDeleted, highlightRanges, highlightStyle, aimogeDecorations, revealedSpoilers, spoilerCover, diceColor) {
        threadMessageShownText(baseAnnotated, isDeleted, highlightRanges, highlightStyle, aimogeDecorations, revealedSpoilers,
            spoilerCover, diceColor)
    }

    val textColor = MaterialTheme.colorScheme.onSurface
    val baseTextStyle = MaterialTheme.typography.bodyMedium
    val textSizeTokens = remember(bodyTextSize, baseTextStyle.fontSize, baseTextStyle.lineHeight) {
        resolveThreadTextSizeTokens(
            size = bodyTextSize,
            standardFontSize = baseTextStyle.fontSize,
            standardLineHeight = baseTextStyle.lineHeight,
            fallbackFontSize = 14.sp,
            fallbackLineHeight = 20.sp
        )
    }
    val textLayoutResult = remember { ThreadMessageTextLayoutHolder() }
    val showUrlMenu = com.valoser.futacha.shared.ui.rememberBodyUrlMenu(onUrlClick)
    val latestUrlClick = rememberUpdatedState(onUrlClick)
    val latestQuoteClick = rememberUpdatedState(onQuoteClick)
    fun quoteOf(link: BodyLink?): QuoteReference? = link?.takeIf { it.tag == QUOTE_ANNOTATION_TAG }?.item?.toIntOrNull()
        ?.let { quoteReferences.getOrNull(it) }?.takeIf { it.targetPostIds.isNotEmpty() }
    // Owner 2026-12-09 (standard components): URLs, quotes and spoilers are links, so a tap opens one only on its own
    // characters (not in the blank space beside its line) and TalkBack lists each link. A quote without a target stays text.
    val keep = remember(quoteReferences) { { link: BodyLink -> link.tag != QUOTE_ANNOTATION_TAG || quoteOf(link) != null } }
    val links = rememberBodyLinks(annotated, THREAD_MESSAGE_LINK_TAGS, keep) { link ->
        when (link.tag) {
            AIMOGE_SPOILER_TAG -> link.item.toIntOrNull()?.let { revealedSpoilers = toggleAimogeSpoiler(revealedSpoilers, it) }
            URL_ANNOTATION_TAG -> latestUrlClick.value(link.item)
            else -> quoteOf(link)?.let { latestQuoteClick.value(it) }
        }
    }
    // A long press on a URL opens its menu and one on a quote opens the quote (unless the quote's menu is wanted). Off
    // the links the touch is the enclosing clickable's (the post card's combinedClickable, owner 2026-12-09: standard
    // parts), which gives its own long click, haptic and pressed state.
    val longPress = rememberBodyLongPress(links, { textLayoutResult.value }, felt = true) { link ->
        val quote = quoteOf(link)
        when {
            link == null -> null
            link.tag == URL_ANNOTATION_TAG -> { { showUrlMenu(link.item) } }
            quote != null && !quoteLongPressOpensMenu -> { { latestQuoteClick.value(quote) } }
            else -> latestPlainLongPress.value
        }
    }
    BodyLinkTouches {
        Text(
            modifier = modifier
                .then(longPress)
                .then(
                    if (onPlainTap != null) {
                        Modifier.pointerInput(Unit) {
                            // A tap off the links for a caller without an enclosing clickable (the links take theirs first).
                            detectTapGestures(onTap = { latestPlainTap.value?.invoke() })
                        }
                    } else {
                        Modifier
                    }
                )
                .aimogeHiddenTextSemantics(annotated, revealedSpoilers) { revealedSpoilers = it },
            text = links.text,
            style = baseTextStyle.copy(
                color = textColor,
                fontSize = textSizeTokens.fontSize,
                lineHeight = textSizeTokens.lineHeight
            ),
            onTextLayout = { textLayoutResult.value = it }
        )
    }
}

/** The tags a body's links are made from, in order: a URL keeps the characters a quote line also covers. */
private val THREAD_MESSAGE_LINK_TAGS = listOf(URL_ANNOTATION_TAG, QUOTE_ANNOTATION_TAG)

internal data class ThreadTextSizeTokens(
    val fontSize: TextUnit,
    val lineHeight: TextUnit
)

internal fun resolveThreadTextSizeTokens(
    size: ThreadBodyTextSize,
    standardFontSize: TextUnit,
    standardLineHeight: TextUnit,
    fallbackFontSize: TextUnit,
    fallbackLineHeight: TextUnit
): ThreadTextSizeTokens {
    val fontSizeDelta = when (size) {
        ThreadBodyTextSize.Small -> -1f
        ThreadBodyTextSize.Standard -> 0f
        ThreadBodyTextSize.Large -> 3f
        ThreadBodyTextSize.ExtraLarge -> 5f
    }
    val lineHeightDelta = when (size) {
        ThreadBodyTextSize.Small -> -2f
        ThreadBodyTextSize.Standard -> 0f
        ThreadBodyTextSize.Large -> 4f
        ThreadBodyTextSize.ExtraLarge -> 7f
    }
    return ThreadTextSizeTokens(
        fontSize = standardFontSize.applyThreadTextSizeDelta(fallbackFontSize, fontSizeDelta, minValue = 10f),
        lineHeight = standardLineHeight.applyThreadTextSizeDelta(fallbackLineHeight, lineHeightDelta, minValue = 12f)
    )
}

private fun TextUnit.applyThreadTextSizeDelta(
    fallback: TextUnit,
    delta: Float,
    minValue: Float
): TextUnit {
    val base = takeOrFallback(fallback)
    return (base.value + delta).coerceAtLeast(minValue).sp
}

private fun TextUnit.takeOrFallback(fallback: TextUnit): TextUnit {
    return if (this == TextUnit.Unspecified) fallback else this
}

private fun buildThreadMessageAnnotationCacheKey(
    messageHtml: String,
    quoteReferences: List<QuoteReference>,
    quoteColor: Color,
    linkColor: Color
): ThreadMessageAnnotationCacheKey {
    return ThreadMessageAnnotationCacheKey(
        messageHtml = messageHtml,
        quoteReferences = quoteReferences.take(THREAD_MESSAGE_QUOTE_REFERENCE_MAX_COUNT).map { reference ->
            ThreadMessageQuoteCacheKey(
                text = reference.text,
                targetPostIds = reference.targetPostIds.take(THREAD_MESSAGE_QUOTE_TARGET_MAX_COUNT)
            )
        },
        quoteColor = quoteColor,
        linkColor = linkColor
    )
}

private fun isThreadMessageQuoteLine(content: String): Boolean =
    content.startsWith(">") || content.startsWith("＞")

/**
 * The reference each quoted line opens, by line index. The parser merges consecutive lines that
 * quote the same post's text into one reference and creates none for lines it cannot resolve, so
 * "the N-th quote line is reference N" drifted and opened the wrong reply. A line belongs to the
 * reference whose text holds that line (trimmed, as the parser stored it); only when no text
 * matches and the counts agree is the old positional pairing used.
 */
internal fun assignThreadMessageQuoteReferences(
    lines: List<String>,
    references: List<QuoteReference>
): Map<Int, Int> {
    if (references.isEmpty()) return emptyMap()
    val quoteLineIndexes = lines.indices.filter { isThreadMessageQuoteLine(lines[it].trimEnd()) }
    val positionalPairing = quoteLineIndexes.size == references.size
    val result = LinkedHashMap<Int, Int>()
    var cursor = 0
    quoteLineIndexes.forEachIndexed { ordinal, lineIndex ->
        val wanted = lines[lineIndex].trim()
        var matched: Int? = null
        if (wanted.isNotEmpty()) {
            for (candidate in cursor until references.size) {
                val reference = references[candidate]
                if (reference.targetPostIds.isEmpty()) continue
                if (reference.text.trim() == wanted || reference.text.lineSequence().any { it.trim() == wanted }) {
                    matched = candidate
                    break
                }
            }
        }
        val chosen = matched ?: ordinal.takeIf { positionalPairing && references[it].targetPostIds.isNotEmpty() }
        if (chosen != null) {
            result[lineIndex] = chosen
            cursor = chosen
        }
    }
    return result
}

internal fun buildAnnotatedMessageBase(
    html: String,
    quoteReferences: List<QuoteReference>,
    quoteColor: Color,
    linkColor: Color
): AnnotatedString {
    val lines = messageHtmlToLines(html)
    val urlMatches = mutableListOf<UrlMatch>()
    val referenceIndexByLine = assignThreadMessageQuoteReferences(lines, quoteReferences)
    val built = buildAnnotatedString {
        lines.forEachIndexed { index, line ->
            val content = line.trimEnd()
            val isQuote = isThreadMessageQuoteLine(content)
            if (isQuote) {
                val spanStyle = SpanStyle(color = quoteColor, fontWeight = FontWeight.SemiBold)
                val referenceIndex = referenceIndexByLine[index]
                if (referenceIndex != null) {
                    pushStringAnnotation(QUOTE_ANNOTATION_TAG, referenceIndex.toString())
                    appendStyledText(content, spanStyle)
                    pop()
                } else {
                    appendStyledText(content, spanStyle)
                }
            } else {
                appendStyledText(content, SpanStyle())
            }
            if (index != lines.lastIndex) {
                append("\n")
            }
        }
    }
    val builtText = built.toString()
    // A poll option keeps its characters over an address its label may look like: pressing it answers the poll.
    val pollOptions = com.valoser.futacha.shared.network.aimoge.aimogeInAppLinks(html, builtText)
    urlMatches.addThreadMessageUrlMatches(URL_REGEX.eachMatch(builtText)) { match ->
        threadMessageUrlMatch(match, prefix = "")
    }
    urlMatches.addThreadMessageUrlMatches(SCHEMELESS_URL_REGEX.eachMatch(builtText)) { match ->
        threadMessageUrlMatch(match, prefix = "h")
    }
    urlMatches.addThreadMessageUrlMatches(URL_LINK_TEXT_REGEX.eachMatch(builtText)) { match ->
        val target = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: return@addThreadMessageUrlMatches null
        val normalized = if (target.startsWith("http")) target else "https://$target"
        UrlMatch(url = normalized, range = match.range)
    }
    // Bare あぷ / あぷ小 names (`fu1234567.txt`, `f123456.zip`, `fu1234567.jpg`): tappable, opening the file itself.
    // ふたちゃ linked only full URLs, so a non-image file named in a post could not be opened at all. A name inside an
    // address found above stays part of that address.
    val found = TakenRanges.covering(urlMatches.map { it.range }, Unit)
    com.valoser.futacha.shared.classic.classicBareApuFileLinks(builtText).forEach { link ->
        if (!found.touches(link.start, link.endExclusive)) urlMatches += UrlMatch(url = link.url, range = link.start until link.endExclusive)
    }
    val polls = TakenRanges.covering(pollOptions.map { it.first }, Unit)
    urlMatches.removeAll { polls.touches(it.range.first, it.range.last + 1) }
    pollOptions.forEach { (range, url) -> urlMatches += UrlMatch(url = url, range = range) }
    val distinct = urlMatches
        .sortedBy { it.range.first }
        .distinctBy { it.range.first to it.range.last }
    val builder = AnnotatedString.Builder(built)
    distinct.forEach { match ->
        builder.addStringAnnotation(
            tag = URL_ANNOTATION_TAG,
            annotation = match.url,
            start = match.range.first,
            end = match.range.last + 1
        )
        builder.addStyle(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline
            ),
            start = match.range.first,
            end = match.range.last + 1
        )
    }
    return builder.toAnnotatedString()
}

/** The trimmed URL of [match] (balanced parentheses kept, trailing punctuation dropped) and its range. */
internal fun threadMessageUrlRange(matchValue: String, matchStart: Int): IntRange? {
    val trimmed = trimCompatInlineUrlEnd(matchValue)
    if (trimmed.isEmpty() || !trimmed.contains("://") || trimmed.substringAfter("://").isEmpty()) return null
    return matchStart until (matchStart + trimmed.length)
}

private fun threadMessageUrlMatch(match: MatchResult, prefix: String): UrlMatch? {
    val range = threadMessageUrlRange(match.value, match.range.first) ?: return null
    val url = prefix + trimCompatInlineUrlEnd(match.value)
    return UrlMatch(url = url, range = range)
}

private inline fun MutableList<UrlMatch>.addThreadMessageUrlMatches(
    matches: Sequence<MatchResult>,
    transform: (MatchResult) -> UrlMatch?
) {
    for (match in matches) {
        if (size >= THREAD_MESSAGE_URL_ANNOTATION_MAX_MATCHES) return
        transform(match)?.let(::add)
    }
}

/**
 * The body as shown: the deletion notices and the search highlights first, then the あいもげ decorations last, so the
 * cover of hidden text is the last style of its characters (a highlight drawn after it showed the hidden text) and the
 * hidden characters are not in the text at all ([withAimogeDecorations]). The decorations keep every offset, so the
 * notices and highlights found in the base text stay on their characters.
 */
internal fun threadMessageShownText(
    base: AnnotatedString,
    isDeleted: Boolean,
    highlightRanges: List<IntRange>,
    highlightStyle: SpanStyle,
    decorations: List<com.valoser.futacha.shared.ui.board.AimogeDecoration>,
    revealed: Set<Int>,
    cover: Color,
    diceColor: Color?,
): AnnotatedString {
    val withNotices = if (isDeleted) AnnotatedString.Builder(base).apply {
        com.valoser.futacha.shared.model.postDeletionNoticeRanges(base.text).forEach { range ->
            addStyle(SpanStyle(color = Color.Red), range.first, range.last + 1)
        }
    }.toAnnotatedString() else base
    return applyHighlightsToAnnotatedMessage(withNotices, highlightRanges, highlightStyle)
        .withAimogeDecorations(decorations, revealed, cover, diceColor = diceColor)
}

private fun applyHighlightsToAnnotatedMessage(
    base: AnnotatedString,
    highlightRanges: List<IntRange>,
    highlightStyle: SpanStyle
): AnnotatedString {
    if (highlightRanges.isEmpty()) return base
    val normalizedHighlights = highlightRanges
        .filter { it.first >= 0 && it.last >= it.first }
        .sortedBy { it.first }
    if (normalizedHighlights.isEmpty()) return base
    if (base.text.isEmpty()) return base

    val builder = AnnotatedString.Builder(base)
    val textLastIndex = base.text.lastIndex
    normalizedHighlights.forEach { range ->
        val start = range.first.coerceIn(0, textLastIndex)
        val endExclusive = (range.last + 1).coerceIn(start + 1, base.text.length)
        builder.addStyle(highlightStyle, start, endExclusive)
    }
    return builder.toAnnotatedString()
}

private fun AnnotatedString.Builder.appendStyledText(
    text: String,
    style: SpanStyle
) {
    if (text.isEmpty()) return
    withStyle(style) {
        append(text)
    }
}
