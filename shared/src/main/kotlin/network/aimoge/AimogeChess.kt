package com.valoser.futacha.shared.network.aimoge

/**
 * A chess position an あいもげ thread's replies came to (a thread its poster made with `#chess`). [squares] is a8…h1, as
 * the board is read from the top: capitals are white's pieces, a blank is an empty square.
 */
internal data class AimogeChessPosition(
    val squares: String,
    val whiteToMove: Boolean,
    /** The castlings still allowed, of `KQkq`. */
    private val castling: String,
    /** The square a pawn that just went two steps passed over, or -1. */
    private val passed: Int
) {
    /** The position after [san] (`Nf3`, `exd5`, `O-O`, `e8=Q+`), or null when no legal move, or more than one, reads so. */
    fun play(san: String): AimogeChessPosition? {
        val move = san.trimEnd('+', '#').replace('0', 'O')
        if (move == "O-O" || move == "O-O-O") return castle(short = move == "O-O")
        val match = sanRegex.matchEntire(move) ?: return null
        val (name, file, rank, target, promotion) = match.destructured
        val piece = own(name.ifEmpty { "P" }[0])
        val to = squareAt(target)
        val takes = 'x' in move
        val pawn = name.isEmpty()
        val lastRank = to / 8 == if (whiteToMove) 0 else 7
        if (pawn && lastRank != promotion.isNotEmpty()) return null
        if (takes != (squares[to] != EMPTY || (pawn && to == passed))) return null
        return squares.indices.filter { from ->
            squares[from] == piece && (file.isEmpty() || 'a' + from % 8 == file[0]) && (rank.isEmpty() || '8' - from / 8 == rank[0]) &&
                reaches(from, to) && (!pawn || takes == (from % 8 != to % 8))
        }.mapNotNull { from -> moved(from, to, promotion.firstOrNull()) }.singleOrNull()
    }

    private fun own(piece: Char) = if (whiteToMove) piece.uppercaseChar() else piece.lowercaseChar()
    private fun isOwn(piece: Char) = piece != EMPTY && piece.isUpperCase() == whiteToMove

    private fun castle(short: Boolean): AimogeChessPosition? {
        val right = own(if (short) 'K' else 'Q')
        val row = if (whiteToMove) 56 else 0
        val between = if (short) listOf(row + 5, row + 6) else listOf(row + 1, row + 2, row + 3)
        if (right !in castling || between.any { squares[it] != EMPTY }) return null
        val way = if (short) listOf(row + 4, row + 5, row + 6) else listOf(row + 4, row + 3, row + 2)
        if (way.any { attacked(squares, it, byWhite = !whiteToMove) }) return null
        val board = squares.toCharArray()
        board[row + 4] = EMPTY
        board[if (short) row + 7 else row] = EMPTY
        board[way[2]] = own('K')
        board[way[1]] = own('R')
        return next(board.concatToString(), passedOver = -1)
    }

    /** Whether the piece on [from] can go to [to], whatever its king comes to. */
    private fun reaches(from: Int, to: Int): Boolean {
        if (from == to || isOwn(squares[to])) return false
        val piece = squares[from]
        if (piece.uppercaseChar() != 'P') return attacks(squares, from, to)
        val ahead = if (whiteToMove) -8 else 8
        val start = from / 8 == if (whiteToMove) 6 else 1
        if (from % 8 != to % 8) return attacks(squares, from, to) && (squares[to] != EMPTY || to == passed)
        return squares[to] == EMPTY && (to == from + ahead || (start && to == from + 2 * ahead && squares[from + ahead] == EMPTY))
    }

    /** Null when the move leaves its own king under attack. */
    private fun moved(from: Int, to: Int, promotion: Char?): AimogeChessPosition? {
        val board = squares.toCharArray()
        val pawn = board[from].uppercaseChar() == 'P'
        if (pawn && to == passed) board[to + if (whiteToMove) 8 else -8] = EMPTY
        board[to] = promotion?.let(::own) ?: board[from]
        board[from] = EMPTY
        val after = board.concatToString()
        val king = after.indexOf(own('K'))
        if (king < 0 || attacked(after, king, byWhite = !whiteToMove)) return null
        val gone = rightsOfSquare.filterKeys { it == from || it == to }.values.joinToString("")
        return next(after, if (pawn && kotlin.math.abs(to - from) == 16) (from + to) / 2 else -1, gone)
    }

    private fun next(board: String, passedOver: Int, gone: String = if (whiteToMove) "KQ" else "kq") =
        AimogeChessPosition(board, !whiteToMove, castling.filterNot { it in gone }, passedOver)

    /** What a link carries of the position: what is shown, no more ([read] gives it back). */
    fun shownCode(): String = squares.replace(EMPTY, '.') + if (whiteToMove) "w" else "b"

    companion object {
        const val EMPTY = ' '
        private val shownCodeRegex = Regex("([.KQRBNPkqrbnp]{64})([wb])")
        private val sanRegex = Regex("([KQRBN]?)([a-h]?)([1-8]?)x?([a-h][1-8])(?:=([QRBN]))?")
        private val rightsOfSquare = mapOf(0 to "q", 4 to "kq", 7 to "k", 56 to "Q", 60 to "KQ", 63 to "K")

        val START = AimogeChessPosition(
            "rnbqkbnr" + "p".repeat(8) + " ".repeat(32) + "P".repeat(8) + "RNBQKBNR", whiteToMove = true, castling = "KQkq", passed = -1
        )

        /** The board and the side to move of a [shownCode], or null for anything else. */
        fun read(code: String): Pair<String, Boolean>? {
            val (board, side) = shownCodeRegex.matchEntire(code)?.destructured ?: return null
            return board.replace('.', EMPTY) to (side == "w")
        }

        private fun squareAt(name: String): Int = ('8' - name[1]) * 8 + (name[0] - 'a')

        private fun attacked(board: String, square: Int, byWhite: Boolean): Boolean = board.indices.any {
            board[it] != EMPTY && board[it].isUpperCase() == byWhite && attacks(board, it, square)
        }

        private fun attacks(board: String, from: Int, to: Int): Boolean {
            val across = to % 8 - from % 8
            val down = to / 8 - from / 8
            val a = kotlin.math.abs(across)
            val d = kotlin.math.abs(down)
            if (a + d == 0) return false
            val straight = a == 0 || d == 0
            val slanted = a == d
            return when (val piece = board[from].uppercaseChar()) {
                'P' -> a == 1 && down == if (board[from].isUpperCase()) -1 else 1
                'N' -> a * d == 2
                'K' -> a <= 1 && d <= 1
                else -> {
                    if (!(straight && piece != 'B') && !(slanted && piece != 'R')) return false
                    val step = across.compareTo(0) + 8 * down.compareTo(0)
                    generateSequence(from + step) { it + step }.takeWhile { it != to }.all { board[it] == EMPTY }
                }
            }
        }
    }
}

