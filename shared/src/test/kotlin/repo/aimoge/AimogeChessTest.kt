package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.network.aimoge.AimogeChessPosition
import com.valoser.futacha.shared.network.aimoge.AimogePage
import com.valoser.futacha.shared.network.aimoge.AimogePostDto
import com.valoser.futacha.shared.network.aimoge.aimogeChessBoards
import com.valoser.futacha.shared.network.aimoge.aimogeInAppLinks
import com.valoser.futacha.shared.network.aimoge.aimogePosts
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The boards of a chess thread: the moves the replies name, by the rules of chess and of the site. */
class AimogeChessTest {
    private fun play(moves: String): AimogeChessPosition? =
        moves.split(' ').fold(AimogeChessPosition.START as AimogeChessPosition?) { board, move -> board?.play(move) }

    /** The rows from the 8th, a digit for that many empty squares, as chess programs write a position. */
    private fun rows(board: AimogeChessPosition?): String = assertNotNull(board).squares.chunked(8).joinToString("/") { row ->
        Regex(" +").replace(row) { it.value.length.toString() }
    }

    @Test fun aWholeGameEndsWhereItEnded() {
        // The game played in the thread the rules were read from (the 「不滅の名局」 of 1851).
        val game = "e4 e5 f4 exf4 Bc4 Qh4+ Kf1 b5 Bxb5 Nf6 Nf3 Qh6 d3 Nh5 Nh4 Qg5 Nf5 c6 g4 Nf6 Rg1 cxb5 h4 Qg6 h5 Qg5 Qf3 Ng8 Bxf4 Qf6 " +
            "Nc3 Bc5 Nd5 Qxb2 Bd6 Bxg1 e5 Qxa1+ Ke2 Na6 Nxg7+ Kd8 Qf6+ Nxf6 Be7#"
        assertEquals("r1bk3r/p2pBpNp/n4n2/1p1NP2P/6P1/3P4/P1P1K3/q5b1", rows(play(game)))
    }

    /** A position from its [rows], as [rows] writes them. */
    private fun board(rows: String, white: Boolean = true, castling: String = "") = AimogeChessPosition(
        Regex("[1-8]").replace(rows.replace("/", "")) { " ".repeat(it.value.toInt()) }, white, castling, -1
    )

    @Test fun theSpecialMovesAreKnown() {
        assertEquals("r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQ1RK1", rows(play("e4 e5 Nf3 Nc6 Bc4 Bc5 O-O")))
        assertEquals("2kr1bnr/pppqpppp/2n5/3p1b2/3P1B2/2N5/PPPQPPPP/2KR1BNR", rows(play("d4 d5 Nc3 Nc6 Bf4 Bf5 Qd2 Qd7 O-O-O 0-0-0")))
        assertEquals("rnbqkbnr/ppp1p1pp/3P4/5p2/8/8/PPPP1PPP/RNBQKBNR", rows(play("e4 f5 e5 d5 exd6")), "a pawn takes one that passed it")
        assertNull(play("e4 f5 e5 d5 Nf3 Nf6 exd6"), "only at once")
        assertEquals("3Nk3/8/8/8/8/8/8/4K3", rows(board("3rk3/2P5/8/8/8/8/8/4K3").play("cxd8=N")))
        assertNull(board("4k3/P7/8/8/8/8/8/4K3").play("a8"), "a pawn on the last row becomes a piece")
    }

    @Test fun whatIsNoMoveGivesNoBoard() {
        for (moves in listOf("e5", "Nd2", "Ke2", "O-O", "exd5", "e4 e5 Qh6", "e4 e5 Bc4 Nc6 Bxd5", "e4 e5 e6", "e4 e5 Nxf3", "e4 e4", "e4 e5 Zz9")) assertNull(play(moves), moves)
        val twoKnights = board("4k3/8/8/8/8/8/8/2N1N1K1")
        assertNull(twoKnights.play("Nd3"), "either could go there")
        assertEquals("4k3/8/8/8/8/3N4/8/4N1K1", rows(twoKnights.play("Ncd3")))
        assertEquals("4k3/8/8/8/8/3N4/8/2N3K1", rows(twoKnights.play("Ned3")))
        val pinned = board("k3r3/8/8/8/8/8/4N3/N3K3")
        assertNull(pinned.play("Nc3"), "it would leave the king open")
        assertNull(board("k4r2/8/8/8/8/8/8/4K2R", castling = "K").play("O-O"), "the king does not pass an attacked square")
        assertNotNull(board("k6r/8/8/8/8/8/8/4K2R", castling = "K").play("O-O"))
        assertNull(play("e4 e5 Nf3 Nc6 Bc4 Bc5 Ke2 a6 Ke1 a5 O-O"), "the king had moved")
        assertNull(play("a4 b5 axb5 a5 Nc3 a4 Nf3 a3 g3 axb2 Bg2 bxa1=Q Nxa1"), "no knight reaches a1")
        assertNull(play("g3 b6 Bg2 Bb7 Bxb7 a6 Bxa8 a5 Nf3 e6 O-O Na6 d3 Qe7 c3 O-O-O"), "the rook was taken")
    }

    private fun post(seq: Long, body: String, chess: Boolean = false, status: String? = "public") =
        AimogePostDto(id = "p$seq", seq = seq, postSequenceNo = 100 + seq, body = body, chessEnabled = chess, status = status)

    @Test fun theRepliesPlayOnTheBoardOfThePostTheyName() {
        val posts = listOf(
            post(0, "ルール無用\n!chess ではない", chess = true), post(1, "始める\n!chess"), post(2, ">No.101\nd4\n一言"), post(3, ">no. 102 d5"),
            post(4, ">No.101\ne4"), post(5, ">No.103\nKd2\n>No.101\nc4"), post(6, ">No.103\nQd4"), post(7, ">No.106\nc4"),
            post(8, "雑談\nd4"), post(9, ">No.102\r\nNf6"), post(10, "!chess", status = "unavailable"), post(11, ">No.999\nd4")
        )
        val boards = aimogeChessBoards(posts)
        assertEquals(listOf(101L, 102L, 103L, 104L, 109L), boards.keys.sorted(), "two moves in one post, an illegal one and an unknown board draw none")
        assertEquals("rnbqkbnr/ppp1pppp/8/3p4/3P4/8/PPP1PPPP/RNBQKBNR", rows(boards[103L]))
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR", rows(boards[104L]), "a side line from the start")
        assertEquals(emptyMap(), aimogeChessBoards(posts.map { it.copy(chessEnabled = false) }))

        val shown = aimogePosts(posts, "aimg").first { it.id == "103" }.messageHtml
        val text = messageHtmlToPlainText(shown)
        val (range, url) = aimogeInAppLinks(shown, text).single()
        assertEquals("チェスの盤を見る", text.substring(range))
        assertEquals(AimogePage.Chess(boards.getValue(103L).squares, whiteToMove = true), AimogePage.of(url))
        for (broken in listOf(url + "w", url.dropLast(1), url.replace('r', '<'), "https://nijiurachan.net/")) assertNull(AimogePage.of(broken), broken)
    }
}
