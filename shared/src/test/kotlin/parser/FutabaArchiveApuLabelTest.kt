package com.valoser.futacha.shared.parser

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FutabaArchiveApuLabelTest {
    @Test
    fun aBodyWithNeitherWordIsGivenBackAsItIs() {
        for (body in listOf("", "普通の本文<br>&gt;引用", "<a href=\"/f/fu1234567.jpg\">fu1234567.jpg</a>", "[見た] LIN K")) {
            assertSame(body, normalizeFutabaArchiveApuViewLabelHtml(body))
            assertSame(body, normalizeFutabaArchiveApuViewLabelText(body))
        }
    }

    /** The word put in front makes the whole reading run: what it finds after the front is what is found without it. */
    @Test
    fun theShortWayOutChangesNoBody() {
        val pieces = listOf(
            "fu1234567.jpg", "f12.png", "[見る]", "［見る］", "&#91;見る&#93;", "[link]", "[LINK]", "[ Link ]", "[lin\u212A]", "&lbrack;link&rbrack;",
            "<a href=\"https://dec.2chan.net/up2/src/fu1234567.jpg\">", "</a>", "<span class=\"link\">", "</span>", "<br>", "\n", " ", "本文", "見", "る", "link",
        )
        val random = Random(20261226)
        var changed = 0
        repeat(20_000) {
            val body = List(random.nextInt(1, 9)) { pieces.random(random) }.joinToString("")
            val html = normalizeFutabaArchiveApuViewLabelHtml(body)
            assertEquals("見る\n$html", normalizeFutabaArchiveApuViewLabelHtml("見る\n$body"), body)
            assertEquals("見る\n${normalizeFutabaArchiveApuViewLabelText(body)}", normalizeFutabaArchiveApuViewLabelText("見る\n$body"), body)
            if (html != body) changed++
        }
        assertTrue(changed > 2_000, "only $changed bodies held a label")
    }
}