// The site's own rules (its script, read 2026-12-27): a line `!chess` starts a board; `>No.<number>` and a move, on that
// line or the next, plays on the board of the post named. A post holding two of them says nothing.
private const val CHESS_START = "!chess"
private val chessParentRegex = Regex("""^>[ \t　]*No\.[ \t　]*([0-9]{1,18})(?:[ \t　]+(.+))?$""", RegexOption.IGNORE_CASE)
private val chessMoveRegex = Regex("""^(?:[a-h](?:x[a-h])?[1-8](?:=[QRBN])?|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[O0]-[O0](?:-[O0])?)[+#]?$""")

/** The board of each post that starts one or makes a legal move, by its number; empty unless the first post allows chess. */
internal fun aimogeChessBoards(posts: List<AimogePostDto>): Map<Long, AimogeChessPosition> {
    if (posts.none { it.seq == 0L && it.chessEnabled && !it.isRemoved() }) return emptyMap()
    val boards = HashMap<Long, AimogeChessPosition>()
    posts.filterNot { it.isRemoved() }.sortedBy { it.seq }.forEach { post ->
        val lines = post.body.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val said = ArrayList<Pair<Long?, String>>()
        var i = 0
        while (i < lines.size) {
            val parent = chessParentRegex.matchEntire(lines[i])
            if (lines[i] == CHESS_START) said += null to ""
            else if (parent != null) {
                val sameLine = parent.groupValues[2].trim()
                val move = sameLine.ifEmpty { lines.getOrNull(i + 1).orEmpty() }
                if (chessMoveRegex.matches(move)) {
                    said += parent.groupValues[1].toLong() to move
                    if (sameLine.isEmpty()) i++
                }
            }
            i++
        }
        val (parent, move) = said.singleOrNull() ?: return@forEach
        val board = if (parent == null) AimogeChessPosition.START else boards[parent]?.play(move)
        if (board != null) boards[post.number()] = board
    }
    return boards
}
