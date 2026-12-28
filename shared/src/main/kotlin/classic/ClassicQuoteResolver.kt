package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelHtml
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelText
import com.valoser.futacha.shared.parser.HtmlEntityDecoder

private val classicNumericQuote = Regex(
    "^[>＞]+[${REGEX_SPACE}]*(?:No[${REGEX_SPACE}]*\\.[${REGEX_SPACE}]*)?([0-9]{1,20})(?=\\P{Nd}|$)",
    RegexOption.IGNORE_CASE
)
private val classicIdentityQuote = Regex(
    "^[>＞]+[${REGEX_SPACE}]*(ID|IP)[${REGEX_SPACE}]*:[${REGEX_SPACE}]*([^${REGEX_SPACE}<>]+)",
    RegexOption.IGNORE_CASE
)
private val classicMediaFileName = Regex(
    "(?<![A-Za-z0-9._/-])([A-Za-z0-9._-]+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))(?![A-Za-z0-9._-])",
    RegexOption.IGNORE_CASE
)
private val classicMediaUrlFileName = Regex(
    "https?://[^${REGEX_SPACE}<>]+/([A-Za-z0-9._-]+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))(?:[?#][^${REGEX_SPACE}<>]*)?",
    RegexOption.IGNORE_CASE
)

private val classicPlainBreak = Regex("<br[${REGEX_SPACE}]*/?>", RegexOption.IGNORE_CASE)
private val classicPlainTag = Regex("<[^>]+>")

/**
 * A `no:` query may carry the line's own text after this separator (`no:3\ntext:3時のおやつ`).
 * The text is normalized, so it never contains a newline of its own. It is used only when no
 * earlier post has that number, like the reference 参考アプリ that treats `>3時のおやつ` as body text.
 */
private const val CLASSIC_QUOTE_TEXT_FALLBACK_SEPARATOR = "\ntext:"

/** The post number of a `no:` query (without the text fallback), or null for any other query. */
fun classicQuoteQueryPostNo(query: String): String? {
    if (!query.startsWith("no:", ignoreCase = true)) return null
    return query.substringAfter(':').substringBefore('\n').trim()
}

internal fun classicQuoteQueryTextFallback(query: String): String? {
    val index = query.indexOf(CLASSIC_QUOTE_TEXT_FALLBACK_SEPARATOR)
    if (index < 0) return null
    return query.substring(index + CLASSIC_QUOTE_TEXT_FALLBACK_SEPARATOR.length)
        .normalizeCompatQuoteText()
        .takeIf(String::isNotBlank)
}

/** Converts the small HTML subset retained by the compatibility snapshot into tappable text. */
fun String.toCompatPlainText(): String = HtmlEntityDecoder.decode(
    normalizeFutabaArchiveApuViewLabelHtml(this)
        .replace(classicPlainBreak, "\n")
        .replace(classicPlainTag, "")
).let(::normalizeFutabaArchiveApuViewLabelText)

private val classicQuoteWhitespace = Regex("[${REGEX_SPACE}]+")

fun String.normalizeCompatQuoteText(): String = trim().replace(classicQuoteWhitespace, " ")

/** reference app intentionally does nothing when a tapped quote has no source post. */
fun classicMissingQuoteNotice(): String? = null

/** Prefer the parser's block/depth-aware mapping over an independent text search. */
fun classicQuoteQueryForPostLine(post: ClassicPostSnapshot, line: String): String? {
    val wanted = line.trim()
    val targets = post.quoteReferences.asSequence()
        .filter { ref -> ref.text.lineSequence().any { it.trim() == wanted } }
        .flatMap { it.targetPostIds.asSequence() }.distinct().toList()
    return targets.singleOrNull()?.let { "no:$it" } ?: classicQuoteQueryForLine(line)
}

