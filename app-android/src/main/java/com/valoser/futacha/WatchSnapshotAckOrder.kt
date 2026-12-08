package com.valoser.futacha

import com.valoser.futacha.shared.watch.WatchSnapshot

internal data class PendingSnapshotAck(val sequence: Long, val snapshot: WatchSnapshot)

/**
 * Orders the snapshots the watch acknowledges by the order this process sent them, not by the phone clock (audit
 * 12): once the clock was set back, every newer snapshot carried an earlier generatedAtMillis than the last one
 * acknowledged, and its reply counts were not taken until the clock caught up again. Not thread-safe: [next] runs
 * under the pending-ACK lock and [acknowledge] under the reply-count lock, as each field is used by one of them.
 */
internal class WatchSnapshotAckOrder {
    private var nextSequence = 0L
    private var lastAcknowledged = 0L

    fun next(): Long = ++nextSequence

    /** True when [sequence] was sent after every snapshot acknowledged so far; it then becomes the newest. */
    fun acknowledge(sequence: Long): Boolean {
        if (sequence <= lastAcknowledged) return false
        lastAcknowledged = sequence
        return true
    }
}
