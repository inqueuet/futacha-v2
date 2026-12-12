package com.valoser.futacha.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InAppThreadLinksShareTest {
    @Test
    fun theBoardsFormAddressIsReadAsTheThreadPage() {
        assertEquals("https://may.2chan.net/b/res/1449244111.htm",
            InAppThreadLinks.normalized("https://may.2chan.net/b/futaba.php?res=1449244111"))
        assertEquals("https://may.2chan.net/b/res/1449244111.htm",
            InAppThreadLinks.normalized("may.2chan.net/b/futaba.php?res=1449244111"))
        assertNull(InAppThreadLinks.normalized("https://may.2chan.net/b/futaba.php?mode=cat"))
    }

    @Test
    fun aSharedTextGivesItsFirstThreadAddress() {
        assertEquals("https://may.2chan.net/b/res/1449244111.htm",
            InAppThreadLinks.firstIn("スレの題 - ふたば https://may.2chan.net/b/res/1449244111.htm"))
        assertEquals("https://img.2chan.net/b/res/123.htm",
            InAppThreadLinks.firstIn("見て（https://img.2chan.net/b/res/123.htm）。"))
        assertEquals("https://nijiurachan.net/b/news/thread/0a1b-2c",
            InAppThreadLinks.firstIn("https://example.com/x https://nijiurachan.net/b/news/thread/0a1b-2c"))
        assertNull(InAppThreadLinks.firstIn("https://may.2chan.net/b/futaba.php?mode=cat"))
        assertNull(InAppThreadLinks.firstIn("ただの文"))
    }

    /**
     * The regular expression the search used before; kept here to check that the new search finds the same. `(?U)`
     * makes `\s` Unicode white space on this JVM, as it is on Android (ICU).
     */
    private val earlierPattern =
        Regex("(?U)(?:https?://)?(?:[A-Za-z0-9-]+\\.)*(?:2chan\\.net|nijiurachan\\.net)/[^\\s<>\"'）」』】]+")

    private fun earlierFirstIn(text: String): String? = if (text.length > 16_384) null else
        earlierPattern.findAll(text).firstNotNullOfOrNull { InAppThreadLinks.normalized(it.value.trimEnd('.', ',', ')', '、', '。')) }

    @Test
    fun aLongClipboardWithTheAddressAtTheEndIsSearchedOnceThrough() {
        val url = "https://may.2chan.net/b/res/1449244111.htm"
        val letters = "a".repeat(16_384 - url.length - 1)
        // Measured on this JVM only (not an Android figure): the earlier expression took about 0.75 s for this.
        val started = System.nanoTime()
        repeat(20) { assertEquals(url, InAppThreadLinks.firstIn("$letters $url")) }
        assertNull(InAppThreadLinks.firstIn("a".repeat(16_384)))
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        kotlin.test.assertTrue(tookMillis < 500, "20 searches took $tookMillis ms")
        // Several addresses: the first thread address, as before.
        val several = "https://example.com/a may.2chan.net/b/futaba.php?mode=cat img.2chan.net/b/res/9.htm $url"
        assertEquals("https://img.2chan.net/b/res/9.htm", InAppThreadLinks.firstIn(several))
        assertEquals(earlierFirstIn(several), InAppThreadLinks.firstIn(several))
    }

    @Test
    fun theSearchFindsWhatTheEarlierExpressionFound() {
        val pieces = listOf(
            "a", "Z", "9", "-", ".", "/", " ", ":", "<", "」", "。", "、", ")", "'", "\"", "\n", "　", " ", "\u0085", "\u001C", "\t",
            "https://", "http://", "ftp://", "may", "img", "b", "res", "/res/", "123", ".htm", "#x",
            "2chan.net", "nijiurachan.net", "/b/news/thread/", "0a1b-2c", "futaba.php?res=5", "x2chan.net",
        )
        val random = kotlin.random.Random(20261212)
        repeat(30_000) { round ->
            val text = buildString { repeat(random.nextInt(1, 24)) { append(pieces[random.nextInt(pieces.size)]) } }
            assertEquals(earlierFirstIn(text), InAppThreadLinks.firstIn(text), "round $round: \"$text\"")
        }
    }
}
