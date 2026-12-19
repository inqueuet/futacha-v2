package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.parser.messageHtmlToLines

/**
 * ふたったー風だけの引用の結び付け（原作の`searchInnyou`の規則。docs/ftutter-mode-research-round6-2026-10-13.md §9）。
 *
 * - 連続した引用行を1つの塊にし、塊ごとに探す。見つからない時は、行の範囲を縮めて一番長く一致する範囲を探し、
 *   残りの行も同じようにする（2行の塊は行ごとに別々に結ばれる）。
 * - 引用行は先頭の`>`を1つだけ外して探す（`>>本文`は「>本文」を含むレスへ結ぶ）。
 * - 探す順：`ID:`／`IP:`（どのレスにも結ばない）→ No.の完全一致 → 添付のファイル名（これだけは後のレスも対象）→
 *   本文の完全一致 → 引用行を除いた本文の部分一致 → 本文全体の部分一致。文字の正規化はしない。
 * - 探すのは自分より前のレスだけで、新しい方（直前）から。自分自身とOPの引用は結ばない。
 *
 * 共有の[QuoteReference]の形はそのまま使い、このモードで表示するレスの`quoteReferences`だけを作り直す。
 */
internal fun ftutterRelinkQuotes(posts: List<Post>, checkCancelled: () -> Unit = {}): List<Post> {
    if (posts.isEmpty()) return posts
    val texts = posts.map { FtutterQuoteText.of(it) }
    val search = FtutterQuoteSearch(posts, texts, checkCancelled)
    var changed = false
    val linked = posts.mapIndexed { index, post ->
        checkCancelled()
        val references = ftutterResolvePostQuotes(posts, texts, search, index, checkCancelled)
        if (post.quoteReferencesParsed && post.quoteReferences == references) post
        else {
            changed = true
            post.copy(quoteReferences = references, quoteReferencesParsed = true)
        }
    }
    // 何も変わらない時は元の一覧のまま返す（写しを作らない）。
    return if (changed) linked else posts
}

internal fun ThreadPage.ftutterRelinked(checkCancelled: () -> Unit = {}): ThreadPage = copy(posts = ftutterRelinkQuotes(posts, checkCancelled))

internal class FtutterQuoteText(
    val lines: List<String>,
    val body: String,
    val bodyWithoutQuotes: String,
    val fileName: String?
) {
    companion object {
        fun of(post: Post): FtutterQuoteText {
            val lines = messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN)).map { it.trimEnd() }
            return FtutterQuoteText(
                lines = lines,
                body = lines.joinToString("\n"),
                bodyWithoutQuotes = lines.filterNot(::ftutterIsQuoteLine).joinToString("\n"),
                fileName = post.imageUrl?.substringBefore('?')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            )
        }
    }
}

private val ftutterNoQuotePattern = Regex("^No\\.(\\p{Nd}+)$")

private fun ftutterIsIdentityQuote(query: String): Boolean =
    query.startsWith("ID:", ignoreCase = true) || query.startsWith("IP:", ignoreCase = true)

/** 引用行から探す文（先頭の`>`を1つ外す）。 */
private fun ftutterQuoteQuery(line: String): String = line.trim().drop(1)

private fun ftutterResolvePostQuotes(
    posts: List<Post>,
    texts: List<FtutterQuoteText>,
    search: FtutterQuoteSearch,
    index: Int,
    checkCancelled: () -> Unit = {}
): List<QuoteReference> {
    val lines = texts[index].lines
    val blocks = mutableListOf<List<String>>()
    var current = mutableListOf<String>()
    lines.forEach { line ->
        if (ftutterIsQuoteLine(line)) current += line.trim()
        else if (current.isNotEmpty()) { blocks += current; current = mutableListOf() }
    }
    if (current.isNotEmpty()) blocks += current
    if (blocks.isEmpty()) return emptyList()
    val out = mutableListOf<QuoteReference>()
    val resolver = FtutterRangeResolver(posts, search, index, out, checkCancelled)
    blocks.forEach { block ->
        if (index == 0) {
            out += QuoteReference(block.joinToString("\n"), emptyList())
            return@forEach
        }
        // ID・IPの行は塊を区切り、どのレスにも結ばない。
        var run = mutableListOf<String>()
        fun flush() {
            if (run.isNotEmpty()) resolver.resolve(run)
            run = mutableListOf()
        }
        block.forEach { line ->
            if (ftutterIsIdentityQuote(ftutterQuoteQuery(line))) {
                flush()
                out += QuoteReference(line, emptyList())
            } else run += line
        }
        flush()
    }
    return out
}

