package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What ends the reading of a thread: its end, the limits of size and number, a cancel; never the time a phone takes. */
class ThreadHtmlReplyParsingBudgetTest {
    private val config = ThreadReplyParsingConfig(
        tag = "ThreadHtmlReplyParsingBudgetTest",
        maxChunkSize = 200_000,
        maxSingleBlockSize = 300_000,
        maxIterations = 2_000,
        maxPosts = 3_000,
        tableRegex = Regex("<table\\b[^>]{0,500}\\bborder\\s*=\\s*['\"]?0['\"]?[^>]{0,500}>", RegexOption.IGNORE_CASE),
        tableEndRegex = Regex("</table>", RegexOption.IGNORE_CASE)
    )

    private fun replies(count: Int): String = buildString {
        repeat(count) { index ->
            append("<table border=0><tr><td><span class=\"cno\">No.${index + 2}</span></td></tr></table>\n")
        }
    }

    private fun post(id: String) = Post(
        id = id, author = null, subject = null, timestamp = "", messageHtml = "", imageUrl = null, thumbnailUrl = null
    )

    @Test fun aCancelEndsTheReading() = runBlocking {
        var read = 0
        val job = launch {
            assertFailsWith<CancellationException> {
                parseThreadReplyBlocks(replies(10), 0, config) { read++; if (read == 3) currentCoroutineContext().cancel(); post("$read") }
            }
        }
        job.join()
        assertEquals(3, read)
    }

    @Test fun theNumberOfPostsEndsTheReading() = runBlocking {
        val result = parseThreadReplyBlocks(replies(10), 0, config.copy(maxPosts = 4)) { post("1") }
        assertEquals(4, result.posts.size)
        assertTrue(result.isTruncated)
    }

    /** Every post quoting a line that every post has: the matches grow with the square of the posts, and stop at the limit. */
    @Test fun theWorkOnQuoteLinksHasALimitThatALongThreadDoesNotReach() = runBlocking {
        fun thread(count: Int, body: (Int) -> String) = buildString {
            append("<div class=\"thre\" data-res=\"100\"><span class=\"cno\">No.100</span><blockquote>本文</blockquote></div>")
            repeat(count) { append("<table border=0><tr><td class=rtd><span class=\"cno\">No.${101 + it}</span><blockquote>${body(it)}</blockquote></td></tr></table>") }
        }
        val usual = ThreadHtmlParserCore.parseThread(thread(1_900) { "<font color=\"#789922\">&gt;レス${it - 1}の一行目</font><br>レス${it}の一行目<br>二行目" })
        assertEquals(1_901, usual.posts.size)
        assertTrue(usual.quoteReferencesComplete)
        assertEquals(1, usual.posts[500].referencedCount)
        val limited = ThreadHtmlParserCore.parseThread(thread(300) { "<font color=\"#789922\">&gt;同じ</font><br>同じ" }, null, 5_000L)
        assertFalse(limited.quoteReferencesComplete)
        assertFalse(limited.isTruncated)
        assertEquals(301, limited.posts.size)
    }

    /** A clock in the parser gives a slow phone other posts than a fast one: at 100 ms a post lost its text. */
    @Test fun theParsersHaveNoClock() {
        val files = File("src/main/kotlin/parser").walk().filter { it.extension == "kt" }.toList()
        assertTrue(files.size >= 5, "the parser moved")
        val clocks = Regex("withTimeout|withSilenceLimit|TimeSource|TimeMark|elapsedNow|nanoTime|currentTimeMillis|elapsedRealtime")
        val timed = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val code = line.substringBefore("//").trim()
                if (!code.startsWith("*") && clocks.containsMatchIn(code)) "${file.name}:${i + 1}: $code" else null
            }
        }
        assertEquals(emptyList(), timed)
    }
}