/** Encodes a displayed quote line into the resolver query used by recursive quote popups. */
fun classicQuoteQueryForLine(line: String): String? {
    val trimmed = line.trimStart()
    if (!trimmed.startsWith(">") && !trimmed.startsWith("＞")) return null
    classicIdentityQuote.find(trimmed)?.let { match ->
        val kind = match.groupValues[1].lowercase()
        val value = match.groupValues[2]
            .trimEnd('.', ',', '。', '、', '！', '!')
            .takeIf(String::isNotBlank)
            ?: return@let
        return "$kind:$value"
    }
    val text = trimmed.trimStart('>', '＞').normalizeCompatQuoteText()
    classicMediaFileName.find(text)?.groupValues?.getOrNull(1)?.let { return "file:$it" }
    classicMediaUrlFileName.find(text)?.groupValues?.getOrNull(1)?.let { return "file:$it" }
    // Futaba source names are commonly numeric timestamps such as
    // `1786103362453.jpg`. Check media before the numeric No. shorthand, or
    // the filename would be misread as `No.1786103362453` and fail to resolve.
    classicNumericQuote.find(trimmed)?.let { match ->
        val number = match.groupValues[1]
        // `>3時のおやつ` / `>100円ショップ`: a single `>` with text glued to the number is a body
        // quotation unless post 3 / 100 exists. Keep the text so the resolver can fall back to it.
        // `>3` / `>>3` / `>No.3` stay plain number references.
        // `>>1000なら…` (text glued to the number) is the same; `>>100 です` stays a plain reference.
        val markerCount = trimmed.takeWhile { it == '>' || it == '＞' }.length
        val explicitNo = trimmed.trimStart('>', '＞').trimStart().startsWith("No", ignoreCase = true)
        val trailing = trimmed.substring(match.groups[1]!!.range.last + 1)
        val gluedText = markerCount == 1 || trailing.firstOrNull()?.isWhitespace() == false
        if (gluedText && !explicitNo && trailing.isNotBlank() && text.isNotBlank()) {
            return "no:$number$CLASSIC_QUOTE_TEXT_FALLBACK_SEPARATOR$text"
        }
        return "no:$number"
    }
    return text.takeIf { it.isNotBlank() }?.let { "text:$it" }
}

/**
 * Returns every media filename which is visible or attached to a post.
 *
 * The old viewer stores a dedicated `strFileName`, but a live Futaba page can
 * expose the same value through `/src/`, `/thumb/`, an external uploader link,
 * or just the filename in the response body.  Keeping these forms together
 * makes file-name quotations resolve identically for fresh and cached posts.
 */
fun classicPostMediaFileNames(
    post: ClassicPostSnapshot,
    includeThumbnail: Boolean = true
): List<String> = buildList {
    fun addUrlFileName(url: String?) {
        val fileName = url
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.substringAfterLast('/')
            ?.takeIf(String::isNotBlank)
        if (fileName != null && classicMediaFileName.matches(fileName)) add(fileName)
    }

    addUrlFileName(post.imageUrl)
    if (includeThumbnail) addUrlFileName(post.thumbnailUrl)
    val plainMessage = postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText()
    classicInlineLinks(post.messageHtml)
        .filter { link ->
            val lineStart = plainMessage.lastIndexOf('\n', (link.start - 1).coerceAtLeast(0)) + 1
            val linePrefix = plainMessage.substring(lineStart, link.start.coerceIn(lineStart, plainMessage.length))
            val trimmedPrefix = linePrefix.trimStart()
            !trimmedPrefix.startsWith(">") && !trimmedPrefix.startsWith("＞")
        }
        .forEach { link -> addUrlFileName(link.url) }
    plainMessage.lineSequence()
        .filterNot { line ->
            val trimmed = line.trimStart()
            trimmed.startsWith(">") || trimmed.startsWith("＞")
        }
        .forEach { line ->
            classicMediaFileName.eachMatch(line).forEach { match ->
                add(match.groupValues[1])
            }
        }
}.distinctBy(String::lowercase)

/**
 * Resolves only posts before the source post. Text quotations intentionally scan newest-first,
 * matching the legacy app when identical text occurs more than once.
 */