/**
 * 1レスで範囲を探す回数の上限。普通の引用（31行まで）は全部の範囲を試せる。超えた残りは行ごとに結ぶ
 * （一致しない引用行を数百行並べた荒らしのレスで、読み込みが数十秒止まっていた。監査C1）。
 */
internal const val FTUTTER_QUOTE_RANGE_LOOKUP_BUDGET = 512

/**
 * 引用行の連なりを、一番長く一致する範囲から順に結ぶ（左から。どれにも一致しない行は結ばずに、続く行とまとめて残す）。
 *
 * 結果は全部の範囲を長い順に試すのと同じで、試す範囲だけを減らす：
 * - 1行で見つからない行を含む範囲は、どれも見つからない（部分一致・完全一致とも、ファイル名とNo.は1行だけ）。その行で区切る。
 * - 長さLで見つかった範囲の左右には、Lより長い一致は無い（あれば先に見つかっている）。
 */
private class FtutterRangeResolver(
    private val posts: List<Post>,
    private val search: FtutterQuoteSearch,
    private val index: Int,
    private val out: MutableList<QuoteReference>,
    private val checkCancelled: () -> Unit
) {
    private var budget = FTUTTER_QUOTE_RANGE_LOOKUP_BUDGET
    private lateinit var lines: List<String>
    private lateinit var singles: List<Int?>

    private fun find(range: List<String>): Int? {
        checkCancelled()
        return search.find(index, range.joinToString("\n") { ftutterQuoteQuery(it) })
    }

    fun resolve(run: List<String>) {
        lines = run
        singles = run.map { find(listOf(it)) }
        var start = 0
        while (start < run.size) {
            val unmatched = singles[start] == null
            var end = start
            while (end < run.size && (singles[end] == null) == unmatched) end++
            if (unmatched) out += QuoteReference(run.subList(start, end).joinToString("\n"), emptyList())
            else resolveRange(start, end, end - start)
            start = end
        }
    }

    /** [from]〜[until]の行はどれも1行では見つかる。[maxLength]より長い範囲は試さない。 */
    private fun resolveRange(from: Int, until: Int, maxLength: Int) {
        if (from >= until) return
        for (length in minOf(maxLength, until - from) downTo 2) {
            for (start in from..(until - length)) {
                if (budget <= 0) { linkEachLine(from, until); return }
                budget--
                val range = lines.subList(start, start + length)
                val target = find(range)
                if (target != null) {
                    resolveRange(from, start, length)
                    out += QuoteReference(range.joinToString("\n"), listOf(posts[target].id))
                    resolveRange(start + length, until, length)
                    return
                }
            }
        }
        linkEachLine(from, until)
    }

    private fun linkEachLine(from: Int, until: Int) {
        for (i in from until until) out += QuoteReference(lines[i], listOf(posts[singles[i]!!].id))
    }
}

/**
 * The search of one quote, in the order of the rules above, with the same answer as going through the earlier posts one
 * by one from the newest. The tables are made the first time a quote needs them (a thread with no quote makes none):
 * the exact matches (No., file name, whole body) are looked up in tables, and the partial matches only in the posts
 * that have the quote's rarest pair of characters (see [FtutterJoinedTexts]).
 */
