@file:MustUseReturnValues

package com.valoser.futacha

import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.withLockWithin
import com.valoser.futacha.shared.util.Waited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/** How a run that asked for the gate ended. A wait that gave up is no covered run: nobody did its work. */
internal sealed interface GateAnswer<out R> {
    data class Ran<R>(val value: R) : GateAnswer<R>
    data object CoveredByAnother : GateAnswer<Nothing>
    data object GaveUp : GateAnswer<Nothing>
}

/**
 * Serializes the periodic and one-time HistoryRefreshWorker runs of this process.
 *
 * They are separate unique works, so WorkManager starts them side by side; the shared-feature patrol and the
 * compatibility refresh have no lock of their own and ran twice. A run that waited while another did all of the same
 * work [K] (its profile, generation and the features it read as turned on) is covered. Only a run that says so
 * ([runExclusive]'s doneWork) covers another: one that timed out, missed a part or could not read its settings does not,
 * whatever it answers WorkManager.
 */
internal class BackgroundRunGate<K : Any> {
    private val mutex = Mutex()
    private val finishedRuns = AtomicLong(0L)

    /** The work and run number of the last run that did all of its work; accessed under [mutex]. */
    private var lastDone: Pair<K, Long>? = null

    /**
     * [wanted]: this run's work, read only after waiting for a run that did all of its own (null: not known, so this one
     * runs). [doneWork]: the work a result has done in full, null when any of it was left.
     */
    suspend fun <R> runExclusive(
        maxWaitMillis: Long,
        wanted: suspend () -> K?,
        doneWork: (R) -> K?,
        block: suspend () -> R
    ): GateAnswer<R> {
        val finishedBeforeWaiting = finishedRuns.get()
        val waited = mutex.withLockWithin(maxWaitMillis) {
            val last = lastDone
            if (last != null && last.second > finishedBeforeWaiting && last.first == wanted()) {
                return GateAnswer.CoveredByAnother
            }
            var done: K? = null
            try {
                val result = block()
                done = doneWork(result)
                return GateAnswer.Ran(result)
            } finally {
                val run = finishedRuns.incrementAndGet()
                done?.let { lastDone = it to run }
            }
        }
        return when (waited) {
            is Waited.Ran -> waited.value
            Waited.GaveUp -> GateAnswer.GaveUp
        }
    }
}

/** Records that a run left out or missed a part of its work, so it does not count as covering a run that waited. */
internal class BackgroundRunCoverage {
    @Volatile
    var isComplete: Boolean = true
        private set

    fun missed() {
        isComplete = false
    }

    /** Runs [step]; when it is busy elsewhere ([isBusy]), skips only this step. */
    suspend fun <T> runSkippingIfBusy(isBusy: (Exception) -> Boolean, step: suspend () -> T): T? = try {
        step()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (!isBusy(error)) throw error
        missed()
        null
    }
}

/**
 * Waits while the mode switch that produced [expectedGeneration] is still
 * clearing its journal (M4-3).
 *
 * The switch persists the new generation, which enqueues this work, before it
 * clears the journal; a work started in between failed the commit check and
 * finished without doing anything. Returns false when the journal of that
 * generation is still there after [maxWaitMillis]; a journal of another
 * generation is left to the caller's own generation check.
 */
internal suspend fun awaitModeSwitchJournalCleared(
    expectedGeneration: Long,
    readJournalGeneration: () -> Long?,
    maxWaitMillis: Long,
    pollMillis: Long = MODE_SWITCH_JOURNAL_POLL_MILLIS
): Boolean {
    fun pendingForThisWork(): Boolean =
        expectedGeneration >= 0L && readJournalGeneration() == expectedGeneration
    if (!pendingForThisWork()) return true
    return withTimeoutOrNull(maxWaitMillis) {
        while (pendingForThisWork()) delay(pollMillis)
        true
    } ?: !pendingForThisWork()
}

private const val MODE_SWITCH_JOURNAL_POLL_MILLIS = 200L

/**
 * Filters, delivers and records watch matches as one step on [queue] (G-7), with no lock held while the ledger is read
 * and written, the id is kept and the alert is posted.
 *
 * Reading the ledger outside one step let two runs both see a match as new and both post its notification. [deliver]
 * returns whether the matches should be recorded as notified; it and the record run to their end once delivery began
 * (the queue's commit point), so a run stopped there does not post an alert it then fails to record. A step the queue
 * refuses or that fails records nothing, and the next run delivers the matches.
 */
internal suspend fun <T> deliverNewMatchesOnce(
    queue: WorkQueue,
    matches: List<T>,
    filterNew: (List<T>) -> List<T>,
    markDelivered: (List<T>) -> Unit,
    deliver: suspend (List<T>) -> Boolean
): Result<Unit> {
    if (matches.isEmpty()) return Result.success(Unit)
    // A stopped run is free at once: it lets go of nothing the step uses, and the next run's step queues behind this one.
    return queue.run(WorkQueue.CallerCancel.FreeAtOnce) {
        val fresh = filterNew(matches)
        if (fresh.isNotEmpty()) commit { if (deliver(fresh)) markDelivered(fresh) }
    }
}
