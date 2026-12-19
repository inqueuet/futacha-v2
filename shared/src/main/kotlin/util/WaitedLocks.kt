package com.valoser.futacha.shared.util

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A lock or a permit waited for with a limit (a time, or "until a newer request"), held only for a block and given back
 * once however it ends.
 *
 * Why a part of its own: the lock was taken inside `withTimeoutOrNull { lock(); true }` and the caller knew it held the
 * lock only from the value the timeout gave back. A cancel of the caller just as the lock was granted (or a caller already
 * cancelled, when `lock()` takes the free lock without suspending) makes kotlinx drop that value and throw instead, so
 * nothing gave the lock back: every later save of the index, every later setup of that board, or one permit of the
 * repository, was gone for the rest of the process. Here the grant is recorded inside the wait, and every way out of it
 * (a value, a timeout, a failure, a cancel) gives back what was granted, once. A structural test
 * (`WaitedLocksArchitectureTest`) refuses a `lock()` or an `acquire()` inside any such wait elsewhere.
 */
sealed interface Waited<out T> {
    /** The lock was had: [value] is what the block gave, and the lock is given back. */
    data class Ran<out T>(val value: T) : Waited<T>

    /** The wait ended first: nothing is held and the block did not run. */
    data object GaveUp : Waited<Nothing>
}

/** [block] holding this lock, if it is had within [timeoutMillis] (at least 1). */
suspend inline fun <T> Mutex.withLockWithin(timeoutMillis: Long, block: () -> T): Waited<T> =
    withLockIfHad({ takeIt -> withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) { takeIt() } }, block)

/**
 * [block] holding this lock, if [wait] has it taken: [wait] gets the step that takes the lock and may stop it early (a
 * timeout, a newer request), answering null then. A wait that answers null gave up even when the lock was granted just
 * as it ended (a timeout firing after the grant): what was granted is given back and [block] does not run, as the
 * hand-written waits did.
 */
suspend inline fun <T> Mutex.withLockIfHad(noinline wait: suspend (takeIt: suspend () -> Unit) -> Unit?, block: () -> T): Waited<T> {
    if (!lockIfHad(wait)) return Waited.GaveUp
    try {
        return Waited.Ran(block())
    } finally {
        unlock()
    }
}

/** [block] holding one permit of this semaphore, if one is had within [timeoutMillis] (at least 1). */
suspend inline fun <T> Semaphore.withPermitWithin(timeoutMillis: Long, block: () -> T): Waited<T> {
    if (!acquireIfHad { takeIt -> withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) { takeIt() } }) return Waited.GaveUp
    try {
        return Waited.Ran(block())
    } finally {
        release()
    }
}

@PublishedApi
internal suspend fun Mutex.lockIfHad(wait: suspend (takeIt: suspend () -> Unit) -> Unit?): Boolean =
    takeIfHad(wait, take = { lock() }, giveBack = { unlock() })

@PublishedApi
internal suspend fun Semaphore.acquireIfHad(wait: suspend (takeIt: suspend () -> Unit) -> Unit?): Boolean =
    takeIfHad(wait, take = { acquire() }, giveBack = { release() })

/**
 * Whether [take] was granted inside [wait], holding it then. The grant is recorded inside the wait, right after [take]
 * returns: [take] (a kotlinx lock or permit) itself gives back a grant its cancel came too late for, and between its
 * return and the record nothing suspends. A failure, a cancel, or a null answer of [wait] after the grant gives it back.
 */
@Suppress("TooGenericExceptionCaught") // whatever ends the wait gives the grant back first, and goes on
private suspend inline fun takeIfHad(
    noinline wait: suspend (takeIt: suspend () -> Unit) -> Unit?,
    crossinline take: suspend () -> Unit,
    giveBack: () -> Unit,
): Boolean {
    var held = false
    val answered = try {
        wait {
            check(!held) { "a wait takes its lock once" }
            take()
            held = true
        }
    } catch (ended: Throwable) {
        if (held) giveBack()
        throw ended
    }
    if (answered == null && held) giveBack()
    return answered != null && held
}
