package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.text.replaceEach
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.TakenRanges
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.network.aimoge.AIMOGE_DICE_CLASS
import com.valoser.futacha.shared.network.aimoge.AIMOGE_SPOILER_CLASS
import com.valoser.futacha.shared.parser.messageHtmlToLines

enum class AimogeDecorationKind { DICE, SPOILER }

/** A decorated range of one line of [messageHtmlToLines] (end exclusive). */
data class AimogeDecoration(
    val start: Int,
    val end: Int,
    val kind: AimogeDecorationKind,
    /** The decorated characters, checked when applied: the shown text can differ from the one counted (audit P2-L2). */
    val text: String? = null
)

private const val DICE_OPEN = ''
private const val DICE_CLOSE = ''
private const val SPOILER_OPEN = ''
private const val SPOILER_CLOSE = ''
private val decorationTagRegex = Regex("<(/?)(b|span|font)([${REGEX_SPACE}][^>]*)?>", RegexOption.IGNORE_CASE)

/** Futaba's dice result: `dice2d100=<font color="#ff0000">73 75 (148)</font>` (the font right after `diceNdM=`). */
private val futabaDiceBeforeFont = Regex("""dice\p{Nd}+d\p{Nd}+=[${REGEX_SPACE}]*$""", RegexOption.IGNORE_CASE)

/**
 * The dice and hidden-text ranges of each line of [messageHtmlToLines]`(html)`, or null when [html] has none (every
 * Futaba body). Lines and offsets match [messageHtmlToLines] exactly: the markers only ride along while the tags are
 * stripped and are taken out again.
 */
fun aimogeLineDecorations(
    html: String,
    toLines: (String) -> List<String> = ::messageHtmlToLines
): List<List<AimogeDecoration>>? {
    if (!html.contains(AIMOGE_DICE_CLASS) && !html.contains(AIMOGE_SPOILER_CLASS) && !html.contains("dice", ignoreCase = true)) return null
    // Each open tag with its name: a closing tag closes the latest open tag of its own name, so a stray </font> (or
    // </b>) does not close another kind of marker early (audit 2026-11-17 L4).
    val stack = ArrayList<Pair<String, Char?>>()
    val marked = decorationTagRegex.replaceEach(html) { match ->
        val closing = match.groupValues[1] == "/"
        val name = match.groupValues[2].lowercase()
        val attributes = match.groupValues[3]
        if (!closing) {
            val marker = when {
                name == "b" && attributes.contains("\"$AIMOGE_DICE_CLASS\"") -> DICE_OPEN
                name == "span" && attributes.contains("\"$AIMOGE_SPOILER_CLASS\"") -> SPOILER_OPEN
                name == "font" && futabaDiceBeforeFont.containsMatchIn(html.substring(maxOf(0, match.range.first - 24), match.range.first)) -> DICE_OPEN
                else -> null
            }
            stack.add(name to marker)
            marker?.toString() ?: match.value
        } else {
            val index = stack.indexOfLast { it.first == name }
            when (if (index < 0) null else stack.removeAt(index).second) {
                DICE_OPEN -> DICE_CLOSE.toString()
                SPOILER_OPEN -> SPOILER_CLOSE.toString()
                else -> match.value
            }
        }
    }
    if (marked == html) return null
    return toLines(marked).map { line ->
        val ranges = mutableListOf<AimogeDecoration>()
        val open = mutableMapOf<AimogeDecorationKind, Int>()
        val plain = StringBuilder()
        for (c in line) {
            val offset = plain.length
            when (c) {
                DICE_OPEN -> open[AimogeDecorationKind.DICE] = offset
                SPOILER_OPEN -> open[AimogeDecorationKind.SPOILER] = offset
                DICE_CLOSE -> open.remove(AimogeDecorationKind.DICE)?.let { if (offset > it) ranges += AimogeDecoration(it, offset, AimogeDecorationKind.DICE) }
                SPOILER_CLOSE -> open.remove(AimogeDecorationKind.SPOILER)?.let { if (offset > it) ranges += AimogeDecoration(it, offset, AimogeDecorationKind.SPOILER) }
                else -> plain.append(c)
            }
        }
        open.forEach { (kind, start) -> if (plain.length > start) ranges += AimogeDecoration(start, plain.length, kind) }
        ranges.map { it.copy(text = plain.substring(it.start, it.end)) }
    }
}

/** The annotation tag over hidden text; its item is the spoiler's index in the body. */
const val AIMOGE_SPOILER_TAG = "aimoge-spoiler"

/**
 * The absolute ranges of [aimogeLineDecorations] in a text built from those lines with `\n` between them, each line
 * cut to the length [lineLength] gives (for example `trimEnd`). Spoilers are numbered in body order.
 */
