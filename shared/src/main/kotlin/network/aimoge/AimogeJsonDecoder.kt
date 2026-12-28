package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.util.POST_HIDDEN_TEXT_MARK
import com.valoser.futacha.shared.site.AIMOGE_NEWS_BOARD_SLUG
import com.valoser.futacha.shared.text.replaceEach
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.network.url.Url
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

// ---- The parts of the JSON the app reads (unknown keys are ignored). ----

@Serializable
internal data class AimogeAttachmentDto(
    val id: String? = null,
    val kind: String? = null,
    val mime: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val originalUrl: String? = null,
    val thumbnailUrl: String? = null,
    val isOekaki: Boolean = false
)

internal fun aimogeNewsPreviewUrl(boardSlug: String, news: JsonElement?): String? {
    if (boardSlug != AIMOGE_NEWS_BOARD_SLUG) return null
    val imageUrl = (news as? JsonObject)?.get("imageUrl") as? JsonPrimitive ?: return null
    if (!imageUrl.isString) return null
    val candidate = imageUrl.content.trim()
    val authority = candidate.substringAfter("://", "").takeWhile { it !in "/?#" }
    if (!candidate.startsWith("https://", ignoreCase = true) || authority.isEmpty() ||
        candidate.any { it.isWhitespace() || it == '\\' }
    ) return null
    return candidate.takeIf {
        runCatching {
            val url = Url(candidate)
            url.host.isNotBlank() && url.user == null && url.password == null
        }.getOrDefault(false)
    }
}

@Serializable
internal data class AimogePostDto(
    /** Null on a `/state` row for a post that cannot be read now (`{"seq":8,"status":"unavailable"}`). */
    val id: String? = null,
    val threadId: String? = null,
    val seq: Long = 0,
    val postSequenceNo: Long? = null,
    val status: String? = null,
    val body: String = "",
    val createdAt: String? = null,
    val attachment: AimogeAttachmentDto? = null,
    val attachments: List<AimogeAttachmentDto> = emptyList(),
    val news: JsonElement? = null,
    val sodaneCount: Int = 0,
    /** How many people gave a スーパーそうだね (shown only; the app sends none). */
    val superSoudaneCount: Int = 0,
    /** The thread's poster asked to be shown as 「スレ主」 and the server confirmed it (never on the first post). */
    val showThreadOwner: Boolean = false,
    val displayId: String? = null,
    val sage: Boolean = false,
    /** Only on the first post: its thread draws the chess boards its replies play ([aimogeChessBoards]). */
    val chessEnabled: Boolean = false,
    val poll: AimogePollDto? = null,
    /** The votes, from `/state` `postStates[].poll` (never in `/thread`); filled by the repository. */
    @kotlinx.serialization.Transient val pollState: AimogePollStateDto? = null
)

@Serializable
internal data class AimogePollCountDto(val optionId: String = "", val voteCount: Long = 0)

@Serializable
internal data class AimogePollResultsDto(val totalVotes: Long = 0, val options: List<AimogePollCountDto> = emptyList())

@Serializable
internal data class AimogePollStateDto(
    val isClosed: Boolean = false,
    val selectedOptionId: String? = null,
    val results: AimogePollResultsDto? = null,
    /** A quiz's right answers; the server gives them only together with [results]. */
    val correctOptionIds: List<String>? = null
)

@Serializable
internal data class AimogePollOptionDto(
    val id: String = "",
    val label: String = "",
    /** Only in the archive's copy: this option's votes (null while they are not told) and whether it is a right answer. */
    val voteCount: Long? = null,
    val isCorrect: Boolean = false
)

/**
 * A poll's definition (the votes are only in `/state`; the archive's copy has them here, [archivedState]). Shown as
 * lines. A quiz ([isQuiz]) has right answers and does not end at [closesAt] but with its thread.
 */
@Serializable
internal data class AimogePollDto(
    val closesAt: String? = null,
    val options: List<AimogePollOptionDto> = emptyList(),
    val isQuiz: Boolean = false,
    val isClosed: Boolean? = null,
    val totalVotes: Long? = null
)

/** The votes the archive's copy of a poll carries, in the `/state` shape; null for a poll that carries none. */
internal fun AimogePollDto.archivedState(): AimogePollStateDto? {
    if (isClosed == null && totalVotes == null) return null
    val results = totalVotes?.let { total -> AimogePollResultsDto(total, options.map { AimogePollCountDto(it.id, it.voteCount ?: 0) }) }
    return AimogePollStateDto(
        isClosed = isClosed == true,
        results = results,
        correctOptionIds = options.filter { it.isCorrect && it.id.isNotBlank() }.map { it.id }.takeIf { isQuiz && results != null }
    )
}