fun resolveCompatQuotePosts(
    posts: List<ClassicPostSnapshot>,
    sourcePosition: Int,
    query: String
): List<ClassicPostSnapshot> {
    val candidates = posts.asSequence()
        .filter { it.position < sourcePosition }
        .sortedByDescending { it.position }
        .toList()
    when {
        query.startsWith("no:", ignoreCase = true) -> {
            val postNo = classicQuoteQueryPostNo(query).orEmpty()
            candidates.firstOrNull { it.postNo == postNo }?.let { return listOf(it) }
            val fallback = classicQuoteQueryTextFallback(query) ?: return emptyList()
            return resolveCompatQuoteText(candidates, fallback)
        }
        query.startsWith("id:", ignoreCase = true) -> {
            val id = query.substringAfter(':').trim()
            return candidates.firstOrNull { post ->
                classicPosterIdentities(post).any { identity ->
                    identity.kind == ClassicHeaderExtractionKind.ID && classicIdentityValueMatches(identity.value, id)
                }
            }?.let(::listOf).orEmpty()
        }
        query.startsWith("ip:", ignoreCase = true) -> {
            val ip = query.substringAfter(':').trim()
            return candidates.firstOrNull { post ->
                classicPosterIdentities(post).any { identity ->
                    identity.kind == ClassicHeaderExtractionKind.IP && classicIdentityValueMatches(identity.value, ip)
                }
            }?.let(::listOf).orEmpty()
        }
        query.startsWith("file:", ignoreCase = true) -> {
            val fileName = query.substringAfter(':').trim()
            return candidates.firstOrNull { post ->
                classicPostMediaFileNames(post).any { it.equals(fileName, ignoreCase = true) }
            }?.let(::listOf).orEmpty()
        }
    }
    val normalizedQuery = query.removePrefix("text:").normalizeCompatQuoteText()
    if (normalizedQuery.isBlank()) return emptyList()
    return resolveCompatQuoteText(candidates, normalizedQuery)
}

/**
 * Posts holding the quoted text, then posts whose line is wholly contained in the quote (the quoter
 * appended to the line: `>裸のトランプ像出現！` for `裸のトランプ像出現`). The thread parser counts both
 * directions, so a reply count is only reachable by tapping when this resolver lists both too. The
 * holders come first because they are what the popup shows.
 */
private fun resolveCompatQuoteText(candidates: List<ClassicPostSnapshot>, normalizedQuery: String): List<ClassicPostSnapshot> {
    val matchers = candidates.map(::ClassicQuoteTextMatcher)
    val forward = candidates.filterIndexed { index, _ -> matchers[index].matches(normalizedQuery) }
    val holders = forward.mapTo(HashSet()) { it.position }
    val inside = candidates.filterIndexed { index, post ->
        post.position !in holders && matchers[index].matchesLineInside(normalizedQuery)
    }
    return forward + inside
}

/** Same lower bound as the thread parser's partial line match. */
private const val CLASSIC_QUOTE_MIN_CONTAINED_LINE_LENGTH = 6

internal fun ClassicPostSnapshot.matchesCompatQuote(query: String): Boolean =
    ClassicQuoteTextMatcher(this).matches(query)

/**
 * Text-quotation matcher for one post. The normalized message lines and the header string
 * are computed once, so matching many queries against the same post (thread tree, related
 * posts, reply extraction) no longer re-parses the HTML and re-scans the media file names.
 */
internal class ClassicQuoteTextMatcher(private val post: ClassicPostSnapshot) {
    private val messageLines: List<String> by lazy(LazyThreadSafetyMode.NONE) {
        postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText()
            .lineSequence()
            .map(String::normalizeCompatQuoteText)
            .toList()
    }
    private val header: String by lazy(LazyThreadSafetyMode.NONE) {
        // The reference app also checks the uploaded file-name column when a
        // quoted line is `>fu12345.jpg`/`>f12345.png`. Include every media form,
        // not only the primary source/thumbnail pair.
        val identityHeaders = classicPosterIdentities(post).map(ClassicPosterIdentity::display)
        listOfNotNull(post.subject, post.author, post.mail, post.posterId, post.postNo)
            .plus(identityHeaders)
            .plus(classicPostMediaFileNames(post))
            .joinToString(" ")
            .normalizeCompatQuoteText()
    }

