package com.valoser.futacha

import java.util.concurrent.atomic.AtomicLong

/**
 * Starts of the watch sync against its stops. A start is asked for ([ask]) before the reachability check that may take
 * long; a stop that comes at any point after that voids it: the collectors are started only under the same lock as the
 * stop and only while no stop came since the ask ([startIfAsked]). A stop also frees the place of a check in flight, so
 * a start asked after the stop runs its own check instead of waiting on the voided one, and that old check's end does
 * not free the new one's place.
 *
 * A stop that came between making the check and remembering it, or just before the collectors started, left them
 * running after the stop (a mode change, the last watch gone).
 */
internal class WatchSyncStartGate {
    /** Guards the collectors' jobs too (WatchSyncManager). */
    val lock = Any()
    private var stops = 0L
    private val checkFor = AtomicLong(NO_CHECK)

    /** Taken as a start is asked for. */
    fun ask(): Long = synchronized(lock) { stops }

    /** Takes the one place of a reachability check for [asked]; false when a check is in flight already. */
    fun beginCheck(asked: Long): Boolean = checkFor.compareAndSet(NO_CHECK, asked)

    /** Gives back the place [beginCheck] took, unless a stop gave it to a later start since. */
    fun endCheck(asked: Long) {
        val _ = checkFor.compareAndSet(asked, NO_CHECK)
    }

    /** Runs [start] under the lock when no stop came since [asked]; false when one did. */
    fun startIfAsked(asked: Long, start: () -> Unit): Boolean = synchronized(lock) {
        if (stops != asked) return false
        start()
        true
    }

    /** A stop: every start asked before it is void, and the check's place is free. [stop] runs under the lock. */
    fun stop(stop: () -> Unit) = synchronized(lock) {
        stops++
        checkFor.set(NO_CHECK)
        stop()
    }

    private companion object {
        const val NO_CHECK = -1L
    }
}
