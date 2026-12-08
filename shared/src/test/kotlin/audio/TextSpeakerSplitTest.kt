package com.valoser.futacha.shared.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Audit 2026-12-08 S16-02: a post over the engine's input limit (4000) made the system voice fail and drop its engine. */
class TextSpeakerSplitTest {
    @Test fun aShortTextIsOnePart() {
        assertEquals(listOf("こんにちは。"), splitTextForSpeech("こんにちは。", 4000))
    }

    @Test fun aLongTextIsCutAtSentenceEndsWithinTheLimit() {
        val sentence = "あ".repeat(99) + "。"
        val text = sentence.repeat(90) // 9000 characters
        val parts = splitTextForSpeech(text, 4000)
        assertEquals(text, parts.joinToString(""), "nothing lost or added")
        assertTrue(parts.all { it.length <= 4000 }, parts.map { it.length }.toString())
        assertTrue(parts.dropLast(1).all { it.endsWith("。") }, "cut after a sentence end")
        assertEquals(listOf(4000, 4000, 1000), parts.map { it.length })
    }

    @Test fun aTextWithoutSentenceEndsIsCutAtTheLimitKeepingSurrogatePairs() {
        val text = "a".repeat(3999) + "😀" + "b".repeat(10)
        val parts = splitTextForSpeech(text, 4000)
        assertEquals(text, parts.joinToString(""))
        assertEquals(3999, parts.first().length, "the pair is not split")
        assertTrue(parts.all { it.length <= 4000 })
    }
}
