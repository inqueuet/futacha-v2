package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.toConfirmationValue
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.network.boardAddressKey
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.site.storeCanonicalThreadOf

/**
 * What an AI command deletes, read once, in every mode.
 *
 * Each mode used to read a delete in its own way. The confirmation showed the values the command carried, while the
 * run filled in what was missing or could not be found from the screen. A thread URL was not read at all (the thread
 * on screen was deleted instead). A board name that matched nothing dropped the board, so another board's thread with
 * the same number was taken. A title was narrowed by the shown thread's number. So the person confirmed one thread and
 * another was deleted.
 *
 * This part decides the target before the confirmation, and the run deletes only that target:
 * - Every value the command names is read: a thread URL, every thread number key, a board, a title. All of them must
 *   agree and must each be found. A value that is unknown, or that disagrees with another, refuses the delete. It is
 *   never dropped.
 * - The thread on screen is used only when the command names no thread at all (no URL, number or title). A board named
 *   with it must be the board on screen.
 * - A board is matched by its id, name or address exactly, never by a part of its name. Two boards with the same name
 *   refuse.
 * - More than one matching row refuses. The confirmation shows the row found ([AiDeleteFound.lines]), and the run
 *   after OK resolves again and deletes only when it finds the same [AiDeleteKey] ([confirmedAiDelete]).
 */
internal data class AiDeleteRow(
    /** The ids the row's board may be stored under (an app board id, a shared board key). */
    val boardIds: Set<String>,
    /** The row's board address, when it has one. */
    val boardUrl: String?,
    val boardName: String,
    val threadNo: String,
    val title: String
)

/** A board a delete may name, with every id a row of it may be stored under. */
internal data class AiDeleteBoard(val ids: Set<String>, val name: String, val url: String)

/** The thread on screen, when there is one, with its board's address. */
internal data class AiShownThread(val boardIds: Set<String>, val boardUrl: String, val threadNo: String)

/** The kept copies a delete may name, each with the address written in it where it was read ([withAddressesFor]). */
internal class AddressedSaves(val saves: List<SavedThread>, private val addresses: Map<SavedThread, String>) {
    fun rowOf(save: SavedThread) = AiDeleteRow(setOf(save.boardId), addresses[save], save.boardName, save.threadId, save.title)
}

/**
 * The kept copies with their own addresses, for those [command] (or [shown]) can name: a copy's index row has only its
 * board's id, which is given out again after the board is deleted, so a copy of may's was found and deleted as img's. A
 * copy whose address cannot be read is matched by its id, and the confirmation then shows no address.
 */
internal suspend fun SavedThreadRepository.withAddressesFor(command: FutachaAiCommand, shown: AiShownThread?): AddressedSaves {
    val saves = getAllThreads()
    val words = command.parameters.values.map { it.trim() }.filter { it.isNotEmpty() }
    val nameable = saves.filter { save ->
        save.threadId == shown?.threadNo || words.any { it.contains(save.threadId) || save.title.contains(it, ignoreCase = true) }
    }
    return AddressedSaves(saves, nameable.mapNotNull { save ->
        loadThreadMetadata(save.threadId, save.boardId).getOrNull()?.boardUrl?.takeIf { it.isNotBlank() }?.let { save to it }
    }.toMap())
}

/** Which row a confirmation was about: compared again when the person says OK. Kept only in memory, never stored. */
internal data class AiDeleteKey(val boardIds: Set<String>, val boardUrlKey: String?, val threadNo: String) {
    fun sameAs(other: AiDeleteKey): Boolean =
        threadNo == other.threadNo &&
            if (boardUrlKey != null && other.boardUrlKey != null) boardUrlKey == other.boardUrlKey
            else boardIds.any { id -> other.boardIds.any { it.equals(id, ignoreCase = true) } }

    /** The text a confirmation request carries ([com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest.target]). */
    fun encode(): String = (listOf(KEY_MARK, threadNo, boardUrlKey.orEmpty()) + boardIds.sorted()).joinToString("\n")

