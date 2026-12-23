package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.compareWithoutClock
import com.valoser.futacha.shared.watch.order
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
    /** The newest phone process heard from ([WatchReadAloudStatusUpdate.sessionOrder]); 0 = none said it. */
    val latestSessionOrder: Long = 0L,
)

/**
 * Orders read-aloud status updates, by one rule: an update is decided against the later of the last update applied and
 * the order the snapshot it lands on carries ([WatchSnapshot.readAloudOrder]: its statuses are at least that new), the
 * order is recorded whether or not a snapshot is there to land on, and the last update applied is laid over every
 * snapshot the store shows, a stored one too ([overFullSnapshot]). Before, an update was compared with the last update
 * alone (a late one older than the full snapshot shown was taken), none was recorded with no snapshot stored (an older
 * full snapshot arriving next was shown as it was), and a load after a kill between the order's write and the
 * snapshot's did not lay the last update over what it read.
 *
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

    /**
     * The snapshot with [update] applied (null when there is no [base] to apply it to) and the state after it, or null
     * when a newer update was already applied or [base] carries statuses at least as new as [update].
     */
    fun decide(base: WatchSnapshot?, update: WatchReadAloudStatusUpdate, nowMillis: Long): Pair<WatchSnapshot?, ReadAloudOrderingState>? {
        val current = state
        // The snapshot's own order: an update at or before it is older than the statuses the snapshot carries.
        val updateOrder = update.order
        val shownOrder = base?.readAloudOrder
        if (updateOrder != null && shownOrder != null) {
            updateOrder.compareWithoutClock(shownOrder)?.let { if (it <= 0) return null }
        }
        // A watermark beyond plausible clock skew (phone clock moved back) must not block every later update.
        var appliedAt = current.latestAppliedAtMillis
        if (appliedAt > nowMillis + WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS) appliedAt = 0L
        if (update.sessionId != 0L && update.sequence > 0L) {
            // A phone that places its processes: one older than the newest heard from is dropped, whether or not the
            // watch ever heard from it (a late update of an unseen older process was taken as a newer one).
            if (update.sessionOrder > 0L && current.latestSessionOrder > 0L && update.sessionOrder < current.latestSessionOrder) return null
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
            // The clock's watermark moves too: a late update of an older phone app (no numbers, ordered by the clock)
            // sent before this one is dropped (the numbered path left the watermark behind, and it brought a reading back).
            val next = current.copy(latestSessionId = update.sessionId, latestSequence = update.sequence,
                retiredSessionIds = retired, lastApplied = update,
                latestAppliedAtMillis = maxOf(appliedAt, update.updatedAtMillis),
                latestSessionOrder = maxOf(current.latestSessionOrder, update.sessionOrder))
            return base?.withReadAloudStatusUpdate(update = update, nowMillis = nowMillis, byNumber = true) to next
        }
        if (update.updatedAtMillis > 0L) {
            if (update.updatedAtMillis < appliedAt) return null
            appliedAt = update.updatedAtMillis
        }
        val next = current.copy(latestAppliedAtMillis = appliedAt, lastApplied = update)
        return base?.withReadAloudStatusUpdate(update = update, nowMillis = nowMillis, byNumber = false) to next
    }

    /** [next] was written: it is the state now. */
    fun take(next: ReadAloudOrderingState) {
        state = next
    }

    /** [decide] and [take] at once (the tests, and callers that keep nothing on disk). */
    fun apply(base: WatchSnapshot, update: WatchReadAloudStatusUpdate, nowMillis: Long): WatchSnapshot? =
        decide(base, update, nowMillis)?.let { (snapshot, next) -> take(next); snapshot }

    /**
     * A full snapshot whose statuses are older than the last update applied has that update laid over it again. A phone
     * that orders its updates says how new the snapshot's statuses are ([WatchSnapshot.readAloudOrder]): compared with
     * no clock, so a clock set back cannot let a copy of before a stop bring the reading back. Otherwise (an older phone)
     * by the clock as before: a snapshot made at or before the update ([WatchSnapshot.generatedAtMillis]), and a status
     * the snapshot holds that is newer stays.
     */
    fun overFullSnapshot(snapshot: WatchSnapshot, nowMillis: Long): WatchSnapshot {
        val last = state.lastApplied ?: return snapshot
        val lastOrder = last.order
        val stamp = snapshot.readAloudOrder
        if (lastOrder != null && stamp != null) {
            lastOrder.compareWithoutClock(stamp)?.let { comparison ->
                return if (comparison > 0) snapshot.withReadAloudStatusUpdate(update = last, nowMillis = nowMillis, byNumber = true) else snapshot
            }
        }
        if (last.updatedAtMillis <= 0L || snapshot.generatedAtMillis > last.updatedAtMillis) return snapshot
        return snapshot.withReadAloudStatusUpdate(update = last, nowMillis = nowMillis, byNumber = false)
    }

    private companion object {
        const val RETIRED_SESSION_IDS_MAX = 16
    }
}
