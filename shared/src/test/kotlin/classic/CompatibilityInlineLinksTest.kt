package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertIs

class CompatibilityInlineLinksTest {
    @Test
    fun pathologicalLinkCountsAreBounded() {
        val html = List(2_000) { index -> "https://example.test/$index" }.joinToString(" ")

        assertTrue(classicInlineLinks(html).size <= 512)
    }

    @Test
    fun rawUrlIsMappedToDisplayedTextWithoutSentencePunctuation() {
        val links = classicInlineLinks("本文 https://example.test/a?q=1&x=2。")

        assertEquals(
            listOf(ClassicInlineLink(3, 33, "https://example.test/a?q=1&x=2")),
            links
        )
    }

    @Test
    fun ttpAndTtpsSchemesAreLinkedAndOpenWithTheMissingH() {
        assertEquals(
            listOf(ClassicInlineLink(3, 24, "https://example.test/a")),
            classicInlineLinks("本文 ttps://example.test/a。")
        )
        assertEquals(
            listOf(ClassicInlineLink(3, 22, "http://example.test/")),
            classicInlineLinks("本文 ttp://example.test/")
        )
        assertEquals(
            listOf(ClassicInlineLink(3, 23, "http://example.test/")),
            classicInlineLinks("本文 http://example.test/")
        )
    }

    @Test
    fun anchorWithNonUrlLabelOpensItsHttpHref() {
        val html = "本文 <a href=\"https://example.test/docs?a=1&amp;b=2\">公式サイト</a>"

        assertEquals(
            listOf(ClassicInlineLink(3, 8, "https://example.test/docs?a=1&b=2")),
            classicInlineLinks(html)
        )
    }

    @Test
    fun bareApuSmallFilenameIsAnExternalMediaLink() {
        assertEquals(
            listOf(ClassicInlineLink(3, 16, "https://dec.2chan.net/up2/src/fu1234567.jpg")),
            classicInlineLinks("本文 fu1234567.jpg")
        )
    }

    @Test
    fun legacySioAndVoirodaFilesOpenAtTheirReferenceEndpoints() {
        assertEquals(
            listOf(ClassicInlineLink(3, 14, "http://www.nijibox6.com/futabafiles/001/src/sa12345.jpg")),
            classicInlineLinks("本文 sa12345.jpg")
        )
        assertEquals(
            listOf(ClassicInlineLink(3, 10, "http://www.siokarabin.com/futabafiles/big/src/sz12345.html")),
            classicInlineLinks("本文 sz12345")
        )
        assertEquals(
            listOf(ClassicInlineLink(3, 12, "https://voiroda.git-server.com/v/vo123.mp3")),
            classicInlineLinks("本文 vo123.mp3")
        )
    }

    @Test
    fun mailtoAndJavascriptLinksAreNotExternalBrowserTargets() {
        assertEquals(
            emptyList(),
            classicInlineLinks(
                "<a href=\"mailto:test@example.test\">mail</a> " +
                    "<a href=\"javascript:alert(1)\">危険</a>"
            )
        )
    }

    @Test
    fun futabaThreadLinksOpenInsideOnlyForRegisteredBoards() {
        val registered = resolveCompatInlineUrlRoute(
            "http://MAY.2CHAN.NET/b/res/12345.htm?ignored=1#reply",
            mapOf("https://may.2chan.net/b/" to "may-b")
        )
        val internal = assertIs<ClassicInlineUrlRoute.RegisteredThread>(registered)
        assertEquals("may-b", internal.boardKey)
        assertEquals("https://may.2chan.net/b/res/12345.htm", internal.thread.canonicalUrl)

        assertIs<ClassicInlineUrlRoute.UnregisteredThread>(
            resolveCompatInlineUrlRoute(
                "https://img.2chan.net/b/res/54321.htm",
                mapOf("https://may.2chan.net/b/" to "may-b")
            )
        )
        assertIs<ClassicInlineUrlRoute.External>(
            resolveCompatInlineUrlRoute(
                "https://example.test/b/res/12345.htm",
                mapOf("https://may.2chan.net/b/" to "may-b")
            )
        )
    }

    @Test
    fun futabaLookalikeHostNeverRoutesInsideTheApp() {
        assertIs<ClassicInlineUrlRoute.External>(
            resolveCompatInlineUrlRoute(
                "https://evil2chan.net/b/res/12345.htm",
                mapOf("https://evil2chan.net/b/" to "attacker")
            )
        )
    }

    /** An anchor's link is on its own label, never on the same words earlier in the body (they took it before). */
    @Test
    fun anAnchorsLinkIsOnItsOwnLabelNotTheSameWordsBefore() {
        val cases = listOf(
            "資料 を見て<br><a href=\"https://example.test/doc\">資料</a>" to "資料",
            "資料資料 <a href=\"https://example.test/doc\">資料</a> 資料" to "資料",
            "&gt;資料<br>本文 <a href=\"https://example.test/doc\">資料</a>" to "資料",
            "<b>資料</b> と <a href=\"https://example.test/doc\">資料</a>" to "資料",
        )
        cases.forEach { (html, label) ->
            val text = html.toCompatPlainText()
            val link = classicInlineLinks(html).single { it.url == "https://example.test/doc" }
            val anchorText = html.substring(0, html.indexOf("<a ")).toCompatPlainText()
            assertEquals(text.indexOf(label, anchorText.length), link.start, html)
            assertEquals(label, text.substring(link.start, link.endExclusive), html)
        }
    }
}
