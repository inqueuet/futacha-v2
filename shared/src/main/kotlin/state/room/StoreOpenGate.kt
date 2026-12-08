package com.valoser.futacha.shared.state.room

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The migration stopped; the stores stay closed (design part 1, chapter 3 item 18: stop and tell). */
open class MigrationStoppedException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * 12-S0 (design 8-4): opens once the migration has finished. Each store waits on it inside its own first open
 * ([GatedOpen]), so no caller has to remember to wait. Opened or failed once; later calls change nothing.
 */
class StoreOpenGate {
    private val result = CompletableDeferred<Unit>()

    /** Returns once [open] was called; throws [MigrationStoppedException] after [fail]. */
    suspend fun awaitOpen() = result.await()

    fun open(): Boolean = result.complete(Unit)

    fun fail(reason: String, cause: Throwable? = null): Boolean =
        result.completeExceptionally(MigrationStoppedException(reason, cause))

    // A deferred completed with an exception counts as cancelled (no experimental getCompletionExceptionOrNull).
    val isOpen: Boolean get() = result.isCompleted && !result.isCancelled
}

/**
 * A store's first open behind the gate: [get] waits for [gate], then runs [open] exactly once (concurrent callers
 * share it) and returns its value from then on. A failed [open] is not remembered, so the next [get] tries again.
 */
class GatedOpen<T : Any>(private val gate: StoreOpenGate, private val open: suspend () -> T) {
    private val mutex = Mutex()
    @Volatile private var value: T? = null

    suspend fun get(): T {
        value?.let { return it }
        gate.awaitOpen()
        return mutex.withLock { value ?: open().also { value = it } }
    }
}