/** The threads before and after this one, when its poster let the site carry it on (`threadRelay`). */
@Serializable
internal data class AimogeThreadRelayDto(
    val previousThreadId: String? = null, val nextThreadId: String? = null, val enabled: Boolean = false, val state: String? = null
) {
    /** The site may still make the thread after this one. */
    val goesOn: Boolean get() = enabled && (state == "WAITING" || state == "PENDING")
}

/** A text the site's AI wrote of a thread (`aiTitle`, `aiSummary`). */
@Serializable
internal data class AimogeAiTextDto(val text: String = "")

@Serializable
internal data class AimogeTagDto(val name: String = "", val source: String? = null)

@Serializable
internal data class AimogeThreadDto(
    val id: String,
    val opPost: AimogePostDto? = null,
    val replyCount: Int = 0,
    val createdAt: String? = null,
    val bumpedAt: String? = null,
    val expiresAt: String? = null,
    val isPermanent: Boolean = false,
    val allowImageReplies: Boolean? = null,
    val threadNgWords: List<String> = emptyList(),
    val closedAt: String? = null,
    val tags: List<AimogeTagDto> = emptyList(),
    val posts: List<AimogePostDto> = emptyList(),
    val threadRelay: AimogeThreadRelayDto? = null,
    val aiSummary: AimogeAiTextDto? = null
)

/** Whether the thread carries the R18 tag (set by its poster or a moderator; the AI's genres are not shown). */
internal fun AimogeThreadDto.isR18(): Boolean = tags.any { it.name.equals("R18", ignoreCase = true) }

/** The mark put before an R18 thread's title in the catalog. */
internal const val AIMOGE_R18_MARK = "[R18] "

@Serializable
internal data class AimogeCatalogDto(val sort: String? = null, val threads: List<AimogeThreadDto> = emptyList(),
    val pagination: AimogeCatalogPaginationDto? = null, val seed: Long? = null)

@Serializable
internal data class AimogeCatalogPaginationDto(val hasNextPage: Boolean = false)

@Serializable
internal data class AimogeBoardPresentationDto(
    val defaultVisible: Boolean = true,
    val defaultEnabled: Boolean = true,
    val imageUrl: String? = null
)

@Serializable
internal data class AimogeBoardDto(
    val slug: String,
    val boardName: String? = null,
    val allowR18ThreadCreation: Boolean = false,
    val presentation: AimogeBoardPresentationDto? = null
)

@Serializable
internal data class AimogeBoardsDto(val boards: List<AimogeBoardDto> = emptyList())

@Serializable
internal data class AimogeSnapshotDto(val thread: AimogeThreadDto? = null, val posts: List<AimogePostDto> = emptyList())

@Serializable
internal data class AimogeReactionsDto(val up: Int? = null, val `super`: Int? = null)

@Serializable
internal data class AimogePostStateDto(
    val seq: Long,
    val status: String? = null,
    val reactions: AimogeReactionsDto? = null,
    val poll: AimogePollStateDto? = null
)

@Serializable
internal data class AimogeStateDto(
    val archivedAt: String? = null,
    val newPosts: List<AimogePostDto> = emptyList(),
    val postStates: List<AimogePostStateDto> = emptyList(),
    val threadRelay: AimogeThreadRelayDto? = null,
    val aiSummary: AimogeAiTextDto? = null,
    val aiTitle: AimogeAiTextDto? = null
)

@Serializable
internal data class AimogeSummaryDto(val threads: List<AimogeThreadDto> = emptyList())

internal val aimogeJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }

// ---- Private-use markup (dice results, hidden text). ----

private const val PUA_OPEN = ''
private const val PUA_CLOSE = ''
private const val PUA_HIDDEN = ''

private val aimogeScoreRegex = Regex("[\r\n]*\uE000\uE103([^\uE000-\uF8FF]*)\uE200?([^\uE000-\uF8FF]*)\uE001\uE103")
private val aimogeScoreWordRegex = Regex("^[ \u3000]*Score[ \u3000]*:[ \u3000]*")

/**
 * [body] with only the marks the app draws (dice, hidden text). The score line the site puts at the end of a quiz's reply
 * becomes a line of text, and a mark this version does not know is dropped alone: one such mark made the whole body
 * 「broken」, and hidden text beside it was shown.
 */
private fun aimogeBodyAsWritten(body: String): String {
    if (body.none { it in '\uE000'..'\uF8FF' }) return body
    val told = aimogeScoreRegex.replaceEach(body) { match ->
        val score = match.groupValues[1].replace(aimogeScoreWordRegex, "").trim { it.isWhitespace() || it == '\u3000' }
        val marks = match.groupValues[2].trim { it.isWhitespace() || it == '\u3000' }
        (if (match.range.first == 0) "" else "\n") + "クイズの成績：" + listOf(score, marks).filter { it.isNotEmpty() }.joinToString("\u3000")
    }
    return buildString(told.length) {
        var i = 0
        while (i < told.length) {
            val c = told[i]
            if (c == PUA_OPEN || c == PUA_CLOSE) {
                append(c)
                // The kind goes with its mark, known or not: the reader takes them in pairs.
                told.getOrNull(++i)?.let(::append)
            } else if (c !in '\uE000'..'\uF8FF') append(c)
            i++
        }
    }
}

