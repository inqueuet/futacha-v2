package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One queue of writes that outlives the screens (drafts, the kept drawing), one at a time in the order they were asked.
 *
 * - **What waits is bounded by what is written, not by how often it changed.** A write still waiting, with nothing asked
 *   after it, is dropped when a newer one of the same thing ([write]'s `of`) follows: it held its own picture or list of
 *   strokes, and a stuck storage gathered one for every change. A write already running is never stopped.
 * - **The order holds.** Only the last thing waiting is ever dropped, so what was asked after a write (the mark of a send)
 *   still comes after that write, and a read ([answer]) after every write asked before it.
 * - A task that fails or is cancelled is logged and the next one runs. Nothing runs under the lock.
 */
class NewestWriteQueue(private val tag: String) {
    private class Task(val of: Any?, val removes: Boolean, val run: suspend () -> Unit)

    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
    private val waiting = ArrayDeque<Task>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    init {
        val _ = scope.launch {
            for (ignored in signal) {
                while (true) {
                    val task = synchronized(waiting) { waiting.removeFirstOrNull() } ?: break
                    runLogged(task)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // one task's failure must not end the queue; it is logged
    private suspend fun runLogged(task: Task) {
        try {
            task.run()
        } catch (cancelled: CancellationException) {
            Logger.e(tag, "A task was cancelled", cancelled) // the task's own; the queue's scope is never cancelled
        } catch (failure: Throwable) {
            Logger.e(tag, "A task failed", failure)
        }
    }

    /** Writes [of] as [task] has it, in place of a write of it still waiting last. */
    fun write(of: Any, @OutlivesTheScreen task: suspend () -> Unit) = add(Task(of, removes = false, task))

    /** Removes [of]: no write of it, nor another removal, waiting last is needed any more. */
    fun remove(of: Any, @OutlivesTheScreen task: suspend () -> Unit) = add(Task(of, removes = true, task))

    /** Runs [task] in its turn; nothing takes its place. */
    fun enqueue(@OutlivesTheScreen task: suspend () -> Unit) = add(Task(null, removes = false, task))

    private fun add(task: Task) {
        synchronized(waiting) {
            while (task.of != null) {
                val last = waiting.lastOrNull() ?: break
                // A write may fail, so a removal before it stays; a removal needs neither.
                if (last.of != task.of || (last.removes && !task.removes)) break
                val _ = waiting.removeLast()
            }
            waiting.addLast(task)
        }
        val _ = signal.trySend(Unit) // conflated: one signal is enough for everything waiting
    }

    /** [block]'s answer in its turn. */
    suspend fun <T> answer(@OutlivesTheScreen block: suspend () -> T): T = ask(block).await()

    /** [block]'s answer, or null when it did not come within [limitMillis]; one given up before its turn does not run. */
    suspend fun <T : Any> answerWithin(limitMillis: Long, @OutlivesTheScreen block: suspend () -> T): T? {
        val result = ask(block)
        try {
            return withTimeoutOrNull(limitMillis) { result.await() }
        } finally {
            result.cancel()
        }
    }

    @Suppress("TooGenericExceptionCaught") // whatever ends the block is the caller's answer
    private fun <T> ask(block: suspend () -> T): CompletableDeferred<T> {
        val result = CompletableDeferred<T>()
        enqueue {
            if (result.isActive) {
                try {
                    val _ = result.complete(block())
                } catch (failure: Throwable) {
                    val _ = result.completeExceptionally(failure)
                }
            }
        }
        return result
    }
}
