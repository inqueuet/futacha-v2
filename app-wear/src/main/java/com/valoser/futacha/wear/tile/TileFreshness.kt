package com.valoser.futacha.wear.tile

import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_STALE_AGE_MILLIS
import com.valoser.futacha.shared.watch.WatchSnapshot

/** The system refreshes tiles at most about once a minute. */
internal const val TILE_MIN_FRESHNESS_INTERVAL_MILLIS = 60_000L

/**
 * When the tile's text changes on its own: a "読上げ中" status stops being
 * fresh, or the snapshot becomes "同期古い". Updates are otherwise requested
 * only when a new snapshot arrives, so without a freshness interval those
 * labels stayed on the tile indefinitely. A time too far ahead of this clock
 * (the tile's "時計ずれ") comes into range on its own too, and that moment is a
 * boundary as well (audit 71: the label stayed until the next sync). Returns 0
 * (no automatic refresh) when nothing will change.
 */
internal fun tileFreshnessIntervalMillis(snapshot: WatchSnapshot?, nowMillis: Long): Long {
    if (snapshot == null) return 0L
    val expiries = buildList {
        snapshot.threads.forEach { thread ->
            val status = thread.readAloudStatus ?: return@forEach
            if (status.updatedAtMillis <= 0L) return@forEach
            val expiresAt = status.updatedAtMillis + WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS
            val plausibleAt = status.updatedAtMillis - WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
            if (nowMillis < plausibleAt) add(plausibleAt)
            else if (nowMillis <= expiresAt) add(expiresAt)
        }
        if (snapshot.generatedAtMillis > 0L) {
            val staleAt = snapshot.generatedAtMillis + WATCH_SNAPSHOT_STALE_AGE_MILLIS
            val plausibleAt = snapshot.generatedAtMillis - WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
            if (nowMillis < plausibleAt) add(plausibleAt)
            else if (nowMillis <= staleAt) add(staleAt)
        }
    }
    val next = expiries.minOrNull() ?: return 0L
    // One second past the boundary so the refreshed tile shows the new state.
    return (next - nowMillis + 1_000L).coerceAtLeast(TILE_MIN_FRESHNESS_INTERVAL_MILLIS)
}