internal class FtutterQuoteSearch(
    private val posts: List<Post>,
    private val texts: List<FtutterQuoteText>,
    checkCancelled: () -> Unit = {},
) {
    private val ids by lazy(LazyThreadSafetyMode.NONE) { ftutterIndexesBy(posts.size) { posts[it].id } }
    private val fileNames by lazy(LazyThreadSafetyMode.NONE) { ftutterIndexesBy(posts.size) { texts[it].fileName } }
    private val bodies by lazy(LazyThreadSafetyMode.NONE) { ftutterIndexesBy(posts.size) { texts[it].body } }
    // One budget for both: the characters gone through one by one in this whole search (see FtutterScanBudget).
    private val scanBudget = FtutterScanBudget()
    private val joinedBodies = FtutterJoinedTexts(texts.map { it.body }, checkCancelled, scanBudget)
    private val joinedWithoutQuotes = FtutterJoinedTexts(texts.map { it.bodyWithoutQuotes }, checkCancelled, scanBudget)

    /** The post [query] (one quote, its `>` taken off) points at, for the post at [index]; null when none. */
    fun find(index: Int, query: String): Int? {
        if (query.isBlank()) return null
        ftutterNoQuotePattern.matchEntire(query)?.let { match ->
            ids[match.groupValues[1]]?.ftutterLastBefore(index)?.let { return it }
        }
        fileNames[query]?.let { found ->
            found.ftutterLastBefore(index)?.let { return it }
            found.ftutterFirstAfter(index)?.let { return it }
        }
        bodies[query]?.ftutterLastBefore(index)?.let { return it }
        joinedWithoutQuotes.lastContaining(query, index)?.let { return it }
        return joinedBodies.lastContaining(query, index)
    }
}

/** Post indexes for each key, from the oldest. */
private fun ftutterIndexesBy(size: Int, key: (Int) -> String?): Map<String, IntArray> {
    val lists = HashMap<String, MutableList<Int>>()
    for (i in 0 until size) key(i)?.let { lists.getOrPut(it) { ArrayList(1) } += i }
    return lists.mapValues { it.value.toIntArray() }
}

/** The largest index below [index] in this ascending array. */
private fun IntArray.ftutterLastBefore(index: Int): Int? {
    var low = 0
    var high = size - 1
    var found: Int? = null
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (this[mid] < index) {
            found = this[mid]
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return found
}

/** The smallest index above [index] in this ascending array. */
private fun IntArray.ftutterFirstAfter(index: Int): Int? {
    var low = 0
    var high = size - 1
    var found: Int? = null
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (this[mid] > index) {
            found = this[mid]
            high = mid - 1
        } else {
            low = mid + 1
        }
    }
    return found
}

/**
 * Which posts have each pair of neighbouring characters. A post has a quote in it only if it has every pair of the
 * quote, so only the posts with the quote's rarest pair are looked at, and a quote with a pair no post has is answered
 * at once (most quotes whose post is gone).
 *
 * The table is one sorted array of numbers, a pair and a post in each (8 bytes a character): a table of lists kept
 * every number boxed and ran a small heap out on long threads of many different letters. It is made the first time a
 * quote needs it, checking for a cancel as it goes; beyond [FTUTTER_PAIR_INDEX_MAX_PAIRS] pairs, or when the memory is
 * not there, the posts are gone through one by one as before.
 */