    fun matches(query: String): Boolean {
        if (messageLines.any { it == query || it.contains(query) }) return true
        return header.contains(query)
    }

    /** Whether one of this post's lines (without its `>` marks) is wholly inside [query]. */
    fun matchesLineInside(query: String): Boolean = messageLines.any { line ->
        val bare = line.trimStart('>', '＞').trim()
        bare.length >= CLASSIC_QUOTE_MIN_CONTAINED_LINE_LENGTH && query.contains(bare)
    }
}

/** Characters [classicQuoteQueryForLine] drops from the end of a quoted ID/IP (a sentence mark after `>ID:abc`). */
private val classicIdentityTrailingPunctuation = charArrayOf('.', ',', '。', '、', '！', '!')

/**
 * Futaba IDs are base64-like and can legitimately end in `.` (`ID:TrUQupJ.`), but the query drops
 * trailing punctuation. An identity therefore matches the queried value as is or without those marks.
 */
internal fun classicIdentityValueMatches(identityValue: String, queried: String): Boolean =
    identityValue == queried || identityValue.trimEnd(*classicIdentityTrailingPunctuation) == queried

/** Case folding used by `String.equals(ignoreCase = true)`: upper-case first, then lower-case. */
private fun classicFileNameKey(name: String): String = buildString(name.length) {
    for (ch in name) append(ch.uppercaseChar().lowercaseChar())
}

/**
 * Lookup tables over one snapshot, so that resolving many quotations (thread tree, related
 * posts) does not filter/sort the whole thread and re-derive every candidate's plain text,
 * identities and file names for each query.
 *
 * [resolve] returns exactly what [resolveCompatQuotePosts] returns for the same arguments.
 * The tables are built lazily on first use of each query kind. Not thread-safe: use one
 * instance from one coroutine at a time.
 */
class ClassicQuoteIndex(posts: List<ClassicPostSnapshot>) {
    private val newestFirst: List<ClassicPostSnapshot> = posts.sortedByDescending { it.position }

    /** Number of posts whose text/header matcher has been created (test hook for scan counts). */
    internal var matcherCount: Int = 0
        private set

    private val matchers = arrayOfNulls<ClassicQuoteTextMatcher>(newestFirst.size)

    private val indicesByPostNo: Map<String, List<Int>> by lazy {
        val map = HashMap<String, MutableList<Int>>()
        newestFirst.forEachIndexed { index, post -> map.getOrPut(post.postNo) { ArrayList() }.add(index) }
        map
    }
    private val indicesByIdentity: Map<ClassicPosterIdentity, List<Int>> by lazy {
        val map = HashMap<ClassicPosterIdentity, MutableList<Int>>()
        newestFirst.forEachIndexed { index, post ->
            classicPosterIdentities(post).forEach { identity -> map.getOrPut(identity) { ArrayList() }.add(index) }
        }
        map
    }
    private val indicesByTrimmedIdentity: Map<ClassicPosterIdentity, List<Int>> by lazy {
        val map = HashMap<ClassicPosterIdentity, MutableList<Int>>()
        newestFirst.forEachIndexed { index, post ->
            classicPosterIdentities(post).forEach { identity ->
                val trimmed = identity.copy(value = identity.value.trimEnd(*classicIdentityTrailingPunctuation))
                if (trimmed != identity) map.getOrPut(trimmed) { ArrayList() }.add(index)
            }
        }
        map
    }
    private fun identityIndices(identity: ClassicPosterIdentity): List<Int>? {
        val exact = indicesByIdentity[identity]
        val trimmed = indicesByTrimmedIdentity[identity]
        return when {
            trimmed == null -> exact
            exact == null -> trimmed
            else -> (exact + trimmed).distinct().sorted()
        }
    }
    private val indicesByFileName: Map<String, List<Int>> by lazy {
        val map = HashMap<String, MutableList<Int>>()
        newestFirst.forEachIndexed { index, post ->
            classicPostMediaFileNames(post).forEach { name ->
                val list = map.getOrPut(classicFileNameKey(name)) { ArrayList() }
                if (list.lastOrNull() != index) list.add(index)
            }
        }
        map
    }