/** A body with its markup taken apart: [shown] for the screen, [plain] for search, NG and copy, [spoken] for read-aloud. */
data class AimogeBodyText(val shown: String, val plain: String, val spoken: String)

/**
 * Splits [body]. Well-formed ranges (open + kind … close + same kind) lose their markers; a hidden range is kept in
 * [AimogeBodyText.plain] (NG matches it) and left out of [AimogeBodyText.spoken]. A broken body loses every
 * private-use character and is shown as plain text.
 */
fun aimogeBodyText(source: String): AimogeBodyText {
    val body = aimogeBodyAsWritten(source)
    if (body.none { it in ''..'' }) return AimogeBodyText(body, body, body)
    val plain = StringBuilder()
    val spoken = StringBuilder()
    val kinds = ArrayDeque<Char>()
    var broken = false
    var i = 0
    while (i < body.length) {
        val c = body[i]
        when {
            c == PUA_OPEN || c == PUA_CLOSE -> {
                val kind = body.getOrNull(i + 1)
                if (kind == null || kind !in ''..'') { broken = true; break }
                if (c == PUA_OPEN) kinds.addLast(kind)
                else if (kinds.removeLastOrNull() != kind) { broken = true; break }
                i += 2
                continue
            }
            c in ''..'' -> { broken = true; break }
            else -> {
                plain.append(c)
                if (PUA_HIDDEN !in kinds) spoken.append(c)
            }
        }
        i += 1
    }
    if (broken || kinds.isNotEmpty()) {
        val stripped = body.filterNot { it in ''..'' }
        return AimogeBodyText(stripped, stripped, stripped)
    }
    val text = plain.toString()
    return AimogeBodyText(text, text, spoken.toString())
}

/** The thread title: the first non-blank line of the OP body without markup, not cut. Null when there is none. */
fun aimogeThreadTitle(opBody: String?): String? =
    opBody?.let(::aimogeTextLeavingTheScreen)?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }

/**
 * The text of [body] for a place that does not cover hidden text itself (a title, a search result): each hidden run
 * becomes [POST_HIDDEN_TEXT_MARK], and no private-use character of the markup is left.
 */
internal fun aimogeTextLeavingTheScreen(body: String): String {
    val runs = aimogeWholeBodyRuns(body)
    if (runs == null) {
        // An excerpt cut inside hidden text has no end mark: where it ends is not known, so all from its start is covered.
        val hiddenOpens = "$PUA_OPEN$PUA_HIDDEN"
        val shown = body.substringBefore(hiddenOpens).filterNot { it in '\uE000'..'\uF8FF' }
        return if (hiddenOpens in body) shown + POST_HIDDEN_TEXT_MARK else shown
    }
    return buildString(body.length) {
        var hiddenBefore = false
        runs.forEach { run ->
            if (!run.hidden) append(run.text) else if (!hiddenBefore) append(POST_HIDDEN_TEXT_MARK)
            hiddenBefore = run.hidden
        }
    }
}

private fun escapeHtml(text: String): String = buildString(text.length + 16) {
    for (c in text) when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&#39;")
        else -> append(c)
    }
}

private const val PUA_DICE = '\uE100'

/** One run of body text and whether it is a dice result and/or hidden text. */
internal data class AimogeBodyRun(val text: String, val dice: Boolean, val hidden: Boolean)

/**
 * [body] cut into runs by its decorations. A broken body (see [aimogeBodyText]) is one plain run without any
 * private-use character, so it is shown undecorated.
 */
internal fun aimogeBodyRuns(body: String): List<AimogeBodyRun> =
    aimogeWholeBodyRuns(body) ?: listOf(AimogeBodyRun(aimogeBodyAsWritten(body).filterNot { it in '\uE000'..'\uF8FF' }, dice = false, hidden = false))