fun aimogeTextDecorations(
    html: String,
    toLines: (String) -> List<String> = ::messageHtmlToLines,
    lineLength: (index: Int, line: String) -> Int = { _, line -> line.trimEnd().length }
): List<AimogeDecoration> {
    val perLine = aimogeLineDecorations(html, toLines) ?: return emptyList()
    val lines = toLines(html)
    val result = mutableListOf<AimogeDecoration>()
    var base = 0
    lines.forEachIndexed { index, line ->
        val length = lineLength(index, line)
        perLine.getOrNull(index)?.forEach { d ->
            val end = minOf(d.end, length)
            if (end > d.start) result += AimogeDecoration(base + d.start, base + end, d.kind, d.text?.cutText(end - d.start))
        }
        base += length + 1
    }
    return result
}

/**
 * [this] with dice results in bold and hidden text covered until its index is in [revealed]. [decorations] are
 * absolute ranges in [this] ([aimogeTextDecorations]). A Futaba body (no decorations) is returned as it is.
 *
 * Hidden text is not in the answer at all: each of its characters is replaced by a mask character of the same kind
 * (line breaks and spaces kept), so every offset stays where it was, and nothing that reads the text (a search
 * highlight or a deletion notice styled over the cover, TalkBack, a copy) can show it. It was only covered with a
 * colour, and a highlight's background drawn later showed it. Give this the last style of the text. No URL, quote or
 * link annotation that touches hidden text is kept either (a long press read the address of a hidden URL into its
 * menu); only the hidden run's own mark stays, so a tap still reveals it.
 */
fun androidx.compose.ui.text.AnnotatedString.withAimogeDecorations(
    decorations: List<AimogeDecoration>,
    revealed: Set<Int>,
    coverColor: androidx.compose.ui.graphics.Color,
    firstSpoilerIndex: Int = 0,
    diceColor: androidx.compose.ui.graphics.Color? = DiceColorState.color
): androidx.compose.ui.text.AnnotatedString {
    if (decorations.isEmpty()) return this
    val builder = androidx.compose.ui.text.AnnotatedString.Builder(this)
    var spoilerIndex = firstSpoilerIndex
    decorations.forEach { original ->
        val d = aimogeCheckedRange(text, original)
        // A dice range that no longer matches the shown text gets no bold (it would land on other characters).
        if (d == null && original.kind == AimogeDecorationKind.DICE) return@forEach
        // A spoiler that no longer matches is covered on the safe side: from its start to the end of that line.
        val range = d ?: aimogeSafeSpoilerRange(text, original) ?: return@forEach
        val end = minOf(range.end, length)
        if (end <= range.start) return@forEach
        when (range.kind) {
            AimogeDecorationKind.DICE -> builder.addStyle(
                androidx.compose.ui.text.SpanStyle(
                    color = diceColor ?: androidx.compose.ui.graphics.Color.Unspecified,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                ), range.start, end
            )
            AimogeDecorationKind.SPOILER -> {
                val index = spoilerIndex++
                builder.addStringAnnotation(AIMOGE_SPOILER_TAG, index.toString(), range.start, end)
                if (index !in revealed) {
                    builder.addStyle(androidx.compose.ui.text.SpanStyle(color = coverColor, background = coverColor), range.start, end)
                }
            }
        }
    }
    val decorated = builder.toAnnotatedString()
    val hidden = decorated.aimogeHiddenRanges(revealed)
    if (hidden.isEmpty()) return decorated
    val masked = StringBuilder(decorated.text)
    hidden.forEach { range -> for (i in range) masked.setCharAt(i, aimogeMaskOf(masked[i])) }
    return decorated.withSameLengthText(masked.toString(), hidden)
}

/** The ranges of hidden text in [this] (as [withAimogeDecorations] marked them) whose index is not in [revealed]. */
fun androidx.compose.ui.text.AnnotatedString.aimogeHiddenRanges(revealed: Set<Int>): List<IntRange> =
    getStringAnnotations(AIMOGE_SPOILER_TAG, 0, length)
        .filter { it.item.toIntOrNull()?.let { index -> index !in revealed } ?: true }
        .map { it.start until it.end }

/**
 * What a screen reader says for [this]: each run of hidden text (not in [revealed]) as 「隠し文字」, the rest as shown.
 * Null when nothing is hidden (the text itself is read then).
 */
fun androidx.compose.ui.text.AnnotatedString.aimogeSpokenText(revealed: Set<Int>): String? {
    val hidden = aimogeHiddenRanges(revealed).sortedBy { it.first }
    if (hidden.isEmpty()) return null
    val spoken = StringBuilder()
    var at = 0
    hidden.forEach { range ->
        if (range.first > at) spoken.append(text, at, range.first)
        if (range.first >= at) spoken.append(AIMOGE_HIDDEN_SPOKEN)
        at = maxOf(at, range.last + 1)
    }
    if (at < length) spoken.append(text, at, length)
    return spoken.toString()
}

internal const val AIMOGE_HIDDEN_SPOKEN = com.valoser.futacha.shared.util.POST_HIDDEN_TEXT_MARK

/**
 * What a screen reader is given for a body [shown] by [withAimogeDecorations]: each run of hidden text is read as
 * 「隠し文字」, and an action of the text reveals every run ([onReveal] gets the new revealed set). Every Text that shows
 * such a body uses this (a structural test): the text alone reads the mask characters, and there was no way to reveal
 * without a finger on the run.
 */
