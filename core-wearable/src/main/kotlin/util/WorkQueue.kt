@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/** [WorkQueue.run]'s failure when the queue already holds its most: refused at once, nothing waited for. */
class WorkQueueFull(queue: String) : IllegalStateException("$queue: too many requests are waiting")

/**
 * Runs the work given to it one at a time, in the order it was given, without a lock: the saves, changes and deletes of
 * one piece of data share one queue (CLAUDE.md, asynchronous 2), and nobody holds a lock while the disk is written
 * (CLAUDE.md, writing and reviewing 3). Design: docs/work-queue-design-2026-12-14.md.
 *
 * What it promises (WorkQueueTest checks each):
 * - **One at a time, in order**: a piece of work starts only after the one before it ended, its clean-up included.
 * - **Cancel**: a caller cancelled while its work waits takes it out (nothing of it runs); while it runs before its
 *   [Step.commit], the work is stopped and cleans up on the queue before the next starts; from the commit on, the work
 *   runs to its end ([NonCancellable]). The work runs in the queue's own lifetime, never on the caller's thread or in its
 *   lifetime. Exactly one of "commit" and "stop" wins.
 * - **What a cancelled caller does next** ([CallerCancel], chosen at every call, no default): [CallerCancel.FreeAtOnce]
 *   frees it at once while work past its commit goes on alone; [CallerCancel.WaitsForItsWork] holds it (suspended, no
 *   thread held, not cancellable) until the work has ended, its commit or the clean-up after a stop, so what the caller
 *   does next (lets go of a lock, a lease or a database the work uses; reads what the work wrote; rolls back) comes after
 *   the work, never beside it. Work taken out before it started is never waited for. A timeout around a
 *   [CallerCancel.WaitsForItsWork] call is passed by the time of the work it waits for.
 * - **Failures**: a failure of the work comes back as a failed [Result] (never thrown), and the queue goes on with the
 *   next. A cancellation of the caller goes on as a cancellation.
 * - **No waiting on itself**: [run] from inside the same queue (or from a queue that work of this one waits on) throws at
 *   once instead of waiting for ever: a mistake in the code, as `check(!Thread.holdsLock(lock))` is.
 * - **A caller cancelled before it asks** is refused with its cancellation before it takes a place: none of its work
 *   is queued, so none of it can commit (the queue could start it before the caller saw its own cancel).
 * - **Cap**: at most [maxRequests] requests waiting and running together ([CountedPlaces]); one more is refused at once
 *   with [WorkQueueFull]. A place is given back once: by the cancelled caller at the moment it takes its work out (not
 *   when the queue reaches it later, so cancelled requests waiting behind slow work never fill the queue), else by the
 *   queue when the work ended, before a caller that waits for it goes on.
 * - **Threads and memory**: one coroutine on [dispatcher] (by default [Dispatchers.IO], one thread at a time: the work
 *   writes files and preferences, which may block, and a busy [Dispatchers.Default] never holds it back) runs the work;
 *   it holds no thread while the queue is empty. The queue holds only the requests waiting and the one running, which
 *   the cap bounds: a request taken out by its cancelled caller leaves the queue at that moment, with the work and
 *   whatever it captured. Before, a taken-out request stayed in the queue's channel until the queue reached it, so with
 *   its place given back at once, callers cancelled behind slow work kept adding requests the queue still held.
 * - **Time**: a timeout around [run] counts the time spent waiting in the queue too (it is one suspending call).
 */
