package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.Post
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A post's attributes are read once from the left: a broken tag with a long run of letters takes about as long as its
 * length (the pattern used tried it again from each letter, a quarter of a second at 16,000), and a page written by
 * the app reads back the same, long values included.
 */
class MhtAttributeReadTest {
    @Test
    fun aLongBrokenAttributeIsReadQuickly() {
        val tag = "<article class=\"res\" data-no=\"1\" " + "a".repeat(64_000) + "></article>"
        // Warm up, then time: the pattern took seconds here.
        repeat(3) { FutaberMhtThreadHtml.parse(tag) }
        val started = System.nanoTime()
        val posts = FutaberMhtThreadHtml.parse(tag)
        val millis = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf("1"), posts.map { it.id })
        assertTrue(millis < 200, "took $millis ms")
    }

    @Test
    fun aWrittenPageReadsBackTheSame() {
        val long = "長い名前".repeat(500)
        val posts = listOf(
            Post("100", 0, long, null, "題 \"引用\" & <b>", null, "本文<br>二行目", null, null),
            Post("101", 1, "としあき", "sage", "", null, "&gt;引用", null, null),
        )
        val html = FutaberMhtThreadHtml.build("題", "https://may.2chan.net/27/res/100.htm", "虹裏", posts, FutaberMhtPageInfo(deletedNotice = "削除 \"x\""))
        val read = FutaberMhtThreadHtml.parse(html)
        assertEquals(posts.map { it.id }, read.map { it.id })
        assertEquals(long, read[0].author)
        assertEquals("sage", read[1].subject)
        assertEquals("削除 \"x\"", FutaberMhtThreadHtml.pageInfo(html).deletedNotice)
    }
}