/** The runs of [body], or null when its marks do not close (broken, or an excerpt cut inside a decoration). */
private fun aimogeWholeBodyRuns(source: String): List<AimogeBodyRun>? {
    val body = aimogeBodyAsWritten(source)
    if (body.none { it in '\uE000'..'\uF8FF' }) return listOf(AimogeBodyRun(body, dice = false, hidden = false))
    val runs = mutableListOf<AimogeBodyRun>()
    val kinds = ArrayDeque<Char>()
    val current = StringBuilder()
    fun flush() {
        if (current.isNotEmpty()) runs += AimogeBodyRun(current.toString(), PUA_DICE in kinds, PUA_HIDDEN in kinds)
        current.clear()
    }
    var i = 0
    while (i < body.length) {
        val c = body[i]
        if (c == PUA_OPEN || c == PUA_CLOSE) {
            val kind = body.getOrNull(i + 1)
            if (kind == null || kind !in '\uE000'..'\uF8FF' || (c != PUA_OPEN && kinds.lastOrNull() != kind)) return null
            flush()
            if (c == PUA_OPEN) kinds.addLast(kind) else kinds.removeLast()
            i += 2
            continue
        }
        if (c in '\uE000'..'\uF8FF') return null
        current.append(c)
        i += 1
    }
    if (kinds.isNotEmpty()) return null
    flush()
    return runs
}

/** The class of the tag around a dice result in [aimogeMessageHtml]. */
const val AIMOGE_DICE_CLASS = "aimoge-dice"
/** The class of the tag around hidden text in [aimogeMessageHtml]. */
const val AIMOGE_SPOILER_CLASS = com.valoser.futacha.shared.util.POST_HIDDEN_TEXT_CLASS

/**
 * The body as the Futaba-shaped HTML the screens read: escaped, quote lines green, lines joined with `<br>`. A dice
 * result is wrapped in `<b class="aimoge-dice">` and hidden text in `<span class="aimoge-spoiler">` (per line), so
 * the text without tags (search, NG, copy) is unchanged and the screens can decorate those ranges.
 */
/** Where a tap on a poll option goes: handled inside the app ([AimogePollLinks]), never opened in a browser. */
const val AIMOGE_POLL_LINK_PREFIX = "https://nijiurachan.net/#futacha-poll/"

/**
 * The poll under the body, laid out as the Web version does (checked 2026-11-12, thread 01a1cd5d #72):
 * 「アンケート」, then 「残りN分 · 締切 M/d HH:mm」 (「回答受付は終了しました」 once closed). While it can be answered each
 * option is a link that answers it (the delete key is asked for at the tap). Once answered here or closed it shows
 * 「現在の結果」/「最終結果」: each option with 「N件 / P%」, 「あなたの回答」 on the chosen one, and 「合計 N件」.
 *
 * A quiz says so, takes answers until its thread ends ([threadEnded]: closed, archived or expired), whatever its
 * `closesAt` says, and marks its right answers once the server tells them (it was shown as over, without links, as soon
 * as `closesAt` passed).
 */
internal fun aimogePollHtml(
    poll: AimogePollDto,
    postId: String? = null,
    state: AimogePollStateDto? = null,
    now: Instant = kotlin.time.Clock.System.now(),
    threadEnded: Boolean = false
): String {
    val options = poll.options.filter { it.label.isNotBlank() }
    if (options.isEmpty()) return ""
    val closesInstant = poll.closesAt?.takeIf { !poll.isQuiz }?.let { runCatching { Instant.parse(it) }.getOrNull() }
    // One deadline decides all: closed, the time left (rounded up, so never 「終了」 while answers are taken) and the links.
    val closed = state?.isClosed == true || closesInstant?.let { it <= now } == true || (poll.isQuiz && threadEnded)
    val answered = state?.selectedOptionId != null
    val results = state?.results?.sound()
    val showResults = results != null && (closed || answered)
    val canVote = postId != null && !closed && !answered && options.any { it.id.isNotBlank() }
    val deadline = closesInstant?.let { instant ->
        val t = instant.toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
        "締切 ${t.month.ordinal + 1}/${t.day} ${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
    }
    val status = when {
        closed -> "回答受付は終了しました"
        closesInstant != null -> aimogePollRemaining(closesInstant - now)
        poll.isQuiz -> "スレッドが終わるまで回答できます"
        else -> null
    }
    val correct = if (poll.isQuiz) state?.correctOptionIds.orEmpty().toSet() else emptySet()
    fun marks(option: AimogePollOptionDto): String {
        if (option.id.isBlank()) return ""
        val marks = listOfNotNull("正解".takeIf { option.id in correct }, "あなたの回答".takeIf { state?.selectedOptionId == option.id })
        return if (marks.isEmpty()) "" else marks.joinToString("・", "（", "）")
    }
    val sb = StringBuilder("<br><br>アンケート").append(if (poll.isQuiz) "（クイズ）" else "")
    listOfNotNull(status, deadline).takeIf { it.isNotEmpty() }?.let { sb.append("<br>").append(escapeHtml(it.joinToString(" · "))) }
    if (showResults) {
        val total = results.totalVotes
        sb.append("<br>").append(if (closed) "最終結果" else "現在の結果")
        for (option in options) {
            val n = results.counts[option.id] ?: 0L
            val percent = if (total == 0L) 0L else kotlin.math.round(n.toDouble() / total * 100.0).toLong()
            sb.append("<br>・").append(escapeHtml(option.label.replace('\n', ' '))).append(marks(option)).append("　${n}件 / ${percent}%")
        }
        sb.append("<br>合計 ${total}件")
    } else {
        for (option in options) {
            val label = escapeHtml(option.label.replace('\n', ' '))
            sb.append(if (canVote) "<br><br>・" else "<br>・")
            if (canVote && option.id.isNotBlank()) sb.append("<a href=\"$AIMOGE_POLL_LINK_PREFIX$postId/${option.id}\">$label</a>") else sb.append(label).append(marks(option))
        }
        if (canVote) sb.append("<br>（選択肢を押すと回答できます）")
    }
    return sb.toString()
}

