package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.*
import com.valoser.futacha.shared.util.takeCharacters

class CompatTextClipTest {
    @Test fun plainTitlesKeepTheirFirstFourCharacters() {
        assertEquals("ふくろう", takeCharacters("ふくろうの話", 4))
        assertEquals("abc", takeCharacters("abc", 4))
        assertEquals("", takeCharacters(null, 4))
        assertEquals("", takeCharacters("abc", 0))
    }

    @Test fun anEmojiOrItsSequenceIsNeverCutLikeFutabaViewer1820() {
        // Surrogate pair: take(4) would leave half of 🐱.
        assertEquals("ねこ🐱", takeCharacters("ねこ🐱だ", 3))
        assertEquals("ab👍🏽c", takeCharacters("ab👍🏽cd", 4)) // skin tone
        assertEquals("👨‍👩‍👧x", takeCharacters("👨‍👩‍👧xyz", 2)) // ZWJ family
        assertEquals("🇯🇵🇺🇸", takeCharacters("🇯🇵🇺🇸🇫🇷", 2)) // flags pair up
        assertEquals("❤️a", takeCharacters("❤️ab", 2)) // variation selector
        assertEquals("1️⃣2", takeCharacters("1️⃣23", 2)) // keycap
        assertEquals("か゚き", takeCharacters("か゚きく", 2)) // combining semi-voiced mark
        assertEquals("🏴󠁧󠁢󠁳󠁣󠁴󠁿a", takeCharacters("🏴󠁧󠁢󠁳󠁣󠁴󠁿ab", 2)) // tag sequence
    }
}
