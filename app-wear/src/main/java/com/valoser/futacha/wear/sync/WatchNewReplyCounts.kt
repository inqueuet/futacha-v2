package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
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

internal fun watchNewReplyKey(boardUrl: String, threadId: String) = "$boardUrl\n$threadId"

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
        val phoneBase = (thread.replyCount - thread.newReplyCount).coerceAtLeast(0)
        val previous = baselines[key]
        val base = when {
            previous == null -> phoneBase
            thread.lastVisitedEpochMillis > previous.lastVisitedEpochMillis -> phoneBase
            thread.replyCount < previous.replyCount -> phoneBase
            else -> previous.replyCount
        }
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