private val aimogePollAnchorRegex = Regex("""^<a href="(${Regex.escape(AIMOGE_POLL_LINK_PREFIX)}[^"]+)">(.*?)</a>$""")

/**
 * The poll options' links in the text shown from [html] ([text]), as (range, url). ふたちゃ links only URLs written in
 * the text, so the options looked like plain text and could not be pressed (thread 01a1cd5d #74).
 *
 * Each option is paired with its own line by order, as [aimogePollHtml] wrote them: the k-th 「・」 item of the poll
 * (an option with a link or one without) is the k-th 「・」 line after the 「アンケート」 line. A label was searched for
 * before, so an option without an id named `abc` before an option `a` gave `a`'s link to `abc`, and the same name twice
 * gave both links to the first. A line that does not start with its label is left without a link (never another's).
 */
fun aimogePollOptionLinks(html: String, text: String): List<Pair<IntRange, String>> {
    if (AIMOGE_POLL_LINK_PREFIX !in html) return emptyList()
    val pollAt = html.lastIndexOf("<br><br>アンケート").takeIf { it >= 0 } ?: return emptyList()
    // The poll's items as written: the url of each option with a link, null for one without.
    val items = html.substring(pollAt).split("<br>").filter { it.startsWith("・") }.map { item ->
        aimogePollAnchorRegex.find(item.removePrefix("・"))?.let { m ->
            m.groupValues[1] to com.valoser.futacha.shared.parser.HtmlEntityDecoder.decode(m.groupValues[2])
        }
    }
    val textAt = text.lastIndexOf("\nアンケート").takeIf { it >= 0 } ?: return emptyList()
    val out = mutableListOf<Pair<IntRange, String>>()
    var lineStart = textAt + 1
    var k = 0
    while (lineStart <= text.length && k < items.size) {
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        if (text.startsWith("・", lineStart)) {
            items[k]?.let { (url, label) ->
                val start = lineStart + 1
                // The whole line is the label (a body's text may drop the spaces at a line's end).
                val shown = text.substring(start, lineEnd)
                if (shown.isNotEmpty() && (shown == label || shown == label.trimEnd())) out += (start until lineEnd) to url
            }
            k++
        }
        lineStart = lineEnd + 1
    }
    return out
}

/**
 * The Web version's remaining time: 残りN秒／分／N時間M分／N日M時間. [remaining] is rounded up to whole seconds, so a poll
 * still taking answers (999 ms left) says 残り1秒, never 終了; a far deadline cannot overflow into a negative count.
 */
internal fun aimogePollRemaining(remaining: kotlin.time.Duration): String {
    if (!remaining.isPositive()) return "終了"
    val ms = remaining.inWholeMilliseconds
    val seconds = ms / 1000 + (if (ms % 1000 != 0L) 1 else 0)
    if (seconds < 60) return "残り${seconds}秒"
    val minutes = seconds / 60 + (if (seconds % 60 != 0L) 1 else 0)
    if (minutes < 60) return "残り${minutes}分"
    val hours = minutes / 60; val m = minutes % 60
    if (hours < 24) return "残り${hours}時間" + (if (m > 0) "${m}分" else "")
    val days = hours / 24; val h = hours % 24
    return "残り${days}日" + (if (h > 0) "${h}時間" else "")
}

/** A vote's answer as the `/state` shape. */
internal fun AimogePollState.toDto(): AimogePollStateDto = AimogePollStateDto(
    isClosed = isClosed,
    selectedOptionId = selectedOptionId,
    results = results?.let { r -> AimogePollResultsDto(r.totalVotes, r.counts.map { AimogePollCountDto(it.key, it.value) }) },
    correctOptionIds = correctOptionIds
)

/** The fetched [AimogePollResultsDto] as sound results ([AimogePollResults.of]), or null. */
internal fun AimogePollResultsDto.sound(): AimogePollResults? = AimogePollResults.of(totalVotes, options.map { it.optionId to it.voteCount })

