package com.valoser.futacha.shared.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/** The one value an opening of [keepOpened] made, marked with [keep] the moment it exists. */
class KeptOpening<T : Any> @PublishedApi internal constructor() {
    @Volatile private var made: T? = null

    internal val value: T? get() = made

    /** Marks [opened] as made by this opening and returns it; once per opening. */
    fun keep(opened: T): T {
        check(made == null) { "an opening keeps one value" }
        made = opened
        return opened
    }
}

/**
 * Opens what must be closed (a stream, a file handle, a descriptor) through waits that can drop their block's value.
 *
 * Why a part of its own: `withContext`, `runInterruptible`, `withTimeout` and a scope drop the finished value of their
 * block when their coroutine was cancelled (or timed out) meanwhile, and a caller already cancelled gets the same; a
 * stream opened as that value was then never closed (the saved original's reader, the outside app's documents opened
 * for a save or a read).
 *
 * - [open] marks what it opens with [KeptOpening.keep] as it is made, inside the innermost wait, and returns it (or
 *   null when nothing was opened).
 * - When [open] ends with a failure, a cancel or a timeout after the keep, the kept value is closed with [close], once,
 *   inside NonCancellable (a failing close is added to the failure as suppressed), and the failure goes on. [close]
 *   picks its own thread (the outside app's close may wait: give it a worker).
 * - A value returned is the caller's to close. Returning another value than the one kept is a mistake: both are
 *   closed and it fails.
 */
@Suppress("TooGenericExceptionCaught") // whatever ends the opening closes what it made, then goes on
suspend fun <T : Any> keepOpened(close: suspend (T) -> Unit, open: suspend KeptOpening<T>.() -> T?): T? {
    val opening = KeptOpening<T>()
    val result = try {
        opening.open()
    } catch (failure: Throwable) {
        opening.value?.let { made -> closeKept(made, close, failure) }
        throw failure
    }
    val kept = opening.value
    if (result !== kept) {
        val mistake = IllegalStateException("an opening returns the value it kept")
        listOfNotNull(kept, result).distinct().forEach { closeKept(it, close, mistake) }
        throw mistake
    }
    return result
}

@Suppress("TooGenericExceptionCaught") // a failing close is told with the failure that ended the opening
private suspend fun <T : Any> closeKept(made: T, close: suspend (T) -> Unit, failure: Throwable) {
    withContext(NonCancellable) {
        try {
            close(made)
        } catch (closing: Throwable) {
            failure.addSuppressed(closing)
        }
    }
}

/** A [keepOpened] close for what another app or the disk gave (a stream, a descriptor): on the I/O threads, so a slow
 * provider's close never holds the caller's thread. */
suspend fun closeOffTheCallersThread(opened: java.io.Closeable) =
    kotlinx.coroutines.runInterruptible(AppDispatchers.io) { opened.close() }
