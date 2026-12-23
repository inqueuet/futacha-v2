package com.valoser.futacha.shared.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Runs a write a caller asked an owner of data for (a store, a repository) to its end, even when the caller is cancelled
 * meanwhile: a screen or a dialog that leaves, a mode that changes. The change is stored, or its failure given as the
 * owner gives it, never cut half way or dropped while it waits its turn (a lock, a queue).
 *
 * On the caller's own dispatcher, so the order of the writes and the tests' time stay as they were. A cancelled caller's
 * coroutine ends once the write did, holding no thread while it waits; its cancellation then goes on. The owners that
 * queue their writes keep the same promise with `WorkQueue.CallerCancel.WaitsForItsWork`.
 * `OwnerWritesFinishArchitectureTest` keeps every public write of each owner on one of the two.
 */
internal suspend inline fun <T> finishOnceAsked(crossinline block: suspend () -> T): T =
    withContext(NonCancellable) { block() }