internal class FtutterJoinedTexts(
    private val texts: List<String>,
    private val checkCancelled: () -> Unit = {},
    private val scanBudget: FtutterScanBudget = FtutterScanBudget(),
) {
    private var built = false
    private var pairs: LongArray? = null
    private var pairCount = 0

    private fun table(): LongArray? {
        if (built) return pairs
        val total = texts.sumOf { maxOf(it.length - 1, 0).toLong() }
        val table = if (total == 0L || total > FTUTTER_PAIR_INDEX_MAX_PAIRS) null else try {
            com.valoser.futacha.shared.util.HeapHeadroom.require(total * 8)
            LongArray(total.toInt())
        } catch (refused: com.valoser.futacha.shared.util.NotEnoughMemoryException) {
            // Not an error: the one-by-one search answers the same, more slowly.
            com.valoser.futacha.shared.util.Logger.w("FtutterQuotes", "Quote table left out: ${refused.message}")
            null
        }
        if (table != null) {
            var n = 0
            texts.forEachIndexed { post, text ->
                if (post % 64 == 0) checkCancelled()
                for (k in 0 until text.length - 1) table[n++] = ftutterPairKey(ftutterPair(text, k), post)
            }
            checkCancelled()
            table.sort()
            // Each pair once per post.
            var unique = 0
            for (i in 0 until n) if (unique == 0 || table[unique - 1] != table[i]) table[unique++] = table[i]
            pairCount = unique
        }
        pairs = table
        built = true
        return table
    }

    /** The newest post before [index] whose text has [query] in it. */
    fun lastContaining(query: String, index: Int): Int? {
        if (index <= 0) return null
        val table = if (query.length < 2) null else table()
        if (table == null) return oneByOne(query, index)
        var rarestStart = 0
        var rarestEnd = -1
        var rarestBase = 0L
        for (k in 0 until query.length - 1) {
            val first = ftutterPairKey(ftutterPair(query, k), 0)
            val from = table.ftutterLowerBound(pairCount, first)
            val to = table.ftutterLowerBound(pairCount, first + FTUTTER_POST_SPAN)
            if (from == to) return null
            if (rarestEnd < 0 || to - from < rarestEnd - rarestStart) {
                rarestStart = from
                rarestEnd = to
                rarestBase = first
            }
        }
        var at = table.ftutterLowerBound(pairCount, rarestBase or index.toLong()).coerceAtMost(rarestEnd) - 1
        var looked = 0
        while (at >= rarestStart) {
            if (++looked % FTUTTER_CANCEL_CHECK_EVERY == 0) checkCancelled()
            val post = (table[at] and (FTUTTER_POST_SPAN - 1)).toInt()
            // The posts the table points at are gone through letter by letter too: the same budget (a quote whose every
            // pair is in every post, but not the quote, looked through all of them each time).
            if (!scanBudget.take(texts[post].length)) return null
            if (texts[post].contains(query)) return post
            at--
        }
        return null
    }

    /**
     * The posts before [index] gone through from the newest, checking for a cancel as it goes. Each post's characters
     * are taken from [scanBudget]; once it is spent, nothing more is found (the quote stays as text, not linked).
     */
    private fun oneByOne(query: String, index: Int): Int? {
        for (post in (index - 1) downTo 0) {
            if ((index - post) % FTUTTER_CANCEL_CHECK_EVERY == 0) checkCancelled()
            if (!scanBudget.take(texts[post].length)) return null
            if (texts[post].contains(query)) return post
        }
        return null
    }
}

/**
 * How many characters one search of a thread may go through letter by letter (the posts a table points at, or all of
 * them when there is no table): about a second on a phone. A thread far past that limit (thousands of
 * quotes into 1,500 posts of 1,400 different letters each) used to take half a second a quote; past the budget its
 * remaining quotes are left as text. Ordinary threads never come near it.
 */
internal class FtutterScanBudget(private var left: Long = FTUTTER_ONE_BY_ONE_SCAN_CHARS) {
    fun take(chars: Int): Boolean {
        if (left < chars) {
            left = 0
            return false
        }
        left -= chars
        return true
    }
}

internal const val FTUTTER_ONE_BY_ONE_SCAN_CHARS = 1_000_000_000L
private const val FTUTTER_CANCEL_CHECK_EVERY = 64

/** Up to this many pairs (16 MiB of table) a thread's texts are indexed; beyond, they are gone through one by one. */
internal const val FTUTTER_PAIR_INDEX_MAX_PAIRS = 2L * 1024 * 1024

private const val FTUTTER_POST_SPAN = 1L shl 31

private fun ftutterPairKey(pair: Int, post: Int): Long = (pair.toLong() shl 32) or post.toLong()

/** The first place in the first [size] numbers (ascending) not below [value]. */
private fun LongArray.ftutterLowerBound(size: Int, value: Long): Int {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid] < value) low = mid + 1 else high = mid
    }
    return low
}

private fun ftutterPair(text: String, at: Int): Int = (text[at].code shl 16) or text[at + 1].code

/**
 * ポップアップの上端（px）。原作：1枚目は押した所のすぐ上（収まらなければ上部のバーの下）、返信数の一覧と2枚目からは
 * 上部のバーのすぐ下。
 */
internal fun ftutterPopupTop(
    level: Int,
    anchorTop: Float?,
    height: Int,
    topMargin: Float,
    pinTop: Boolean
): Float {
    if (level > 0 || pinTop) return topMargin
    val anchor = anchorTop ?: return topMargin
    val candidate = anchor - height
    return if (candidate >= topMargin) candidate else topMargin
}

/** 原作のポップアップの下の暗さ（1枚ごとに重なる）。 */
internal const val FTUTTER_POPUP_SCRIM_ALPHA = 0.35f
