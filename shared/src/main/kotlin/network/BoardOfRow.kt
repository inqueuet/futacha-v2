package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.url.Url
import java.util.concurrent.ConcurrentHashMap

/**
 * Which registered board a stored row (a history row, a save, a watch result, an MHT) belongs to. Every reader asks here:
 * the screens of every mode, the history refresh, the watch and the AI commands.
 *
 * A row with an address belongs to the board of that address and to no other: an id is given out again after its board is
 * deleted (it comes from the address's path, "b" for img and may alike), and boards of two servers share a name, so a
 * match by either opened another board's thread, where a reply or a del then went, or asked the wrong board whether the
 * thread was alive. An inqueuet copy's address names the board it copies ([boardAddressKey]). Only a row that has no
 * address at all is found by its id, or by a name one board alone has.
 *
 * Made once for a list of boards and asked for many rows, from any thread: a board directory is parsed once.
 */
internal class BoardsOfRows(boards: List<BoardSummary>) {
    private val byAddress: Map<String, List<BoardSummary>> = buildMap<String, MutableList<BoardSummary>> {
        boards.forEach { board -> boardAddressKey(board.url)?.let { getOrPut(it) { ArrayList(1) } += board } }
    }
    private val byId: Map<String, BoardSummary> = buildMap { boards.forEach { if (it.id.isNotBlank() && it.id !in this) put(it.id, it) } }
    private val byName: Map<String, BoardSummary> = boards.groupBy { it.name }.filterValues { it.size == 1 }.mapValues { it.value.single() }

    /** A board directory to its key, "" for one that names no board. */
    private val keys = ConcurrentHashMap<String, String>()

    fun of(entry: ThreadHistoryEntry): BoardSummary? = of(entry.boardId, entry.boardName, entry.boardUrl)

    fun of(boardId: String, boardName: String, boardUrl: String): BoardSummary? {
        if (boardUrl.isBlank()) return byId[boardId] ?: byName[boardName]
        // The rows' addresses are their threads': the part before the thread's number is one for the whole board.
        val directory = boardUrl.substringBeforeLast("/res/") + "/"
        val sameAddress = byAddress[keys.getOrPut(directory) { boardAddressKey(directory).orEmpty() }] ?: return null
        return sameAddress.firstOrNull { it.id == boardId } ?: sameAddress.first()
    }
}

/** [BoardsOfRows] for one row. A reader of many rows makes the class once. */
internal fun registeredBoardOf(boardId: String, boardName: String, boardUrl: String, boards: List<BoardSummary>): BoardSummary? =
    BoardsOfRows(boards).of(boardId, boardName, boardUrl)

/** Whether a stored row is of one board, decided as [BoardsOfRows] does: by the address, and by the id only for a row without one. */
internal class RowsOfBoard(private val boardId: String, boardUrl: String?) {
    constructor(board: BoardSummary) : this(board.id, board.url)

    private val address = boardUrl?.let(::boardAddressKey)
    private val path = address?.substringAfter('/', "")

    fun has(entry: ThreadHistoryEntry): Boolean =
        has(entry.boardId, entry.boardUrl) { entry.memo.boardKey { boardAddressKey(entry.boardUrl) } }

    fun has(rowBoardId: String, rowUrl: String): Boolean = has(rowBoardId, rowUrl) { boardAddressKey(rowUrl) }

    private inline fun has(rowBoardId: String, rowUrl: String, rowAddress: () -> String?): Boolean {
        if (address == null || rowUrl.isBlank()) return rowBoardId.isNotBlank() && rowBoardId == boardId
        // Parsed only when the address can be this board's (a list asks this for every row); an archive has another host.
        return rowUrl.contains(path.orEmpty(), ignoreCase = true) && rowAddress() == address
    }
}

/**
 * The board an address names, for comparing: thread URLs (`/b/res/1.htm`) and board pages (`/b/futaba.php`) reduce to the
 * board directory, http and https are alike, and an inqueuet copy (`may.inqueuet.com/b`) is the board it copies. Null for
 * an address that names none.
 */
internal fun boardAddressKey(url: String): String? {
    val trimmed = futabaAddressOfArchive(url.trim()).substringBefore('#').substringBefore('?')
    if (trimmed.isBlank()) return null
    val boardBase = runCatching { BoardUrlResolver.resolveBoardBaseUrl(trimmed) }.getOrNull() ?: return null
    return boardBase.lowercase().substringAfter("://").trimEnd('/').takeIf { it.isNotBlank() }
}

private const val INQUEUET_DOMAIN = ".inqueuet.com"

/** `https://may.inqueuet.com/b/res/1.htm` → `https://may.2chan.net/b/res/1.htm`; any other address as it is. */
internal fun futabaAddressOfArchive(url: String): String {
    if (!url.contains(INQUEUET_DOMAIN, ignoreCase = true)) return url
    return runCatching {
        val parsed = Url(url.trim())
        val server = parsed.host.lowercase().trim('.').takeIf { it.endsWith(INQUEUET_DOMAIN) }?.removeSuffix(INQUEUET_DOMAIN)
        if (server.isNullOrBlank() || '.' in server) url else "https://$server.2chan.net${parsed.encodedPath}"
    }.getOrDefault(url)
}