    companion object {
        private const val KEY_MARK = "ai-delete-key"

        /** The key [encode] wrote; null for any other text, which then matches no row. */
        fun decode(text: String?): AiDeleteKey? {
            val parts = text?.split('\n') ?: return null
            if (parts.size < 3 || parts[0] != KEY_MARK || parts[1].isEmpty() && parts.size == 3) return null
            return AiDeleteKey(boardIds = parts.drop(3).toSet(), boardUrlKey = parts[2].ifEmpty { null }, threadNo = parts[1])
        }
    }
}

internal sealed interface AiDeletePick<out T> {
    data class Found<T>(val row: T, val found: AiDeleteFound) : AiDeletePick<T>
    data class Refused(val message: String) : AiDeletePick<Nothing>
}

/** The row a delete found, as the confirmation shows it. */
internal data class AiDeleteFound(val key: AiDeleteKey, val row: AiDeleteRow) {
    /** The lines of the confirmation: the board (and its address), the thread number and its title. */
    fun lines(): List<String> = listOfNotNull(
        "板: ${row.boardName.ifBlank { row.boardIds.firstOrNull().orEmpty() }.toConfirmationValueOrNone()}",
        row.boardUrl?.takeIf { it.isNotBlank() }?.let { "板URL: ${it.toConfirmationValueOrNone()}" },
        row.threadNo.takeIf { it.isNotEmpty() }?.let { "スレ: ${it.toConfirmationValueOrNone()}" },
        row.threadNo.takeIf { it.isNotEmpty() }?.let { "タイトル: ${row.title.ifBlank { "(無題)" }.toConfirmationValueOrNone()}" }
    )
}

private fun String.toConfirmationValueOrNone(): String = toConfirmationValue()

internal const val AI_DELETE_TARGET_CHANGED_MESSAGE = "確認した後に対象が変わりました。もう一度指定してください"

/**
 * The one row of [rows] that [command] names (see the file's note). [missing] and [ambiguous] are the mode's words for
 * "none" and "more than one".
 */
internal fun <T> pickAiDeleteTarget(
    command: FutachaAiCommand,
    rows: List<T>,
    rowOf: (T) -> AiDeleteRow,
    boards: List<AiDeleteBoard>,
    shown: AiShownThread?,
    missing: String,
    ambiguous: String
): AiDeletePick<T> {
    val named = when (val read = readAiNamedThread(command)) {
        is AiNamedThreadRead.Refused -> return AiDeletePick.Refused(read.message)
        is AiNamedThreadRead.Named -> read
    }
    // The board: from the URL, from a board key, or (when no thread is named) the board on screen. They must agree.
    val namedBoard = when (val board = named.board?.let { pickAiBoardExactly(it, boards) }) {
        null -> null
        is AiBoardPick.Refused -> return AiDeletePick.Refused(board.message)
        is AiBoardPick.Found -> board.board
    }
    val urlBoard: AiBoardFilter? = named.urlBoardUrl?.let { urlBoardUrl ->
        val registered = boards.filter { siteCanonicalBoardUrlOf(it.url) == urlBoardUrl || aiBoardUrlKey(it.url) == urlBoardUrl }
        when {
            registered.size > 1 -> return AiDeletePick.Refused(AI_DELETE_SAME_BOARD_MESSAGE)
            registered.size == 1 -> AiBoardFilter(registered.single().ids, urlBoardUrl)
            namedBoard != null -> return AiDeletePick.Refused(AI_THREAD_BOARD_MISMATCH_MESSAGE)
            else -> AiBoardFilter(emptySet(), urlBoardUrl)
        }
    }
    if (urlBoard != null && namedBoard != null && urlBoard.ids.none { id -> namedBoard.ids.any { it.equals(id, ignoreCase = true) } }) {
        return AiDeletePick.Refused(AI_THREAD_BOARD_MISMATCH_MESSAGE)
    }
    val namesAThread = named.threadNo != null || named.title != null
    val threadNo: String?
    val boardFilter: AiBoardFilter?
    if (namesAThread) {
        threadNo = named.threadNo
        boardFilter = urlBoard ?: namedBoard?.let { AiBoardFilter(it.ids, it.url) }
    } else {
        val onScreen = shown ?: return AiDeletePick.Refused(missing)
        if (namedBoard != null && onScreen.boardIds.none { id -> namedBoard.ids.any { it.equals(id, ignoreCase = true) } }) {
            return AiDeletePick.Refused(missing)
        }
        threadNo = onScreen.threadNo
        boardFilter = AiBoardFilter(onScreen.boardIds, onScreen.boardUrl.ifBlank { null })
    }
    val described = rows.map { it to rowOf(it) }
    val byThreadAndBoard = described.filter { (_, row) ->
        (threadNo == null || row.threadNo == threadNo) && (boardFilter == null || boardFilter.holds(row))
    }
    val byTitle = when (val title = named.title) {
        null -> byThreadAndBoard
        else -> byThreadAndBoard.filter { (_, row) -> row.title.equals(title, ignoreCase = true) }
            .ifEmpty { byThreadAndBoard.filter { (_, row) -> row.title.contains(title, ignoreCase = true) } }
    }
    return when (byTitle.size) {
        0 -> AiDeletePick.Refused(missing)
        1 -> {
            val (item, row) = byTitle.single()
            AiDeletePick.Found(item, AiDeleteFound(row.key(), row))
        }
        else -> AiDeletePick.Refused(ambiguous)
    }
}