    /** First index (newest first) whose position is before [sourcePosition]. */
    private fun firstCandidateIndex(sourcePosition: Int): Int {
        var low = 0
        var high = newestFirst.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (newestFirst[mid].position < sourcePosition) high = mid else low = mid + 1
        }
        return low
    }

    private fun firstAt(indices: List<Int>?, start: Int): ClassicPostSnapshot? =
        indices?.firstOrNull { it >= start }?.let(newestFirst::get)

    private fun matcherAt(index: Int): ClassicQuoteTextMatcher =
        matchers[index] ?: ClassicQuoteTextMatcher(newestFirst[index]).also {
            matchers[index] = it
            matcherCount++
        }

    fun resolve(sourcePosition: Int, query: String): List<ClassicPostSnapshot> =
        resolveInternal(sourcePosition, query, firstOnly = false)

    /** Same as `resolve(...).firstOrNull()`, without collecting every text match. */
    fun resolveFirst(sourcePosition: Int, query: String): ClassicPostSnapshot? =
        resolveInternal(sourcePosition, query, firstOnly = true).firstOrNull()

    private fun resolveInternal(sourcePosition: Int, query: String, firstOnly: Boolean): List<ClassicPostSnapshot> {
        val start = firstCandidateIndex(sourcePosition)
        when {
            query.startsWith("no:", ignoreCase = true) -> {
                val postNo = classicQuoteQueryPostNo(query).orEmpty()
                firstAt(indicesByPostNo[postNo], start)?.let { return listOf(it) }
                val fallback = classicQuoteQueryTextFallback(query) ?: return emptyList()
                return resolveText(start, fallback, firstOnly)
            }
            query.startsWith("id:", ignoreCase = true) -> {
                val id = query.substringAfter(':').trim()
                return firstAt(
                    identityIndices(ClassicPosterIdentity(ClassicHeaderExtractionKind.ID, id)),
                    start
                )?.let(::listOf).orEmpty()
            }
            query.startsWith("ip:", ignoreCase = true) -> {
                val ip = query.substringAfter(':').trim()
                return firstAt(
                    identityIndices(ClassicPosterIdentity(ClassicHeaderExtractionKind.IP, ip)),
                    start
                )?.let(::listOf).orEmpty()
            }
            query.startsWith("file:", ignoreCase = true) -> {
                val fileName = query.substringAfter(':').trim()
                return firstAt(indicesByFileName[classicFileNameKey(fileName)], start)?.let(::listOf).orEmpty()
            }
        }
        val normalizedQuery = query.removePrefix("text:").normalizeCompatQuoteText()
        if (normalizedQuery.isBlank()) return emptyList()
        return resolveText(start, normalizedQuery, firstOnly)
    }

    /**
     * The posts whose text is [normalizedQuery] and, after them, those with it as a line inside, from [start] on. Each
     * text is looked for once in the whole thread and kept: many posts quoting the same line used to go through every
     * post each time.
     */
    private fun resolveText(start: Int, normalizedQuery: String, firstOnly: Boolean): List<ClassicPostSnapshot> {
        val (whole, inside) = textMatches.getOrPut(normalizedQuery) {
            val wholeAt = ArrayList<Int>()
            val insideAt = ArrayList<Int>()
            for (index in newestFirst.indices) {
                val matcher = matcherAt(index)
                if (matcher.matches(normalizedQuery)) wholeAt += index
                else if (matcher.matchesLineInside(normalizedQuery)) insideAt += index
            }
            wholeAt.toIntArray() to insideAt.toIntArray()
        }
        val matches = ArrayList<ClassicPostSnapshot>()
        for (index in whole) {
            if (index < start) continue
            matches += newestFirst[index]
            if (firstOnly) return matches
        }
        for (index in inside) {
            if (index < start) continue
            matches += newestFirst[index]
            if (firstOnly) break
        }
        return matches
    }

    private val textMatches = HashMap<String, Pair<IntArray, IntArray>>()
}
