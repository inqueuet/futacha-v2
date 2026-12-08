package com.valoser.futacha.shared.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [action] under this lock, waiting at most [waitMillis] for it. Returns null when the lock
 * was not acquired in time (or when [action] itself returns null). Only the wait is bounded here:
 * a request's own deadline belongs inside [action], so queueing never shortens it, but a caller
 * without an outer deadline can no longer wait behind a long request (a model download) forever.
 */
internal suspend fun <T> Mutex.withLockWithin(waitMillis: Long, action: suspend () -> T): T? {
    // Tracked outside the timeout: it can fire after lock() returned, while this coroutine owns the lock.
    var locked = false
    try {
        withTimeoutOrNull(waitMillis.coerceAtLeast(1L)) {
            lock()
            locked = true
        }
    } catch (e: CancellationException) {
        if (locked) unlock()
        throw e
    }
    if (!locked) return null
    return try {
        action()
    } finally {
        unlock()
    }
}

/**
 * The bind state of the `:ai` worker service: whether a bind is in flight and the one callback waiting for it. A
 * later request replaces the waiter of an earlier, cancelled one. Not thread-safe: the session calls it on the main
 * thread only.
 */
internal class AiBindWaiters<T : Any> {
    var isBinding: Boolean = false
        private set
    private var waiter: ((T?) -> Unit)? = null

    /** True while a request waits for the bind; the idle unbind must not run then. */
    val hasWaiter: Boolean get() = waiter != null

    /** Waits for the bind with [onReady]. Returns true when the caller has to start the bind. */
    fun await(onReady: (T?) -> Unit): Boolean {
        waiter = onReady
        if (isBinding) return false
        isBinding = true
        return true
    }

    /**
     * bindService refused. CON-04: answers the request waiting now, not the one that started the bind; that one may
     * have been cancelled and replaced, and the replacement would otherwise wait out its whole timeout.
     */
    fun bindFailed() {
        if (!isBinding) return
        isBinding = false
        take()?.invoke(null)
    }

    /** The service connected. Returns true when a waiter took [remote]. */
    fun connected(remote: T?): Boolean {
        isBinding = false
        val callback = take() ?: return false
        callback(remote)
        return true
    }

    /** The connection went away (disconnected, died or a null binding). */
    fun lost() {
        isBinding = false
        take()?.invoke(null)
    }

    /**
     * A cancelled request stops waiting (CON-04), so an idle unbind can release the worker even when its bind is still
     * in flight. A later request's waiter is kept.
     */
    fun withdraw(onReady: (T?) -> Unit) {
        if (waiter === onReady) waiter = null
    }

    /** The service was unbound. */
    fun unbound() {
        isBinding = false
    }

    private fun take(): ((T?) -> Unit)? = waiter.also { waiter = null }
}
