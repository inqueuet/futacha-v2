package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.*

class CompatTextClipTest {
    @Test fun plainTitlesKeepTheirFirstFourCharacters() {
        assertEquals("ふくろう", toshiakiTakeCharacters("ふくろうの話", 4))
        assertEquals("abc", toshiakiTakeCharacters("abc", 4))
        assertEquals("", toshiakiTakeCharacters(null, 4))
        assertEquals("", toshiakiTakeCharacters("abc", 0))
    }

    @Test fun anEmojiOrItsSequenceIsNeverCutLikeFutabaViewer1820() {
        // Surrogate pair: take(4) would leave half of 🐱.
        assertEquals("ねこ🐱", toshiakiTakeCharacters("ねこ🐱だ", 3))
        assertEquals("ab👍🏽c", toshiakiTakeCharacters("ab👍🏽cd", 4)) // skin tone
        assertEquals("👨‍👩‍👧x", toshiakiTakeCharacters("👨‍👩‍👧xyz", 2)) // ZWJ family
        assertEquals("🇯🇵🇺🇸", toshiakiTakeCharacters("🇯🇵🇺🇸🇫🇷", 2)) // flags pair up
        assertEquals("❤️a", toshiakiTakeCharacters("❤️ab", 2)) // variation selector
        assertEquals("1️⃣2", toshiakiTakeCharacters("1️⃣23", 2)) // keycap
        assertEquals("か゚き", toshiakiTakeCharacters("か゚きく", 2)) // combining semi-voiced mark
        assertEquals("🏴󠁧󠁢󠁳󠁣󠁴󠁿a", toshiakiTakeCharacters("🏴󠁧󠁢󠁳󠁣󠁴󠁿ab", 2)) // tag sequence
    }
}
