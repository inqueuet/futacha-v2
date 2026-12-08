package com.valoser.futacha.wear.sync

/**
 * Asks the phone for a snapshot once when it becomes reachable again (Phase 5, P5-1, candidate 8),
 * so the screen does not wait for the next Data Layer item or a manual sync. The request only reads,
 * and at most one is made per [minIntervalMillis], counting the request made when the app opens.
 * Not thread-safe: call from the main thread.
 */
internal class ReconnectSnapshotRequestPolicy(private val minIntervalMillis: Long = 60_000L) {
    private var lastReachable: Boolean? = null
    private var lastRequestElapsedMillis: Long? = null
    /** A reconnection the interval held back, owed one request once the interval has passed (audit 83). */
    private var deferredRequest = false

    /** Record a request made for another reason (app opened, manual sync); it also answers a held-back one. */
    fun recordRequest(nowElapsedMillis: Long) {
        lastRequestElapsedMillis = nowElapsedMillis
        deferredRequest = false
    }

    /** Returns true when a snapshot should be requested now; the request is then recorded. */
    fun onReachability(reachable: Boolean, nowElapsedMillis: Long): Boolean {
        val wasUnreachable = lastReachable == false
        lastReachable = reachable
        if (!reachable) {
            deferredRequest = false
            return false
        }
        if (!wasUnreachable) return false
        val last = lastRequestElapsedMillis
        if (last != null && nowElapsedMillis - last in 0 until minIntervalMillis) {
            // The request asked before the phone came back may never have reached it, and while it stays reachable
            // no other edge comes: keep one for when the interval ends.
            deferredRequest = true
            return false
        }
        lastRequestElapsedMillis = nowElapsedMillis
        return true
    }

    /** True once a held-back reconnection request is due and the phone is still reachable; it is then recorded. */
    fun takeDueDeferredRequest(nowElapsedMillis: Long): Boolean {
        if (!deferredRequest || lastReachable != true) return false
        val last = lastRequestElapsedMillis
        if (last != null && nowElapsedMillis - last in 0 until minIntervalMillis) return false
        recordRequest(nowElapsedMillis)
        return true
    }
}
