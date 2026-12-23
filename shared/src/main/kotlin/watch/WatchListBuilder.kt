package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicWatchMatch
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.shared.SharedKeys
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.network.registeredBoardOf
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.util.cutText
import kotlinx.coroutines.flow.update

/**
 * The list the watch shows ([WatchList]), made from what the phone keeps: ふたちゃ's watch-word matches and the patrol's
 * results ([ClassicWatchResult]s, newest first). Only the threads not known to have fallen are listed and counted (asked for
 * by the people using it): a thread found gone leaves the list, and comes back if a catalog shows it again. [boards] is ふたちゃ's board list: an item opens on its board there
 * (by its id), or by the board's address when it is not registered.
 *
 * While [titlesHidden] (the app lock is set) no item leaves the phone, only how many there are (a list without its titles
 * could not tell the person what a delete would remove). An
 * item whose addresses are longer than [WATCH_LIST_ADDRESS_MAX_CHARS] is left out (an address is never cut) and counted
 * in the total; so are the items past [WATCH_LIST_MAX_ITEMS] and those left out to keep the list within
 * [WATCH_LIST_MAX_BYTES] ([encode] gives the list's JSON as the snapshot carries it).
 */
fun buildWatchList(
    watchWordMatches: List<ClassicWatchResult>,
    patrol: List<ClassicWatchResult>,
    boards: List<BoardSummary>,
    titlesHidden: Boolean,
    removeAnswers: List<WatchListRemoveAnswer>,
    encode: (WatchList) -> String,
): WatchList {
    val liveMatches = watchWordMatches.filter { it.active }
    val livePatrol = patrol.filter { it.active }
    fun items(results: List<ClassicWatchResult>, kind: WatchListKind): List<WatchListItem> = if (titlesHidden) emptyList() else results.asSequence()
        .mapNotNull { watchListItemOf(it, kind, boards) }
        .take(WATCH_LIST_MAX_ITEMS)
        .toList()
    var words = items(liveMatches, WatchListKind.WatchWordMatch)
    var found = items(livePatrol, WatchListKind.Patrol)
    fun list() = WatchList(
        watchWordMatches = words,
        patrol = found,
        watchWordMatchTotal = liveMatches.size,
        patrolTotal = livePatrol.size,
        titlesHidden = titlesHidden,
        removeAnswers = removeAnswers.takeLast(WATCH_LIST_MAX_ANSWERS),
    )
    // The longer heading gives up its last item first, so neither empties while the other is long.
    while ((words.isNotEmpty() || found.isNotEmpty()) && encode(list()).encodeToByteArray().size > WATCH_LIST_MAX_BYTES) {
        if (words.size >= found.size) words = words.dropLast(1) else found = found.dropLast(1)
    }
    return list()
}

/**
 * How long the snapshot's inputs settle before a send: none when the watch list is hidden (the app lock was set, so the
 * list without its titles replaces the one with them at once), else [settledMillis].
 */
fun watchSnapshotSettleMillis(listHidden: Boolean, settledMillis: Long): Long = if (listHidden) 0L else settledMillis

private fun watchListItemOf(
    result: ClassicWatchResult,
    kind: WatchListKind,
    boards: List<BoardSummary>,
): WatchListItem? {
    val history = result.history
    val board = when (kind) {
        // A watch-word match keeps ふたちゃ's board id ([watchWordMatchOf]); a patrol result the compatibility key. The
        // thread's own address decides: an id is given out again after its board is deleted.
        WatchListKind.WatchWordMatch -> registeredBoardOf(history.boardKey, "", history.canonicalUrl, boards)
        WatchListKind.Patrol -> boards.firstOrNull { SharedKeys.board(it).compatBoardKey == history.boardKey }
    }
    // Not registered (a board taken off since): the board the shared reader gives for the thread's address, for an あいもげ
    // thread too and whether あいもげ is on now. Cutting before "res/" lost an あいもげ thread (thread/UUID) and cut a slug
    // ending in "res" short.
    val boardUrl = board?.url ?: com.valoser.futacha.shared.site.threadBoardUrlOf(history.canonicalUrl) ?: return null
    val boardId = board?.id ?: boardUrl
    val addresses = listOf(history.canonicalUrl, boardUrl, boardId, history.threadNo)
    if (addresses.any { it.isBlank() || it.length > WATCH_LIST_ADDRESS_MAX_CHARS }) return null
    return WatchListItem(
        key = history.canonicalUrl,
        boardId = boardId,
        boardUrl = boardUrl,
        threadId = history.threadNo,
        title = history.title.cutText(WATCH_LIST_TEXT_MAX_CHARS),
        boardName = (board?.name ?: history.boardName).cutText(WATCH_LIST_TEXT_MAX_CHARS),
        word = result.keyword.cutText(WATCH_LIST_TEXT_MAX_CHARS),
        foundAtMillis = result.insertedAtEpochMillis,
        alive = result.active,
    )
}

