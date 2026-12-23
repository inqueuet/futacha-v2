package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.watchBoardNameOf
import com.valoser.futacha.shared.watch.keepCountsOfAbsentThreads
import com.valoser.futacha.shared.watch.watchUnreadTotal
import com.valoser.futacha.shared.watch.WatchThreadSummary
import kotlinx.serialization.Serializable

/**
 * The watch's own count of new replies per thread. The phone counts from its last sent snapshot (it moves on
 * after the watch's ACK), so the snapshot the watch asks for when it opens said 0 before anything was read.
 * The watch keeps the reply count it last caught up at, and shows the replies after it until the thread is
 * opened on the watch, or on the phone (its last-visited time moves on).
 */
@Serializable
internal data class WatchNewReplyBaseline(val replyCount: Int, val lastVisitedEpochMillis: Long)

/**
 * One thread, one key: its board in one spelling, as the phone compares it (WatchThreadKey). The phone names a thread by
 * its board's address while the board is listed and by the row's own otherwise, so a key of the raw address lost the
 * count kept when the board was added, removed or edited, and unread replies became read.
 */
internal fun watchNewReplyKey(boardUrl: String, threadId: String) = "${watchBoardNameOf(boardUrl)}\n$threadId"

/** Kept counts under keys of an earlier version (the raw address); of two that name one thread the most read stands. */
internal fun withWatchNewReplyKeys(stored: Map<String, WatchNewReplyBaseline>): Map<String, WatchNewReplyBaseline> {
    val result = LinkedHashMap<String, WatchNewReplyBaseline>()
    stored.forEach { (key, kept) ->
        val one = watchNewReplyKey(key.substringBeforeLast('\n'), key.substringAfterLast('\n', ""))
        val other = result[one]
        result[one] = if (other == null) kept else WatchNewReplyBaseline(
            maxOf(kept.replyCount, other.replyCount), maxOf(kept.lastVisitedEpochMillis, other.lastVisitedEpochMillis)
        )
    }
    return result
}

internal fun WatchThreadSummary.newReplyKey() = watchNewReplyKey(boardUrl, threadId)

internal data class WatchNewReplyResult(
    val snapshot: WatchSnapshot,
    val baselines: Map<String, WatchNewReplyBaseline>
)

internal fun applyWatchNewReplyBaselines(
    snapshot: WatchSnapshot,
    baselines: Map<String, WatchNewReplyBaseline>
): WatchNewReplyResult {
    val next = mutableMapOf<String, WatchNewReplyBaseline>()
    val threads = snapshot.threads.map { thread ->
        val key = thread.newReplyKey()
        val previous = baselines[key]
        val base = watchReadBase(thread, previous)
        next[key] = WatchNewReplyBaseline(base, maxOf(thread.lastVisitedEpochMillis, previous?.lastVisitedEpochMillis ?: 0L))
        thread.copy(newReplyCount = (thread.replyCount - base).coerceAtLeast(0))
    }
    return WatchNewReplyResult(
        snapshot.copy(threads = threads, unreadTotal = watchUnreadTotal(threads)),
        // A thread this snapshot left out keeps its baseline, so its replies are still new when it comes back.
        keepCountsOfAbsentThreads(baselines, next)
    )
}

/**
 * How many of [thread]'s replies count as read on the watch, given what the watch kept before ([previous]: what it read
 * or caught up at). The one place this is decided.
 *
 * - First seen: the phone's count, as before.
 * - A phone that tells what it read ([WatchThreadSummary.phoneReadCount]): the larger of the two read counts, held at the
 *   replies there are. A reply the watch only received is not read (the phone's previous count is the larger of the
 *   watch's acknowledgement and its own read count, and taking it cleared unread replies); the phone's read count lower
 *   than the watch's never makes replies read on the watch new again; and the phone's read counts without its visit time
 *   moving on (a clock set back). A count gone down (replies removed) leaves what is left read.
 * - An older phone (no read count): as before, the phone's count when its visit time moved on or the count went down.
 */
internal fun watchReadBase(thread: WatchThreadSummary, previous: WatchNewReplyBaseline?): Int {
    val phoneBase = (thread.replyCount - thread.newReplyCount).coerceAtLeast(0)
    val readOnPhone = thread.phoneReadCount
    return when {
        previous == null -> phoneBase
        readOnPhone != null -> maxOf(previous.replyCount, readOnPhone).coerceIn(0, thread.replyCount.coerceAtLeast(0))
        thread.lastVisitedEpochMillis > previous.lastVisitedEpochMillis -> phoneBase
        thread.replyCount < previous.replyCount -> phoneBase
        else -> previous.replyCount
    }
}

/**
 * The thread was opened on the watch with [shownReplyCount] replies on the screen: those are read, and no more. A
 * snapshot that came after the tap and before this mark keeps its newer replies new (2026-12-15: they were marked read
 * unseen). A count gone down since (the thread lost replies) marks what is left read. A count lower than what was
 * already read never makes replies new again.
 */
internal fun markWatchThreadRead(
    snapshot: WatchSnapshot,
    baselines: Map<String, WatchNewReplyBaseline>,
    key: String,
    shownReplyCount: Int
): WatchNewReplyResult {
    val thread = snapshot.threads.firstOrNull { it.newReplyKey() == key } ?: return WatchNewReplyResult(snapshot, baselines)
    val readBefore = (thread.replyCount - thread.newReplyCount).coerceAtLeast(0)
    val read = maxOf(minOf(shownReplyCount.coerceAtLeast(0), thread.replyCount), readBefore)
    val updated = baselines + (key to WatchNewReplyBaseline(read, baselines[key]?.lastVisitedEpochMillis ?: thread.lastVisitedEpochMillis))
    return applyWatchNewReplyBaselines(snapshot, updated)
}