/**
 * The fetched state with the answer given here laid over it: the public `/state` has no answer and, while the poll
 * is open, no results. Newer sound results from the server win; the answer and the closing are kept.
 */
internal fun aimogeMergePollState(fetched: AimogePollStateDto?, mine: AimogePollStateDto): AimogePollStateDto = AimogePollStateDto(
    isClosed = (fetched?.isClosed == true) || mine.isClosed,
    selectedOptionId = fetched?.selectedOptionId ?: mine.selectedOptionId,
    results = fetched?.results?.takeIf { it.sound() != null } ?: mine.results,
    correctOptionIds = fetched?.correctOptionIds ?: mine.correctOptionIds
)

internal fun aimogeMessageHtml(body: String): String {
    val lines = mutableListOf(StringBuilder())
    val quoteLines = mutableListOf(false)
    for (run in aimogeBodyRuns(body.replace("\r\n", "\n"))) {
        run.text.split('\n').forEachIndexed { index, piece ->
            if (index > 0) { lines += StringBuilder(); quoteLines += false }
            if (piece.isEmpty()) return@forEachIndexed
            if (lines.last().isEmpty()) quoteLines[quoteLines.lastIndex] = piece.startsWith(">") || piece.startsWith("＞")
            var html = escapeHtml(piece)
            if (run.hidden) html = "<span class=\"$AIMOGE_SPOILER_CLASS\">$html</span>"
            if (run.dice) html = "<b class=\"$AIMOGE_DICE_CLASS\">$html</b>"
            lines.last().append(html)
        }
    }
    return lines.indices.joinToString("<br>") { i ->
        if (quoteLines[i]) "<font color=\"#789922\">${lines[i]}</font>" else lines[i].toString()
    }
}

// ---- Dates. ----

private val jst = FixedOffsetTimeZone(UtcOffset(hours = 9))
private val weekdays = listOf("月", "火", "水", "木", "金", "土", "日")

internal fun aimogeEpochMillis(iso: String?): Long? =
    iso?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }

/** `yy/MM/dd(曜)HH:mm:ss` in JST, as Futaba writes it; the raw text when it cannot be read. */
internal fun aimogeTimestamp(iso: String?): String {
    val instant = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return iso.orEmpty()
    val t = instant.toLocalDateTime(jst)
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${two(t.year % 100)}/${two(t.month.ordinal + 1)}/${two(t.day)}(${weekdays[t.dayOfWeek.ordinal]})" +
        "${two(t.hour)}:${two(t.minute)}:${two(t.second)}"
}

/** What a closed thread says in place of its end time. */
internal const val AIMOGE_CLOSED_LABEL = "このスレは閉じられています"

/** How near the end a thread says 「もうすぐ消えます」 instead of the time. */
internal const val AIMOGE_EXPIRY_SOON_MILLIS = 10 * 60_000L

/**
 * The end of the thread in the device's time zone, 「M/d(E) HH:mm頃消えます」, or 「もうすぐ消えます」 within
 * [AIMOGE_EXPIRY_SOON_MILLIS]; null with no time or once it has fallen.
 */
internal fun aimogeExpiryLabel(
    expiresAtMillis: Long?,
    nowMillis: Long,
    zone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.currentSystemDefault()
): String? {
    val expires = expiresAtMillis ?: return null
    if (expires <= nowMillis) return null
    if (expires - nowMillis <= AIMOGE_EXPIRY_SOON_MILLIS) return "もうすぐ消えます"
    val t = Instant.fromEpochMilliseconds(expires).toLocalDateTime(zone)
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.month.ordinal + 1}/${t.day}(${weekdays[t.dayOfWeek.ordinal]}) ${two(t.hour)}:${two(t.minute)}頃消えます"
}

// ---- Conversion. ----

internal fun AimogePostDto.number(): Long = postSequenceNo ?: seq

internal fun AimogePostDto.allAttachments(): List<AimogeAttachmentDto> =
    attachments.ifEmpty { listOfNotNull(attachment) }.filter { !it.originalUrl.isNullOrBlank() }

private fun AimogeAttachmentDto.toModel(): PostAttachment = PostAttachment(
    url = originalUrl.orEmpty(),
    thumbnailUrl = thumbnailUrl,
    width = width,
    height = height,
    mimeType = mime
)

/** Post statuses are public | shadowed (spec 2026-11-11); only a `/state` row says "unavailable" (no "deleted"). */
internal fun AimogePostDto.isRemoved(): Boolean = status == "unavailable"

/** The name shown on a reply of the thread's poster who asked for it ([AimogePostDto.showThreadOwner]). */
internal const val AIMOGE_THREAD_OWNER_NAME = "スレ主"

private const val AIMOGE_SUPER_SOUDANE_LABEL = "スーパーそうだねx"
private val aimogeSuperSoudaneRegex = Regex(" ${AIMOGE_SUPER_SOUDANE_LABEL}[0-9]+")

