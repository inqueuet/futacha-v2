package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.text.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompatNgWordPickTest {
    @Test fun theChosenPartOfTheThreadTextIsTheWord() {
        assertEquals("ねこ", toshiakiPickedNgWord("今日の ねこ スレ", TextRange(3, 6)))
        assertEquals("今日の ねこ スレ", toshiakiPickedNgWord(" 今日の ねこ スレ ", TextRange(0)))
        assertNull(toshiakiPickedNgWord("", TextRange(0)))
        assertEquals(100, toshiakiPickedNgWord("あ".repeat(150), TextRange(0))!!.length)
        // The menu keeps the original's seven items first.
        assertEquals(toshiakiCatalogContextLabels(), (toshiakiCatalogContextLabels() + TOSHIAKI_CATALOG_PICK_NG_WORD).take(7))
    }
}
