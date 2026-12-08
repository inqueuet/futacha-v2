package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.withReadAloudStatusUpdate

/**
 * Orders read-aloud status updates. A phone that numbers its updates (sessionId +
 * sequence) is ordered by that counter, which needs no clock at all. Updates from an
 * older phone app carry no sequence and are ordered by the phone's send time as
 * before. Each update arrives
 * twice (Data Layer item and message) on separate coroutines, so an older one can
 * be applied after a newer one; a newer "stopped" update would otherwise be
 * replaced by the older "speaking" one. Not thread-safe: call under the store's
 * save lock, together with reading the current snapshot.
 */
internal class ReadAloudStatusUpdateOrdering {
    private var latestAppliedAtMillis = 0L
    private var latestSessionId = 0L
    private var latestSequence = 0L
    /** Sessions a newer one replaced, most recent last (audit 05). */
    private val retiredSessionIds = ArrayDeque<Long>()

    /** Returns the snapshot with [update] applied, or null when a newer update was already applied. */
    fun apply(base: WatchSnapshot, update: WatchReadAloudStatusUpdate, nowMillis: Long): WatchSnapshot? {
        if (update.sessionId != 0L && update.sequence > 0L) {
            if (update.sessionId == latestSessionId) {
                if (update.sequence < latestSequence) return null
            } else {
                // A late update from a phone process a newer one already replaced is dropped (audit 05): the old
                // process's "speaking" arriving after the new one's "stopped" was taken as a new session and brought
                // the stopped reading back.
                if (update.sessionId in retiredSessionIds) return null
                // A new phone process starts a new numbering; it supersedes the old one.
                if (latestSessionId != 0L) {
                    retiredSessionIds.addLast(latestSessionId)
                    while (retiredSessionIds.size > RETIRED_SESSION_IDS_MAX) retiredSessionIds.removeFirst()
                }
                latestSessionId = update.sessionId
            }
            latestSequence = update.sequence
            return base.withReadAloudStatusUpdate(update = update, nowMillis = nowMillis)
        }
        // A watermark beyond plausible clock skew (phone clock moved back) must not block every later update.
        if (latestAppliedAtMillis > nowMillis + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS) latestAppliedAtMillis = 0L
        if (update.updatedAtMillis > 0L) {
            if (update.updatedAtMillis < latestAppliedAtMillis) return null
            latestAppliedAtMillis = update.updatedAtMillis
        }
        return base.withReadAloudStatusUpdate(update = update, nowMillis = nowMillis)
    }

    private companion object {
        const val RETIRED_SESSION_IDS_MAX = 16
    }
}