/**
 * The run after OK: [pick] is the same command resolved again now. It deletes only when that finds the row the
 * confirmation showed ([confirmed]); a screen that moved on, or rows that changed, refuse it.
 */
internal fun <T> confirmedAiDelete(pick: AiDeletePick<T>, confirmed: com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest): AiDeletePick<T> {
    if (pick !is AiDeletePick.Found) return pick
    val key = AiDeleteKey.decode(confirmed.target) ?: return AiDeletePick.Refused(AI_DELETE_TARGET_CHANGED_MESSAGE)
    return if (pick.found.key.sameAs(key)) pick else AiDeletePick.Refused(AI_DELETE_TARGET_CHANGED_MESSAGE)
}

private fun AiDeleteRow.key() = AiDeleteKey(
    boardIds = boardIds.filter { it.isNotBlank() }.toSet(),
    boardUrlKey = boardUrl?.takeIf { it.isNotBlank() }?.let(::boardAddressKey),
    threadNo = threadNo
)

/** The board asked for. Its address decides where the row has one too (as [com.valoser.futacha.shared.network.BoardsOfRows]), else the ids. */
private data class AiBoardFilter(val ids: Set<String>, val boardUrl: String?) {
    private val address = boardUrl?.let(::boardAddressKey)

    fun holds(row: AiDeleteRow): Boolean {
        val rowAddress = row.boardUrl?.takeIf { it.isNotBlank() }?.let(::boardAddressKey)
        if (address != null && rowAddress != null) return rowAddress == address
        return row.boardIds.any { id -> ids.any { it.equals(id, ignoreCase = true) } }
    }
}

internal const val AI_DELETE_SAME_BOARD_MESSAGE = "同じ名前やURLの板が複数あります。板のURLで指定してください"
internal const val AI_DELETE_BOARD_NOT_FOUND_MESSAGE = "指定された板が見つかりません"
internal const val AI_DELETE_THREAD_CONFLICT_MESSAGE = "指定されたスレ番号が食い違っています"
internal const val AI_DELETE_URL_WITHOUT_THREAD_MESSAGE = "スレのURLからスレ番号を読めません"

internal sealed interface AiBoardPick {
    data class Found(val board: AiDeleteBoard) : AiBoardPick
    data class Refused(val message: String) : AiBoardPick
}

/**
 * The board [selector] names, exactly (id, name or address); for a delete, never a part of a name, and two boards that
 * both match refuse.
 */
internal fun pickAiBoardExactly(selector: String, boards: List<AiDeleteBoard>): AiBoardPick {
    val requested = selector.trim()
    val urlKey = aiBoardUrlKey(requested)
    val canonical = siteCanonicalBoardUrlOf(requested)
    val matches = boards.filter { board ->
        board.ids.any { it.equals(requested, ignoreCase = true) } ||
            board.name.equals(requested, ignoreCase = true) ||
            (urlKey.contains("/") && aiBoardUrlKey(board.url) == urlKey) ||
            (canonical != null && siteCanonicalBoardUrlOf(board.url) == canonical)
    }
    return when (matches.size) {
        0 -> AiBoardPick.Refused(AI_DELETE_BOARD_NOT_FOUND_MESSAGE)
        1 -> AiBoardPick.Found(matches.single())
        else -> AiBoardPick.Refused(AI_DELETE_SAME_BOARD_MESSAGE)
    }
}

