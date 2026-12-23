package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.QuoteReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** 連鎖NG: the replies to a hidden post go too, however they are known to be replies. */
class ClassicNgChainTest {
    private fun post(position: Int, text: String, vararg quoted: Int, parsed: Boolean = false, redacted: Boolean = false) = ClassicPostSnapshot(
        position = position, postNo = "${100 + position}", timestamp = "", messageHtml = text, isContentRedacted = redacted,
        quoteReferences = quoted.map { QuoteReference("&gt;No.${100 + it}", listOf("${100 + it}")) }, quoteReferencesParsed = parsed
    )
    private fun nos(vararg positions: Int) = positions.map { "${100 + it}" }.toSet()

    /** The posts as a page's reader leaves them, and as an old saved copy without references has them. */
    private val parsed = listOf(
        post(0, "スレ", parsed = true), post(1, "荒らし", parsed = true), post(2, "返信", 1, parsed = true), post(3, "孫", 2, parsed = true),
        post(4, "別の話", 0, parsed = true), post(5, "両方", 1, 4, parsed = true), post(6, "&gt;荒らし", parsed = true)
    )
    private val old = listOf(
        post(0, "スレ"), post(1, "荒らし"), post(2, "&gt;荒らし<br>返信"), post(3, "&gt;返信<br>孫"), post(4, "&gt;スレ<br>別の話"),
        post(5, "&gt;No.101<br>&gt;別の話<br>両方")
    )

    @Test fun everyReplyDownTheChainIsFoundAndNothingElse() {
        assertEquals(nos(2, 3, 5), classicNgChain(parsed, nos(1)))
        assertEquals(nos(2, 3, 5), classicNgChain(old, nos(1)))
        assertEquals(emptySet(), classicNgChain(parsed, nos(3)))
        assertEquals(emptySet(), classicNgChain(parsed, emptySet()))
        assertEquals(nos(3), classicNgChain(parsed, nos(1, 2, 5)), "what is hidden already is not told again")
    }

    @Test fun aPostWhoseTextIsCoveredQuotesNothingAndACircleEnds() {
        assertEquals(emptySet(), classicNgChain(listOf(post(0, "a"), post(1, "b", 0, redacted = true)), nos(0)))
        val circle = listOf(post(0, "a", 2, parsed = true), post(1, "b", 0, parsed = true), post(2, "c", 1, 2, parsed = true))
        assertEquals(nos(1, 2), classicNgChain(circle, nos(0)))
    }

    @Test fun offOrWithNothingHiddenTheListIsLeftAsItIs() {
        val shown = parsed.filter { it.postNo != "101" }
        assertSame(shown, withoutNgChain(parsed, shown, chain = false))
        assertSame(parsed, withoutNgChain(parsed, parsed, chain = true))
        assertEquals(listOf("100", "104", "106"), withoutNgChain(parsed, shown, chain = true).map { it.postNo })
    }
}
