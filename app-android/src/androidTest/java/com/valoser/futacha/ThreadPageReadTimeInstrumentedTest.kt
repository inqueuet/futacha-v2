package com.valoser.futacha

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.parser.createHtmlParser
import com.valoser.futacha.shared.service.replaceSavedMediaPaths
import com.valoser.futacha.shared.ui.ftutter.parseFtutterPreferencesXml
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Work over a whole page grows with the page, not with its square. Only a device shows it: Android copies the text into
 * every new matcher, the JVM of the unit tests does not. 4 times the size may take up to 8 times the time (4 when it
 * grows with the size, 16 with the square; the best of three runs, so a busy moment does not decide).
 */
@RunWith(AndroidJUnit4::class)
class ThreadPageReadTimeInstrumentedTest {
    private fun page(replies: Int) = buildString {
        append("<html><body><div class=\"thre\" data-res=\"100\"><span class=\"cno\">No.100</span><blockquote>本文</blockquote></div>")
        repeat(replies) {
            append("<table border=0><tr><td class=rtd><span class=\"cno\">No.${101 + it}</span><a href=\"/b/src/17${it}.jpg\">17$it.jpg</a>")
            append("<blockquote>${"あいうえお$it".repeat(60)}</blockquote></td></tr></table>\n")
        }
        append("</body></html>")
    }

    private fun millis(work: () -> Unit): Double = (1..3).minOf { val from = System.nanoTime(); work(); (System.nanoTime() - from) / 1e6 }

    private fun growsWithTheSize(name: String, work: (Int) -> () -> Unit) {
        val small = work(500)
        val large = work(2_000)
        small(); small()
        val (one, four) = millis(small) to millis(large)
        assertTrue("$name: 500 took $one ms, 2,000 took $four ms", four < one * 8)
    }

    @Test fun aThreadIsReadInTimeThatGrowsWithItsReplies() = growsWithTheSize("read") { replies ->
        val html = page(replies)
        val parser = createHtmlParser()
        ({ assertEquals(minOf(replies, 2_000) + 1, runBlocking { parser.parseThread(html, "https://may.2chan.net/b/res/100.htm") }.posts.size) })
    }

    @Test fun aSavedPageIsRewrittenInTimeThatGrowsWithItsLinks() = growsWithTheSize("rewrite") { replies ->
        val html = page(replies)
        ({ assertTrue("/b/src/170.jpg" !in replaceSavedMediaPaths(html, "b", emptyMap())) })
    }

    @Test fun settingsAreReadInTimeThatGrowsWithTheirEntries() = growsWithTheSize("settings") { entries ->
        val xml = (0 until entries * 4).joinToString("\n", "<map>", "</map>") { "<string name=\"flutter.k$it\">${"値".repeat(100)}</string>" }
        ({ assertEquals(entries * 4, parseFtutterPreferencesXml(xml).size) })
    }
}
