package com.valoser.futacha.shared.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextSpeakerTimeoutTest {
    @Test
    fun calculateTextSpeakerTimeoutMillis_scalesWithTextLengthAndCaps() {
        assertEquals(TEXT_SPEAKER_MIN_TIMEOUT_MS, calculateTextSpeakerTimeoutMillis(""))
        assertTrue(calculateTextSpeakerTimeoutMillis("あ".repeat(300)) > TEXT_SPEAKER_MIN_TIMEOUT_MS)
        assertEquals(TEXT_SPEAKER_MAX_TIMEOUT_MS, calculateTextSpeakerTimeoutMillis("あ".repeat(5_000)))
    }

    @Test
    fun everyPartOfALongPostFitsItsTimeAtEverySpeed() {
        for (rate in listOf(0.5f, 0.75f, 1f, 1.5f, 2f)) for (length in listOf(1, 612, 613, 614, 1_226, 1_227, 1_228, 3_000, 4_000, 10_000)) {
            val text = "あ".repeat(length)
            val parts = splitTextForSpeech(text, maxSpeechPartChars(engineLimit = 4_000, rate = rate))
            assertEquals(text, parts.joinToString(""))
            for (part in parts) assertTrue(
                calculateTextSpeakerTimeoutMillis(part, rate) < TEXT_SPEAKER_MAX_TIMEOUT_MS, "a part of $length characters at $rate is cut off"
            )
        }
    }
}
