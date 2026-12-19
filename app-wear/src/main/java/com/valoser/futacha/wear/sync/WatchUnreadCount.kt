package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchSnapshotFreshness
import com.valoser.futacha.shared.watch.classifyWatchSnapshotFreshness

/**
 * The new-reply count the tile ("新着 N") and the unread complication show (Phase 9, 9-3, decision D).
 *
 * It is the stored snapshot's [WatchSnapshot.unreadTotal]. [WatchSnapshotStore] rewrites that total with the
 * watch's own count ([applyWatchNewReplyBaselines]) before it keeps a snapshot, so it is not the phone's
 * number: replies read on the watch are no longer counted.
 */
internal fun watchUnreadCount(snapshot: WatchSnapshot): Int = snapshot.unreadTotal

/** What the unread complication shows: nothing without a snapshot; the count, marked when it is old. */
internal sealed interface WatchUnreadSummary {
    data object NoData : WatchUnreadSummary
    data class Count(val count: Int, val stale: Boolean) : WatchUnreadSummary
}

/** The count when the time could not be read in time: said possibly old, as its freshness is not known. */
internal fun watchUnreadSummaryOfUnknownFreshness(snapshot: WatchSnapshot?): WatchUnreadSummary =
    snapshot?.let { WatchUnreadSummary.Count(count = watchUnreadCount(it), stale = true) } ?: WatchUnreadSummary.NoData

internal fun watchUnreadSummary(snapshot: WatchSnapshot?, nowMillis: Long): WatchUnreadSummary {
    snapshot ?: return WatchUnreadSummary.NoData
    val freshness = classifyWatchSnapshotFreshness(snapshot.generatedAtMillis, nowMillis)
    return WatchUnreadSummary.Count(
        count = watchUnreadCount(snapshot),
        stale = freshness != WatchSnapshotFreshness.Fresh
    )
}