/**
 * A post's header time without the スーパーそうだね count [toPost] writes after the date. The count grows on a living post,
 * so whoever asks whether two copies are of the same post compares this.
 */
internal fun timestampWithoutAimogeCount(timestamp: String): String =
    if (AIMOGE_SUPER_SOUDANE_LABEL !in timestamp) timestamp else timestamp.replace(aimogeSuperSoudaneRegex, "")

private val aimogeRelayUuidRegex = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** The threads before and after this one as lines with their addresses, which every mode opens in the app. */
internal fun aimogeRelayHtml(relay: AimogeThreadRelayDto?, boardSlug: String): String {
    if (relay == null || boardSlug.isEmpty()) return ""
    fun line(label: String, id: String?): String? = id?.trim()?.lowercase()?.takeIf(aimogeRelayUuidRegex::matches)
        ?.let { "$label：https://nijiurachan.net/b/${escapeHtml(boardSlug)}/thread/$it" }
    val lines = listOfNotNull(line("前のスレ", relay.previousThreadId), line("次のスレ", relay.nextThreadId))
    return if (lines.isEmpty()) "" else lines.joinToString("<br>", "<br><br>")
}

/** What the app adds under the body of a post; [threadEnded] as in [aimogePollHtml], [relay] on the first post only. */
private fun AimogePostDto.addedLines(boardSlug: String, threadEnded: Boolean, relay: AimogeThreadRelayDto?, pages: String): String {
    val added = (poll?.let { aimogePollHtml(it, id, pollState, threadEnded = threadEnded) } ?: "") + aimogeRelayHtml(relay, boardSlug) + pages
    return if (added.isEmpty()) "" else com.valoser.futacha.shared.util.POST_ADDED_LINES_MARK + added
}

internal fun AimogePostDto.toPost(
    order: Int,
    boardSlug: String = "",
    threadEnded: Boolean = false,
    relay: AimogeThreadRelayDto? = null,
    /** The lines that open a page of the app ([aimogeInAppLinks]). */
    pages: String = ""
): Post {
    val files = allAttachments()
    val first = files.firstOrNull()
    val newsPreview = if (first == null && !isRemoved()) aimogeNewsPreviewUrl(boardSlug, news) else null
    val idText = displayId?.takeIf { it.isNotBlank() }?.let { "ID:$it" }
    return Post(
        id = number().toString(),
        order = order,
        author = if (showThreadOwner && !isRemoved()) AIMOGE_THREAD_OWNER_NAME else null,
        subject = null,
        // The count stands before the ID: every mode shows the header time as it is, and cuts it at the ID.
        timestamp = aimogeTimestamp(createdAt) + (if (superSoudaneCount > 0) " $AIMOGE_SUPER_SOUDANE_LABEL$superSoudaneCount" else "") +
            (idText?.let { " $it" } ?: ""),
        posterId = idText,
        messageHtml = aimogeMessageHtml(body) + addedLines(boardSlug, threadEnded, relay, pages),
        imageUrl = first?.originalUrl ?: newsPreview,
        thumbnailUrl = first?.thumbnailUrl ?: newsPreview,
        saidaneLabel = if (sodaneCount > 0) "そうだねx$sodaneCount" else null,
        isDeleted = isRemoved(),
        mail = if (sage) "sage" else null,
        thumbnailWidth = first?.let { aimogeThumbnailBox(it.width, it.height)?.first },
        thumbnailHeight = first?.let { aimogeThumbnailBox(it.width, it.height)?.second },
        // Every file, the first included (the contract of Post.attachments). The readers take the 2nd and later from
        // here, so giving only the extras hid the 2nd of two pictures and the 2nd of three (2026-11-12 report).
        attachments = if (files.size > 1) files.map { it.toModel() } else emptyList(),
        siteUuid = id,
        displayNumber = seq.toInt()
    )
}

/** The posts in seq order with references rebuilt; removed posts the server skipped are simply not there. */
internal fun aimogePosts(
    posts: List<AimogePostDto>,
    boardSlug: String = "",
    threadEnded: Boolean = false,
    relay: AimogeThreadRelayDto? = null,
    /** The first post's own line about the thread ([aimogeAiSummaryHtml]). */
    aiSummary: String = ""
): List<Post> {
    // A row without an id is an unreadable post: treated as a missing seq (no row).
    val sorted = posts.filter { it.id != null }.sortedBy { it.seq }
    val boards = aimogeChessBoards(sorted)
    return ThreadHtmlParserCore.rebuildReferences(sorted.mapIndexed { index, dto ->
        // Only the thread's first post (seq 0) names its neighbours; when it is gone, no reply stands in for it.
        dto.toPost(index, boardSlug, threadEnded, relay.takeIf { dto.seq == 0L },
            pages = aimogeChessHtml(boards[dto.number()]) + (if (dto.seq == 0L) aiSummary else ""))
    })
}

