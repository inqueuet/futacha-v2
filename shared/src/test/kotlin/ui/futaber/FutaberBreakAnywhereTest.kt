package com.valoser.futacha.shared.ui.futaber

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** A header may break between any two shown characters, and never inside one: an emoji came out as two unknown glyphs. */
class FutaberBreakAnywhereTest {
    /** Each is one shown character. */
    private val shown = listOf("a", "9", "あ", "😀", "👍🏽", "👨‍👩‍👧", "❤️", "が", "🇯🇵", "é", "1️⃣", "𠮷")
    private val mark = "\u200B"

    @Test fun aBreakStandsBetweenShownCharactersOnly() {
        val random = Random(20261222)
        repeat(2_000) {
            val pieces = List(random.nextInt(2, 9)) { shown[random.nextInt(shown.size)] }
                // Two flags side by side are read in pairs from the first: still whole flags.
            assertEquals(pieces.joinToString(mark), futaberBreakAnywhere(pieces.joinToString("")), pieces.toString())
        }
    }

    @Test fun spacesStayAsTheyAre() {
        assertEquals("a${mark}b c", futaberBreakAnywhere("ab c"))
        assertEquals("", futaberBreakAnywhere(""))
        assertEquals("😀", futaberBreakAnywhere("😀"))
    }
}