/**
 * The board a board delete names ([selector], exactly), or the board on screen when it names none ([shown]). The found
 * row has no thread number; its key is compared after OK like a thread's.
 */
internal fun pickAiBoardToDelete(selector: String?, boards: List<AiDeleteBoard>, shown: AiDeleteBoard?): AiDeletePick<AiDeleteBoard> {
    val board = if (selector.isNullOrBlank()) {
        shown ?: return AiDeletePick.Refused("削除する板を特定できませんでした")
    } else when (val picked = pickAiBoardExactly(selector, boards)) {
        is AiBoardPick.Refused -> return AiDeletePick.Refused(picked.message)
        is AiBoardPick.Found -> picked.board
    }
    val row = AiDeleteRow(board.ids, board.url, board.name, threadNo = "", title = "")
    return AiDeletePick.Found(board, AiDeleteFound(row.key(), row))
}

private sealed interface AiNamedThreadRead {
    data class Named(val threadNo: String?, val urlBoardUrl: String?, val board: String?, val title: String?) : AiNamedThreadRead
    data class Refused(val message: String) : AiNamedThreadRead
}

/** The keys a thread number may come under; every one is read, and they must agree. */
private val AI_DELETE_THREAD_KEYS = listOf(
    "thread", "threadId", "thread_id", "threadNo", "thread_no", "postId", "post_id", "no", "res"
)
private val AI_DELETE_URL_KEYS = listOf("url", "threadUrl", "thread_url", "link")
private val AI_DELETE_BOARD_KEYS = listOf("board", "boardId", "board_id", "boardName", "board_name", "boardUrl", "board_url")
// A search word ("query", "q", "text") names a title too: read as nothing, it would fall back to the thread on screen.
private val AI_DELETE_TITLE_KEYS = listOf("title", "subject", "topic", "query", "q", "text")

private fun readAiNamedThread(command: FutachaAiCommand): AiNamedThreadRead {
    fun all(keys: List<String>): List<String> =
        keys.mapNotNull { key -> command.parameter(key) }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val numbers = all(AI_DELETE_THREAD_KEYS)
    val urls = all(AI_DELETE_URL_KEYS)
    val boardsNamed = all(AI_DELETE_BOARD_KEYS)
    val titles = all(AI_DELETE_TITLE_KEYS)
    if (numbers.size > 1 || urls.size > 1) return AiNamedThreadRead.Refused(AI_DELETE_THREAD_CONFLICT_MESSAGE)
    if (boardsNamed.size > 1) return AiNamedThreadRead.Refused(AI_THREAD_BOARD_MISMATCH_MESSAGE)
    if (titles.size > 1) return AiNamedThreadRead.Refused("指定されたタイトルが食い違っています")
    val url = urls.singleOrNull()
    var urlThreadNo: String? = null
    var urlBoardUrl: String? = null
    if (url != null) {
        // The shared reader of a thread address (a Futaba or あいもげ thread); one it cannot read refuses the delete
        // rather than being read as naming nothing.
        val canonical = storeCanonicalThreadOf(url) ?: return AiNamedThreadRead.Refused(AI_DELETE_URL_WITHOUT_THREAD_MESSAGE)
        urlThreadNo = canonical.threadId
        urlBoardUrl = canonical.canonicalBoardUrl
    }
    val number = numbers.singleOrNull()
    if (number != null && urlThreadNo != null && number != urlThreadNo) {
        return AiNamedThreadRead.Refused(AI_DELETE_THREAD_CONFLICT_MESSAGE)
    }
    return AiNamedThreadRead.Named(
        threadNo = number ?: urlThreadNo,
        urlBoardUrl = urlBoardUrl,
        board = boardsNamed.singleOrNull(),
        title = titles.singleOrNull()
    )
}