/**
 * A watch-word match of ふたちゃ's catalog check as the watch-word list keeps it: under the thread's canonical address
 * (as the patrol keeps its results, so a delete names the same address) with ふたちゃ's board id as its board key.
 * Null for a thread whose address cannot be made.
 *
 * It carries no word (the catalog check keeps only which thread matched), so it differs from the patrol's results:
 * the watch shows no word under it, and a thread deleted from the list stays out until its deletion's 7 days pass,
 * whichever word finds it again (the patrol brings a deleted thread back for a word it was not deleted with). Pinned by
 * `WatchListBuilderTest.aDeletedWatchWordMatchStaysOutForItsSevenDaysWhicheverWordFindsItAgain`.
 */
fun watchWordMatchOf(match: CatalogWatchAlertMatch): ClassicWatchMatch? {
    val threadUrl = runCatching { BoardUrlResolver.resolveThreadUrl(match.boardUrl, match.threadId) }.getOrNull() ?: return null
    val canonical = SharedKeys.canonicalThreadUrlOf(threadUrl) ?: threadUrl
    return ClassicWatchMatch(
        history = ClassicHistoryEntry(
            canonicalUrl = canonical,
            originalUrl = threadUrl,
            boardKey = match.boardId.ifBlank { match.boardUrl },
            boardName = match.boardName,
            threadNo = match.threadId,
            title = match.title,
            thumbnailUrl = match.titleImageUrl.ifBlank { null },
            replyCount = match.replyCount,
            contentUpdatedAtEpochMillis = match.detectedAtEpochMillis,
        ),
        isNew = true,
        // The catalog check keeps no word (see above).
        words = emptyList(),
    )
}

/**
 * Carries out the watch's deletes from its list and keeps their answers for the next snapshots ([answers], at most
 * [WATCH_LIST_MAX_ANSWERS], newest last). A delete hides the item the same way the phone's own screens delete it (a
 * dated record, so a later check does not list it again): the patrol's screens of every mode then show it gone too.
 *
 * Repeats: the phone drops a command whose id it handled already, so one delete is answered once. A failed delete is
 * answered "not removed" and the item stays; a cancelled one (the phone stopped serving the watch) is not answered: the
 * watch says no answer came, and the list it gets next shows whether the item is there.
 */
class WatchListRemovals(
    /** Deletes the result of the address found at the time given; false when a newer result of it stays shown. */
    private val removeWatchWordMatch: suspend (key: String, foundAtMillis: Long) -> Boolean,
    private val removePatrolResult: suspend (key: String, foundAtMillis: Long) -> Boolean,
) {
    private val kept = kotlinx.coroutines.flow.MutableStateFlow<List<WatchListRemoveAnswer>>(emptyList())

    val answers: kotlinx.coroutines.flow.StateFlow<List<WatchListRemoveAnswer>> = kept

    /**
     * Deletes the item and keeps the answer in [answers], which goes to the watch in the next snapshot: the answer to
     * the person is sent from here, so nothing is returned for a caller to read or to drop. A cancellation keeps no
     * answer (the watch then says no answer came).
     */
    suspend fun remove(command: ReceivedWatchCommand.RemoveFromWatchList) {
        val removed = try {
            when (command.kind) {
                WatchListKind.WatchWordMatch -> removeWatchWordMatch(command.key, command.foundAtMillis)
                WatchListKind.Patrol -> removePatrolResult(command.key, command.foundAtMillis)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any storage failure: answered "not removed"
            com.valoser.futacha.shared.util.Logger.w("WatchListRemovals", "A delete from the watch failed: ${error::class.simpleName}")
            false
        }
        val answer = WatchListRemoveAnswer(command.commandId, removed)
        kept.update { (it + answer).takeLast(WATCH_LIST_MAX_ANSWERS) }
    }
}