fun androidx.compose.ui.Modifier.aimogeHiddenTextSemantics(
    shown: androidx.compose.ui.text.AnnotatedString,
    revealed: Set<Int>,
    onReveal: (Set<Int>) -> Unit,
): androidx.compose.ui.Modifier {
    val spoken = shown.aimogeSpokenText(revealed) ?: return this
    val hidden = shown.getStringAnnotations(AIMOGE_SPOILER_TAG, 0, shown.length).mapNotNull { it.item.toIntOrNull() }
        .filter { it !in revealed }
    return this.then(androidx.compose.ui.Modifier.semantics {
        contentDescription = spoken
        customActions = listOf(
            CustomAccessibilityAction(if (hidden.size > 1) "隠し文字をすべて表示" else "隠し文字を表示") {
                onReveal(revealed + hidden)
                true
            }
        )
    })
}

/** A mask of the same kind as [c]: a line break or space stays (lines keep their breaks), a wide one is wide. */
private fun aimogeMaskOf(c: Char): Char = when {
    c == '\n' || c == '\r' || c.isWhitespace() -> c
    c.code < 0x1100 -> '*'
    else -> '＊'
}

/**
 * [this] with its text replaced by [text] of the same length, keeping every style where it was, and every annotation and
 * link that does not touch a [hidden] range (the hidden runs' own marks are kept).
 */
private fun androidx.compose.ui.text.AnnotatedString.withSameLengthText(
    text: String,
    hidden: List<IntRange>,
): androidx.compose.ui.text.AnnotatedString {
    require(text.length == length)
    val source = this
    val hiddenSet = TakenRanges.covering(hidden, Unit)
    fun touchesHidden(start: Int, end: Int) = hiddenSet.touches(start, end)
    return androidx.compose.ui.text.AnnotatedString.Builder(text).apply {
        source.spanStyles.forEach { addStyle(it.item, it.start, it.end) }
        source.paragraphStyles.forEach { addStyle(it.item, it.start, it.end) }
        source.getStringAnnotations(0, source.length).forEach {
            if (it.tag == AIMOGE_SPOILER_TAG || !touchesHidden(it.start, it.end)) addStringAnnotation(it.tag, it.item, it.start, it.end)
        }
        source.getLinkAnnotations(0, source.length).forEach { link ->
            if (touchesHidden(link.start, link.end)) return@forEach
            when (val item = link.item) {
                is androidx.compose.ui.text.LinkAnnotation.Url -> addLink(item, link.start, link.end)
                is androidx.compose.ui.text.LinkAnnotation.Clickable -> addLink(item, link.start, link.end)
            }
        }
        source.getTtsAnnotations(0, source.length).forEach {
            if (!touchesHidden(it.start, it.end)) addTtsAnnotation(it.item, it.start, it.end)
        }
    }.toAnnotatedString()
}

/**
 * [d] when the shown [shown] still has its characters at its place; else the same characters searched nearest to
 * the place; null when they are not there.
 */
internal fun aimogeCheckedRange(shown: String, d: AimogeDecoration): AimogeDecoration? {
    val expected = d.text ?: return d.takeIf { it.end <= shown.length && it.end > it.start }
    if (expected.isEmpty()) return null
    if (d.end <= shown.length && shown.regionMatches(d.start, expected, 0, expected.length)) return d
    var best = -1
    var from = 0
    while (true) {
        val at = shown.indexOf(expected, from)
        if (at < 0) break
        if (best < 0 || kotlin.math.abs(at - d.start) < kotlin.math.abs(best - d.start)) best = at
        from = at + 1
    }
    return if (best < 0) null else d.copy(start = best, end = best + expected.length)
}

/** The safe cover of a spoiler whose characters are not found: from its place to the end of that line. */
internal fun aimogeSafeSpoilerRange(shown: String, d: AimogeDecoration): AimogeDecoration? {
    if (d.kind != AimogeDecorationKind.SPOILER) return null
    val start = d.start.coerceIn(0, shown.length)
    val lineEnd = shown.indexOf('\n', start).let { if (it < 0) shown.length else it }
    val end = maxOf(lineEnd, minOf(d.end, shown.length))
    return if (end > start) d.copy(start = start, end = end) else null
}

/** The spoiler index at [offset] of [text], or null. */
fun androidx.compose.ui.text.AnnotatedString.aimogeSpoilerAt(offset: Int): Int? =
    getStringAnnotations(AIMOGE_SPOILER_TAG, offset, offset).firstOrNull()?.item?.toIntOrNull()

/** [revealed] with [index] turned the other way (a tap shows hidden text, another tap hides it). */
fun toggleAimogeSpoiler(revealed: Set<Int>, index: Int): Set<Int> = if (index in revealed) revealed - index else revealed + index

/** For each line of [aimogeLineDecorations], the index of its first spoiler in the whole body. */
fun aimogeFirstSpoilerIndexes(perLine: List<List<AimogeDecoration>>): List<Int> {
    var count = 0
    return perLine.map { line -> count.also { count += line.count { it.kind == AimogeDecorationKind.SPOILER } } }
}