internal fun aimogeThreadPage(
    thread: AimogeThreadDto,
    posts: List<AimogePostDto>,
    nowMillis: Long,
    boardSlug: String,
    boardTitle: String? = null,
    /** The thread is known to be over by more than its own times (its archive's copy, or an `archivedAt`). */
    fallen: Boolean = false
): ThreadPage {
    val expires = aimogeEpochMillis(thread.expiresAt)
    val closed = aimogeEpochMillis(thread.closedAt)
    val archived = !thread.isPermanent && expires != null && expires <= nowMillis
    return ThreadPage(
        threadId = thread.id,
        boardTitle = boardTitle,
        // A closed thread says so where every mode shows the end of the thread (no new header row, so no list index moves).
        expiresAtLabel = if (closed != null && !archived) AIMOGE_CLOSED_LABEL else if (thread.isPermanent) null else aimogeExpiryLabel(expires, nowMillis),
        deletedNotice = null,
        posts = aimogePosts(posts, boardSlug, threadEnded = fallen || archived || closed != null, relay = thread.threadRelay,
            aiSummary = aimogeAiSummaryHtml(!thread.aiSummary?.text.isNullOrBlank(), boardSlug, thread.id)),
        expiresAtEpochMillis = expires,
        closedAtEpochMillis = closed,
        isPermanent = thread.isPermanent,
        archived = archived || fallen,
        allowImageReplies = thread.allowImageReplies,
        threadNgWords = thread.threadNgWords,
        maxSeq = posts.maxOfOrNull { it.seq }
    )
}

internal fun AimogeThreadDto.toCatalogItem(threadUrl: String, boardSlug: String = ""): CatalogItem {
    val op = opPost
    val first = op?.allAttachments()?.firstOrNull()
    val newsPreview = if (first == null && op?.isRemoved() == false) aimogeNewsPreviewUrl(boardSlug, op.news) else null
    return CatalogItem(
        id = id,
        threadUrl = threadUrl,
        title = aimogeThreadTitle(op?.body)?.let { if (isR18()) AIMOGE_R18_MARK + it else it },
        thumbnailUrl = first?.thumbnailUrl ?: newsPreview,
        fullImageUrl = first?.originalUrl ?: newsPreview,
        thumbnailWidth = first?.let { aimogeThumbnailBox(it.width, it.height)?.first },
        thumbnailHeight = first?.let { aimogeThumbnailBox(it.width, it.height)?.second },
        replyCount = replyCount,
        expiresAtEpochMillis = if (isPermanent) null else aimogeEpochMillis(expiresAt),
        siteOrder = op?.number()
    )
}

internal fun decodeAimogeCatalog(body: String): AimogeCatalogDto = aimogeJson.decodeFromString(AimogeCatalogDto.serializer(), body)
internal fun decodeAimogeThread(body: String): AimogeThreadDto = aimogeJson.decodeFromString(AimogeThreadDto.serializer(), body)
internal fun decodeAimogeSnapshot(body: String): AimogeSnapshotDto = aimogeJson.decodeFromString(AimogeSnapshotDto.serializer(), body)

internal fun decodeAimogeState(body: String): AimogeStateDto = aimogeJson.decodeFromString(AimogeStateDto.serializer(), body)

/** `summary` answers a list of catalog-shaped threads; both a bare array and `{"threads":[…]}` are read. */
internal fun decodeAimogeSummary(body: String): List<AimogeThreadDto> =
    if (body.trimStart().startsWith("[")) {
        aimogeJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(AimogeThreadDto.serializer()), body)
    } else {
        aimogeJson.decodeFromString(AimogeSummaryDto.serializer(), body).threads
    }


/** あいもげ's thumbnails fit in a 250×250 box, the same as Futaba's (checked on the live server, 2026-11-12). */
internal const val AIMOGE_THUMBNAIL_BOX_PX = 250

/**
 * The size of the thumbnail of an [width]×[height] picture. The API gives the original's size; passing that as the
 * thumbnail's made ふたばー風 (thumbnail × 0.7) stretch a 250px thumbnail to the screen (thread 01a1cd5d #68).
 */
internal fun aimogeThumbnailBox(width: Int?, height: Int?): Pair<Int, Int>? {
    if (width == null || height == null || width <= 0 || height <= 0) return null
    val scale = minOf(1.0, AIMOGE_THUMBNAIL_BOX_PX.toDouble() / maxOf(width, height))
    return maxOf(1, kotlin.math.round(width * scale).toInt()) to maxOf(1, kotlin.math.round(height * scale).toInt())
}