class WorkQueue(
    private val name: String,
    val maxRequests: Int,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val places = CountedPlaces(maxRequests)

    /** The requests waiting, in the order given; only short sections hold [lock] (no work, no wake-up, no I/O). */
    private val lock = Any()
    private val waiting = LinkedHashSet<Request<*>>()

    /** Wakes the queue: the wake-ups fold into one, and the queue runs what waits until none is left. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName(name))

    init {
        scope.launch {
            for (ignored in wake) {
                while (true) runOne(takeNext() ?: break)
            }
        }
    }

    private fun takeNext(): Request<*>? = synchronized(lock) {
        val next = waiting.firstOrNull() ?: return@synchronized null
        waiting.remove(next)
        next
    }

    /** Requests the queue holds now, waiting or about to run (for tests: what a taken-out request no longer adds to). */
    internal fun held(): Int = synchronized(lock) { waiting.size }

    /**
     * Runs [work] after every request given before it ended, and gives its answer. Inside, [Step.commit] marks the point
     * from which the work is no longer stopped by a cancel of the caller; work without a commit is stopped wherever it
     * suspends.
     */
    suspend fun <T> run(onCallerCancel: CallerCancel, work: suspend Step.() -> T): Result<T> {
        val chain = chainOnThisThread.get().orEmpty()
        check(this !in chain) { "$name is waited on from inside its own work: it would wait for ever" }
        currentCoroutineContext().ensureActive()
        val place = places.tryTake() ?: return Result.failure(WorkQueueFull(name))
        val request = Request(work, chain + this, place)
        synchronized(lock) { waiting.add(request) }
        val _ = wake.trySend(Unit) // a conflated channel takes every send (false only once closed, which it never is)
        return try {
            Result.success(request.answer.await())
        } catch (cancelled: CancellationException) {
            if (currentCoroutineContext().isActive) {
                // The caller goes on: the work itself ended in a cancellation of its own (a timeout inside it).
                Result.failure(cancelled)
            } else {
                if (request.stop()) {
                    // Taken out: it leaves the queue now, with its work and what it captured, and has ended (none of it
                    // ran, none of it will): the queue never reaches it, so nothing else would end it.
                    synchronized(lock) { waiting.remove(request) }
                    val _ = request.place.giveBack() // once: the queue's give-back after this finds it given
                    val _ = request.ended.complete(Unit)
                }
                when (onCallerCancel) {
                    CallerCancel.FreeAtOnce -> Unit
                    CallerCancel.WaitsForItsWork, CallerCancel.KeepsItsAnswer -> withContext(NonCancellable) { request.ended.await() }
                }
                if (onCallerCancel == CallerCancel.KeepsItsAnswer) {
                    // The work ended with an answer before the stop reached it (or past a commit): it is given, as a
                    // lock's holder got its block's value; the cancel stays with the caller for its next suspension.
                    val done = request.answer
                    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                    if (done.isCompleted && done.getCompletionExceptionOrNull() == null) return Result.success(done.getCompleted())
                }
                throw cancelled
            }
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // the work's own failure, whatever it was
            Result.failure(failure)
        }
    }

    /**
     * Whether the caller runs inside work of this queue (itself, or work it waits on): for a part whose callers must take
     * their turn here, to check it as `check(!Thread.holdsLock(lock))` is checked.
     */
    fun runsHere(): Boolean = this in chainOnThisThread.get().orEmpty()

    /** Requests waiting and running now (for tests: 0 once everything ended). */
    fun inUse(): Int = places.inUse()

    private suspend fun runOne(request: Request<*>) {
        val job = scope.launch(chainOnThisThread.asContextElement(request.chain), start = CoroutineStart.LAZY) { request.execute() }
        request.job = job
        if (request.state.compareAndSet(State.Waiting, State.Running)) {
            val _ = job.start() // true: it was made lazy just above
            job.join()
        } else {
            job.cancel() // taken out before it started: none of it runs
        }
        // The place first: a caller that waits for [Request.ended] goes on with its place given back.
        val _ = request.place.giveBack() // once; false when the caller gave it back as it took the work out
        val _ = request.ended.complete(Unit)
    }

    private enum class State { Waiting, Running, Stopping, Committed, TakenOut }

    private class Request<T>(
        private val work: suspend Step.() -> T,
        val chain: Set<WorkQueue>,
        val place: CountedPlaces.Place,
    ) {
        val state = AtomicReference(State.Waiting)
        val answer = CompletableDeferred<T>()

        /** Completed once the work ended (its clean-up included) or was taken out: a [CallerCancel.WaitsForItsWork] caller waits on it. */
        val ended = CompletableDeferred<Unit>()

        /** Set before the state can become [State.Running], so a stop that saw Running finds it. */
        @Volatile var job: Job? = null

        suspend fun execute() {
            try {
                val _ = answer.complete(work(Step(::tryCommit)))
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // handed to the caller, who rethrows an Error
                val _ = answer.completeExceptionally(failure)
            }
        }

        /** True when the work may commit (now or earlier); false once a stop won. */
        fun tryCommit(): Boolean = state.get() == State.Committed || state.compareAndSet(State.Running, State.Committed)

        /**
         * The caller was cancelled: take the work out, or stop it before its commit; after the commit, nothing. True only
         * for the call that took the work out (it gives the place back).
         */
        fun stop(): Boolean {
            while (true) {
                when (state.get()) {
                    State.Waiting -> if (state.compareAndSet(State.Waiting, State.TakenOut)) return true
                    State.Running -> if (state.compareAndSet(State.Running, State.Stopping)) {
                        job?.cancel()
                        return false
                    }
                    else -> return false
                }
            }
        }
    }

    /** What a caller cancelled while its work waits, runs or commits does next: chosen at every [run], no default. */
    enum class CallerCancel {
        /** Free at once; work past its commit goes on alone. For a caller that lets go of nothing the work uses. */
        FreeAtOnce,

        /**
         * Held, not cancellable, until the work ended (its commit, or its clean-up after a stop), then the cancel goes on.
         * For a caller that lets go of a lock, a lease or a database the work uses, or whose next step must come after
         * the work (a rollback, a read of what it wrote).
         */
        WaitsForItsWork,

        /**
         * As [WaitsForItsWork], and when the work ended with an answer all the same (it finished before the stop reached
         * it, or past its commit), that answer is given instead of the cancel, which stays with the caller: what a lock's
         * holder got from its block. A save whose name was committed then says it saved ([inTurn]).
         */
        KeepsItsAnswer,
    }

    /** What the work can do with its place in the queue. */
    class Step internal constructor(private val tryCommit: () -> Boolean) {
        /**
         * The commit point: [block] runs to its end whatever happens to the caller ([NonCancellable]), or not at all when
         * the caller was cancelled first (a [CancellationException] then, and nothing of [block] ran). Everything the work
         * does from its commit on goes inside [block]: after it nothing is promised to run.
         */
        suspend fun <R> commit(block: suspend () -> R): R {
            if (!tryCommit()) throw CancellationException("stopped before its commit")
            return withContext(NonCancellable) { block() }
        }
    }

    private companion object {
        /** The queues whose work is running on this thread now, with those that work waits on. */
        val chainOnThisThread = ThreadLocal<Set<WorkQueue>>()
    }
}

/**
 * [block] on this queue in its turn: one at a time and holding no lock (the work a lock used to guard, a read-change-write
 * of a store, runs here instead: LockIoArchitectureTest). A caller cancelled waits for the turn it started to end, so its
 * next step comes after what the turn wrote, and gets the turn's answer when it ended with one, as a lock's holder got its
 * block's value ([WorkQueue.CallerCancel.KeepsItsAnswer]). A failure of [block] is thrown as its own.
 */
suspend fun <T> WorkQueue.inTurn(block: suspend () -> T): T = run(WorkQueue.CallerCancel.KeepsItsAnswer) { block() }.getOrThrow()
