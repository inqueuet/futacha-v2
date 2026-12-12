package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.parser.messageHtmlToLines
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Audit C1: the quote ranges are found as before, but a troll's post of hundreds of quote lines no longer runs for minutes. */
class FtutterQuoteRangeBudgetTest {
    private fun q(text: String) = "<font color=\"#789922\">&gt;$text</font>"
    private fun post(id: String, html: String) = Post(
        id = id, author = null, subject = null, timestamp = "", messageHtml = html, imageUrl = null, thumbnailUrl = null
    )

    @Test
    fun randomThreadsGetTheSameLinksAsTryingEveryRange() {
        val words = listOf("あ", "い", "うえ", "お", "かき", "No.3", "x")
        repeat(300) { seed ->
            val random = Random(seed)
            val posts = (0 until 8).map { i ->
                val lines = (0 until random.nextInt(1, 6)).map {
                    val text = (0 until random.nextInt(1, 3)).joinToString("") { words.random(random) }
                    if (i > 0 && random.nextInt(3) == 0) q(text) else text
                }
                post("${i + 1}", lines.joinToString("<br>"))
            }
            assertEquals(exhaustiveLinks(posts), ftutterRelinkQuotes(posts).map { it.quoteReferences }, "seed $seed")
        }
    }

    /** As above, with file names (also found in later posts), No. quotes and repeated bodies in the mix. */
    @Test
    fun randomThreadsWithFilesAndNumbersGetTheSameLinksAsTheOneByOneSearch() {
        val words = listOf("あ", "い", "No.2", "No.5", "1.jpg", "2.png", "お")
        repeat(400) { seed ->
            val random = Random(seed)
            val posts = (0 until 9).map { i ->
                val lines = (0 until random.nextInt(1, 5)).map {
                    val text = (0 until random.nextInt(1, 3)).joinToString("") { words.random(random) }
                    if (i > 0 && random.nextInt(2) == 0) q(text) else text
                }
                val image = if (random.nextInt(3) == 0) "https://may.2chan.net/b/src/${random.nextInt(1, 3)}.jpg" else null
                post("${i + 1}", lines.joinToString("<br>")).copy(imageUrl = image)
            }
            assertEquals(exhaustiveLinks(posts), ftutterRelinkQuotes(posts).map { it.quoteReferences }, "seed $seed")
        }
    }

    /** A thousand posts whose quotes point at nothing: each quote no longer goes through every earlier post. */
    @Test
    fun aLongThreadOfQuotesThatPointAtNothingIsLinkedQuickly() {
        val posts = (1..1500).map { i -> post("$i", q("消えたレス$i の文") + "<br>" + q("もう一つ$i") + "<br>" + "本文".repeat(500)) }
        ftutterRelinkQuotes(posts.take(50))
        val started = TimeSource.Monotonic.markNow()
        val linked = ftutterRelinkQuotes(posts)
        val took = started.elapsedNow()
        assertTrue(linked.all { post -> post.quoteReferences.all { it.targetPostIds.isEmpty() } })
        assertTrue(took.inWholeMilliseconds < 1_000, "took $took")
    }

    @Test
    fun aPostOfHundredsOfQuoteLinesIsLinkedQuickly() {
        val earlier = (1..200).map { post("$it", "あ<br>い<br>本文$it") }
        // Every line matches by itself, no two lines together do (the worst case for trying ranges).
        val troll = post("201", (1..400).joinToString("<br>") { q(if (it % 2 == 0) "あ" else "い") } + "<br>荒らし")
        val started = TimeSource.Monotonic.markNow()
        val linked = ftutterRelinkQuotes(earlier + troll).last().quoteReferences
        assertTrue(started.elapsedNow().inWholeSeconds < 10, "took ${started.elapsedNow()}")
        assertEquals(400, linked.size)
        assertTrue(linked.all { it.targetPostIds.isNotEmpty() })
    }

