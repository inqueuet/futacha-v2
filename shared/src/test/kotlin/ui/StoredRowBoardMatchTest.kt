package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.registeredBoardOf
import com.valoser.futacha.shared.ui.board.boards.createCustomBoardSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A stored row opens on the board of its address, however the boards were deleted and added since. */
class StoredRowBoardMatchTest {
    private val urls = listOf("https://img.2chan.net/b/", "https://may.2chan.net/b/", "https://dat.2chan.net/b/", "https://img.2chan.net/18/")

    @Test
    fun everyDeleteAndAddLeavesARowOnItsOwnBoardOrOnNone() {
        var idsGivenAgain = 0
        for (own in urls) for (added in urls) for (sameName in listOf(true, false)) {
            val board = createCustomBoardSummary("二次元裏", own, emptyList())
            val next = createCustomBoardSummary(if (sameName) board.name else "別の板", added, emptyList())
            if (own != added && next.id == board.id) idsGivenAgain++
            for (row in listOf(own, "${own}res/123.htm", "${own}futaba.php", own.replace("https", "http"))) {
                val found = registeredBoardOf(board.id, board.name, row, listOf(next))
                assertEquals(next.takeIf { own == added }, found, "$row beside $added")
                assertEquals(board, registeredBoardOf(next.id, next.name, row, listOf(next, board).distinctBy(BoardSummary::url).let {
                    if (own == added) listOf(board) else it
                }))
            }
        }
        check(idsGivenAgain > 0) { "no id was given out again: nothing was tried" }
    }

    @Test
    fun aRowWithoutAnAddressIsFoundByItsIdOrByANameOneBoardHas() {
        val img = BoardSummary("b", "二次元裏", "", urls[0], "")
        val may = BoardSummary("b-2", "二次元裏", "", urls[1], "")
        assertEquals(may, registeredBoardOf("b-2", "x", "", listOf(img, may)))
        assertEquals(img, registeredBoardOf("gone", "二次元裏", "", listOf(img)))
        assertNull(registeredBoardOf("gone", "二次元裏", "", listOf(img, may)))
    }

    @Test
    fun anAddressThatCannotBeReadIsNoBoard() =
        assertNull(registeredBoardOf("b", "二次元裏", "???", listOf(BoardSummary("b", "二次元裏", "", urls[0], ""))))
}
