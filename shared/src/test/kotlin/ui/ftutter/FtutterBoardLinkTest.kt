package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.BoardSummary
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 stage 5 (7-2 B): the board deep link's decision, taken out of FtutterApp's `LaunchedEffect`. The table is
 * what the effect answered before (it compared the canonical board URLs the same way).
 */
class FtutterBoardLinkTest {
    private val img = BoardSummary(id = "img", name = "img", category = "", url = "https://img.2chan.net/b/futaba.php", description = "")
    private val may = BoardSummary(id = "may", name = "may", category = "", url = "https://may.2chan.net/b/", description = "")
    private val boards = listOf(img, may)

    @Test fun answersAsTheEffectDid() {
        val table = listOf(
            "https://img.2chan.net/b/" to FtutterBoardLink.Open(img),
            "https://img.2chan.net/b/futaba.php" to FtutterBoardLink.Open(img),
            "http://IMG.2chan.net//b/futaba.htm" to FtutterBoardLink.Open(img),
            "https://may.2chan.net/b/futaba.php?mode=cat" to FtutterBoardLink.Open(may),
            "https://dat.2chan.net/b/" to FtutterBoardLink.UnknownBoard,
            "https://img.2chan.net/b/res/123.htm" to FtutterBoardLink.Unparsed,
            "https://example.com/b/" to FtutterBoardLink.Unparsed,
            "not a url" to FtutterBoardLink.Unparsed,
        )
        for ((raw, expected) in table) assertEquals(expected, ftutterResolveBoardLink(raw, boards), raw)
    }

    @Test fun theFirstOfTwoBoardsWithTheSameUrlWins() {
        val twin = may.copy(id = "may2")
        assertEquals(FtutterBoardLink.Open(may), ftutterResolveBoardLink("https://may.2chan.net/b/", listOf(may, twin)))
    }
}
