package com.valoser.futacha.shared.watch

import kotlinx.serialization.Serializable

/**
 * What the phone watches, shown on the watch under two headings: the threads ふたちゃ's watch words found in the
 * catalogs ([watchWordMatches]) and the patrol's results ([patrol], kept for all modes). Sent inside the snapshot, so
 * it arrives in the snapshot's order and is kept by the watch with it.
 *
 * Size: at most [WATCH_LIST_MAX_ITEMS] items a heading and [WATCH_LIST_MAX_BYTES] in all. The texts shown are cut to
 * [WATCH_LIST_TEXT_MAX_CHARS] (only shown, the phone keeps them whole); an address longer than
 * [WATCH_LIST_ADDRESS_MAX_CHARS] is never cut, its item is left out and counted in the total.
 */
@Serializable
data class WatchList(
    val watchWordMatches: List<WatchListItem>,
    val patrol: List<WatchListItem>,
    /** How many there are on the phone, the ones not sent included (the watch says how many are left out). */
    val watchWordMatchTotal: Int,
    val patrolTotal: Int,
    /**
     * True while the app lock is set: no item is sent, only the totals (as the phone's notifications show only a count).
     * The watch says the list is hidden while the phone is locked.
     */
    val titlesHidden: Boolean,
    /** The answers to the watch's latest deletes, newest last, at most [WATCH_LIST_MAX_ANSWERS]. */
    val removeAnswers: List<WatchListRemoveAnswer> = emptyList(),
)

@Serializable
enum class WatchListKind { WatchWordMatch, Patrol }

@Serializable
data class WatchListItem(
    /** The thread's address as the phone keeps it: what a delete names. Never cut. */
    val key: String,
    val boardId: String,
    val boardUrl: String,
    val threadId: String,
    val title: String,
    val boardName: String,
    /** The word that found it. */
    val word: String,
    val foundAtMillis: Long,
    /** False when the thread was found gone (落ち): sent by a phone app of 15.0 or older only, a newer one leaves it out. */
    val alive: Boolean,
)

/** The phone's answer to a delete the watch asked for ([WatchCommand.commandId]). */
@Serializable
data class WatchListRemoveAnswer(val commandId: String, val removed: Boolean)

const val WATCH_LIST_MAX_ITEMS = 20
const val WATCH_LIST_TEXT_MAX_CHARS = 80
const val WATCH_LIST_ADDRESS_MAX_CHARS = 256
const val WATCH_LIST_MAX_ANSWERS = 16

/**
 * The most a list takes in the snapshot's JSON, in UTF-8 bytes. The phone's builder encodes the list and leaves out items
 * from the end of each heading until it fits (each left-out item still counted in the totals), so the snapshot's own
 * trimming (previews, threads, boards) never has to touch the list.
 */
const val WATCH_LIST_MAX_BYTES = 24 * 1024

/**
 * The list's shape as the phone's builder makes it, checked again where it is read: at most [WATCH_LIST_MAX_ITEMS] items a
 * heading and no more than its total, each address once in a heading (a row is keyed by it) and never blank or longer than
 * [WATCH_LIST_ADDRESS_MAX_CHARS], the shown texts no longer than [WATCH_LIST_TEXT_MAX_CHARS], no item while the titles are
 * hidden, and at most [WATCH_LIST_MAX_ANSWERS] answers. Before, the watch took a negative total or the same address twice
 * (two rows with one key). A snapshot without a list (an older phone) has nothing to check.
 */
fun WatchList.hasValidShape(): Boolean {
    fun address(value: String) = value.isNotBlank() && value.length <= WATCH_LIST_ADDRESS_MAX_CHARS
    fun shown(value: String) = value.length <= WATCH_LIST_TEXT_MAX_CHARS
    fun heading(items: List<WatchListItem>, total: Int): Boolean =
        items.size <= WATCH_LIST_MAX_ITEMS && total >= items.size &&
            items.mapTo(HashSet()) { it.key }.size == items.size &&
            items.all { item ->
                address(item.key) && address(item.boardId) && address(item.boardUrl) && address(item.threadId) &&
                    shown(item.title) && shown(item.boardName) && shown(item.word)
            }
    return heading(watchWordMatches, watchWordMatchTotal) && heading(patrol, patrolTotal) &&
        (!titlesHidden || (watchWordMatches.isEmpty() && patrol.isEmpty())) &&
        removeAnswers.size <= WATCH_LIST_MAX_ANSWERS
}
