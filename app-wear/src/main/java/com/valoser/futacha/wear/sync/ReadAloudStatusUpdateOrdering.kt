package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.withReadAloudStatusUpdate
import kotlinx.serialization.Serializable

/**
 * What the watch knows of the read-aloud updates it applied: the numbering of the phone's newest process, the processes
 * it replaced, the clock of an older phone app's updates, and the last update applied. Kept on disk with the store
 * (a restart forgot it, and a late update of before the stop brought the reading back).
 */
@Serializable
internal data class ReadAloudOrderingState(
    val latestAppliedAtMillis: Long = 0L,
    val latestSessionId: Long = 0L,
    val latestSequence: Long = 0L,
    /** Sessions a newer one replaced, most recent last. */
    val retiredSessionIds: List<Long> = emptyList(),
    /** Laid again over a full snapshot made before it: a copy sent before a stop brought the reading back. */
    val lastApplied: WatchReadAloudStatusUpdate? = null,
)

/**
 * Orders read-aloud status updates. A phone that numbers its updates (sessionId + sequence) is ordered by that counter,
 * which needs no clock at all, and such an update is taken as it is. Updates from an older phone app carry no sequence
 * and are ordered by the phone's send time as before. Each update arrives twice (Data Layer item and message) on
 * separate coroutines, so an older one can be applied after a newer one; a newer "stopped" update would otherwise be
 * replaced by the older "speaking" one. Not thread-safe: call in the store's queue, together with reading the current
 * snapshot. [decide] changes nothing: the store writes the state it answers, then [take]s it.
 */
internal class ReadAloudStatusUpdateOrdering(initial: ReadAloudOrderingState = ReadAloudOrderingState()) {
    var state: ReadAloudOrderingState = initial
        private set

    /** The snapshot with [update] applied and the state after it, or null when a newer update was already applied. */
    fun decide(base: WatchSnapshot, update: WatchReadAloudStatusUpdate, nowMillis: Long): Pair<WatchSnapshot, ReadAloudOrderingState>? {
        val current = state
        if (update.sessionId != 0L && update.sequence > 0L) {
            var retired = current.retiredSessionIds
            if (update.sessionId == current.latestSessionId) {
                if (update.sequence < current.latestSequence) return null
            } else {
                // A late update from a phone process a newer one already replaced is dropped: the old process's
                // "speaking" arriving after the new one's "stopped" was taken as a new session and brought the stopped
                // reading back.
                if (update.sessionId in retired) return null
                // A new phone process starts a new numbering; it supersedes the old one.
                if (current.latestSessionId != 0L) retired = (retired + current.latestSessionId).takeLast(RETIRED_SESSION_IDS_MAX)
            }
            val next = current.copy(latestSessionId = update.sessionId, latestSequence = update.sequence,
                retiredSessionIds = retired, lastApplied = update)
            return base.withReadAloudStatusUpdate(update = update, nowMillis = nowMillis, byNumber = true) to next
        }
        // A watermark beyond plausible clock skew (phone clock moved back) must not block every later update.
        var appliedAt = current.latestAppliedAtMillis
        if (appliedAt > nowMillis + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS) appliedAt = 0L
        if (update.updatedAtMillis > 0L) {
            if (update.updatedAtMillis < appliedAt) return null
            appliedAt = update.updatedAtMillis
        }
        val next = current.copy(latestAppliedAtMillis = appliedAt, lastApplied = update)
        return base.withReadAloudStatusUpdate(update = update, nowMillis = nowMillis, byNumber = false) to next
    }

    /** [next] was written: it is the state now. */
    fun take(next: ReadAloudOrderingState) {
        state = next
    }

    /** [decide] and [take] at once (the tests, and callers that keep nothing on disk). */
    fun apply(base: WatchSnapshot, update: WatchReadAloudStatusUpdate, nowMillis: Long): WatchSnapshot? =
        decide(base, update, nowMillis)?.let { (snapshot, next) -> take(next); snapshot }

    /**
     * A full snapshot the phone made before the last update applied ([WatchSnapshot.generatedAtMillis] at or before it)
     * carries the reading as it was then: that update is laid over it again, by the clock (a status the snapshot holds
     * that is newer stays). Before, a copy of the snapshot of before a stop, sent again, brought the reading back.
     */
    fun overFullSnapshot(snapshot: WatchSnapshot, nowMillis: Long): WatchSnapshot {
        val last = state.lastApplied ?: return snapshot
        if (last.updatedAtMillis <= 0L || snapshot.generatedAtMillis > last.updatedAtMillis) return snapshot
        return snapshot.withReadAloudStatusUpdate(update = last, nowMillis = nowMillis, byNumber = false)
    }

    private companion object {
        const val RETIRED_SESSION_IDS_MAX = 16
    }
}
