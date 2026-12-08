package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Takes the lock and runs [action] entirely on IO. A store lock taken on the caller's dispatcher resumed there: under
 * a paused Compose test clock (or a blocked main thread) the waiter never ran while another caller blocked on the
 * store, so the history and word-list locks deadlocked.
 *
 * The caller joins the lock's queue at once, on its own thread (UNDISPATCHED), so edits keep the order they were
 * made in; the wait, the [action] and the unlock run on IO. Switching to IO first let two edits race for the
 * lock and swap places.
 */
internal suspend inline fun <T> Mutex.withLockOnIo(crossinline action: suspend () -> T): T = coroutineScope {
    async(AppDispatchers.io, start = CoroutineStart.UNDISPATCHED) { this@withLockOnIo.withLock { withContext(AppDispatchers.io) { action() } } }.await()
}