    @Test
    fun aCancelStopsTheWork() {
        val posts = (1..50).map { post("$it", "${q("あ")}<br>本文") }
        var calls = 0
        assertFailsWith<IllegalStateException> {
            ftutterRelinkQuotes(posts) { if (++calls > 5) throw IllegalStateException("cancelled") }
        }
    }

    // ---- The algorithm before C1 (every range, longest first), kept here as the reference. ----

    private class Text(val body: String, val bodyWithoutQuotes: String, val fileName: String?, val lines: List<String>)

    private fun exhaustiveLinks(posts: List<Post>): List<List<QuoteReference>> {
        val texts = posts.map { p ->
            val lines = messageHtmlToLines(p.messageHtml).map { it.trimEnd() }
            Text(lines.joinToString("\n"), lines.filterNot(::ftutterIsQuoteLine).joinToString("\n"),
                p.imageUrl?.substringBefore('?')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }, lines)
        }
        fun query(line: String) = line.trim().drop(1)
        fun find(index: Int, query: String): Int? {
            if (query.isBlank()) return null
            val earlier = (index - 1) downTo 0
            Regex("^No\\.(\\d+)$").matchEntire(query)?.let { m -> earlier.firstOrNull { posts[it].id == m.groupValues[1] }?.let { return it } }
            earlier.firstOrNull { texts[it].fileName == query }?.let { return it }
            ((index + 1) until posts.size).firstOrNull { texts[it].fileName == query }?.let { return it }
            earlier.firstOrNull { texts[it].body == query }?.let { return it }
            earlier.firstOrNull { texts[it].bodyWithoutQuotes.contains(query) }?.let { return it }
            earlier.firstOrNull { texts[it].body.contains(query) }?.let { return it }
            return null
        }
        fun range(index: Int, lines: List<String>, from: Int, until: Int, out: MutableList<QuoteReference>) {
            if (from >= until) return
            for (length in (until - from) downTo 1) for (start in from..(until - length)) {
                val r = lines.subList(start, start + length)
                val t = find(index, r.joinToString("\n") { query(it) })
                if (t != null) {
                    range(index, lines, from, start, out)
                    out += QuoteReference(r.joinToString("\n"), listOf(posts[t].id))
                    range(index, lines, start + length, until, out)
                    return
                }
            }
            out += QuoteReference(lines.subList(from, until).joinToString("\n"), emptyList())
        }
        return posts.indices.map { index ->
            val blocks = mutableListOf<List<String>>()
            var current = mutableListOf<String>()
            texts[index].lines.forEach { line ->
                if (ftutterIsQuoteLine(line)) current += line.trim()
                else if (current.isNotEmpty()) { blocks += current; current = mutableListOf() }
            }
            if (current.isNotEmpty()) blocks += current
            val out = mutableListOf<QuoteReference>()
            blocks.forEach { block ->
                if (index == 0) { out += QuoteReference(block.joinToString("\n"), emptyList()); return@forEach }
                var run = mutableListOf<String>()
                fun flush() { if (run.isNotEmpty()) range(index, run, 0, run.size, out); run = mutableListOf() }
                block.forEach { line ->
                    val qq = query(line)
                    if (qq.startsWith("ID:", true) || qq.startsWith("IP:", true)) { flush(); out += QuoteReference(line, emptyList()) }
                    else run += line
                }
                flush()
            }
            out
        }
    }

    private val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun <T> allocatedBy(block: () -> T): Pair<T, Long> {
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        val result = block()
        return result to (threads.getThreadAllocatedBytes(id) - before)
    }

    /** 1,500 posts of 500 letters drawn from 2,000 kanji (pairs that rarely repeat), as the memory audit measured. */
    private fun manyLetterPosts(lastQuote: String?): List<Post> {
        val random = Random(7)
        val letters = (0 until 2_000).map { (0x4E00 + it).toChar() }
        return (1..1_500).map { i ->
            val body = (0 until 500).map { letters[random.nextInt(letters.size)] }.joinToString("")
            post("$i", if (i == 1_500 && lastQuote != null) q(lastQuote) + "<br>" + body else body)
        }
    }

    @Test
    fun aThreadOfManyLettersWithoutQuotesMakesNoTable() {
        val posts = manyLetterPosts(lastQuote = null)
        val (_, bytes) = allocatedBy { ftutterRelinkQuotes(posts) }
        assertTrue(bytes < 24L * 1024 * 1024, "allocated ${bytes / 1024 / 1024} MiB")
    }

    @Test
    fun oneQuoteAtTheEndOfAThreadOfManyLettersStaysSmall() {
        val posts = manyLetterPosts(lastQuote = "どこにも無い一行")
        val (linked, bytes) = allocatedBy { ftutterRelinkQuotes(posts) }
        assertTrue(linked.last().quoteReferences.single().targetPostIds.isEmpty())
        // The table is 8 bytes a pair for each of the two texts (about 12 MiB); the boxed table was many times that.
        assertTrue(bytes < 64L * 1024 * 1024, "allocated ${bytes / 1024 / 1024} MiB")
    }

    @Test
    fun aCancelWhileTheTableIsMadeStopsIt() {
        var calls = 0
        val texts = (1..1_000).map { "本文$it と続く文" }
        val joined = FtutterJoinedTexts(texts, { if (++calls > 3) throw kotlinx.coroutines.CancellationException("left") })
        assertFailsWith<kotlinx.coroutines.CancellationException> { joined.lastContaining("続く文", 999) }
        assertTrue(calls in 4..20, "calls $calls")
    }

    @Test
    fun aTableTooBigForItsBudgetFallsBackToTheOneByOneSearch() {
        val texts = listOf("あ".repeat((FTUTTER_PAIR_INDEX_MAX_PAIRS + 10).toInt()), "いう")
        assertEquals(0, FtutterJoinedTexts(texts).lastContaining("ああ", 1))
        assertEquals(null, FtutterJoinedTexts(texts).lastContaining("いう", 1))
    }

    /** Gone through one by one, the same answers come until the budget is spent; then nothing more is found. */
    @Test
    fun theOneByOneSearchStopsWhenItsBudgetIsSpent() {
        val texts = (0 until 100).map { "本文$it-" + "あ".repeat(98) }
        val budget = FtutterScanBudget(left = 100L * 100 * 3)
        val joined = FtutterJoinedTexts(texts, {}, budget)
        // A one-letter quote is always gone through one by one.
        assertEquals(99, joined.lastContaining("あ", 100))
        assertEquals(null, joined.lastContaining("い", 100))
        assertEquals(null, joined.lastContaining("い", 100))
        assertEquals(null, joined.lastContaining("い", 100), "spent: not found, not gone through again")
        assertEquals(null, joined.lastContaining("あ", 100))
    }

    /** A cancel is seen inside one search gone through one by one, not only between searches. */
    @Test
    fun aCancelIsSeenInsideOneSearch() {
        val texts = (0 until 1_000).map { "x" }
        var checks = 0
        val joined = FtutterJoinedTexts(texts, { if (++checks > 2) throw kotlinx.coroutines.CancellationException("left") })
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> { joined.lastContaining("y", 1_000) }
    }

    /** Through the table too: posts that have every pair of a quote but not the quote use up the same budget. */
    @Test
    fun theTableSearchUsesTheBudgetToo() {
        // Every post has the pairs 「あい」「いい」「いあ」「ああ」, so a quote made of them is looked for in all of them.
        val texts = (0 until 200).map { "あいいあ".repeat(50) }
        val budget = FtutterScanBudget(left = 200L * 200 * 2)
        val joined = FtutterJoinedTexts(texts, {}, budget)
        assertEquals(null, joined.lastContaining("あいあ", 200))
        assertEquals(null, joined.lastContaining("いあい", 200))
        assertEquals(null, joined.lastContaining("いいあ", 200), "spent: not found (it is in every post)")
    }
}
