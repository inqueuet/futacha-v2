@file:MustUseReturnValues

package com.valoser.futacha

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** What WorkManager said about one registration or cancellation. */
sealed interface WorkRequestOutcome {
    /** WorkManager stored it: its database write went through. */
    data object Stored : WorkRequestOutcome

    /** It was refused, or its write failed ([reason]): nothing changed. */
    data class Refused(val reason: Throwable) : WorkRequestOutcome

    /** No answer within the time limit: it may be stored later, or not at all. */
    data object Unknown : WorkRequestOutcome
}

/**
 * The one part that registers and cancels the app's background work (a structural test fails any other use of
 * WorkManager). Each call answers what became of it, off the caller's thread and within one time limit for the whole
 * call, the instance's start included: the caller records "scheduled" only for [WorkRequestOutcome.Stored].
 *
 * Before 2026-12-15 the callers dropped the [Operation] WorkManager returned. Its write can fail after the call returned
 * (a full disk, a broken database): the history refresh then recorded its immediate run as made, and the same settings
 * were never tried again; the archive reports waited for the next start.
 */
interface BackgroundWork {
    suspend fun enqueueUnique(name: String, policy: ExistingWorkPolicy, request: OneTimeWorkRequest): WorkRequestOutcome

    suspend fun enqueueUniquePeriodic(name: String, policy: ExistingPeriodicWorkPolicy, request: PeriodicWorkRequest): WorkRequestOutcome

    /** Cancels every unique work in [names], all within [timeoutMillis]: stored only when every cancellation is. */
    suspend fun cancelUnique(names: List<String>, timeoutMillis: Long = BACKGROUND_WORK_TIMEOUT_MILLIS): WorkRequestOutcome

    suspend fun cancelByTag(tag: String): WorkRequestOutcome

    /** Whether a run of the unique work [name] has started and not ended, or [WorkRunning.Unknown] when not told in time. */
    suspend fun isRunning(name: String): WorkRunning

    companion object {
        fun of(context: Context): BackgroundWork {
            val application = context.applicationContext
            return WorkManagerBackgroundWork({ WorkManager.getInstance(application) })
        }
    }
}

/** The time a registration or a cancellation is given, WorkManager's start and its database write included. */
const val BACKGROUND_WORK_TIMEOUT_MILLIS = 5_000L

internal class WorkManagerBackgroundWork(
    private val workManager: () -> WorkManager,
    private val timeoutMillis: Long = BACKGROUND_WORK_TIMEOUT_MILLIS,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BackgroundWork {
    override suspend fun enqueueUnique(name: String, policy: ExistingWorkPolicy, request: OneTimeWorkRequest) =
        settleWorkOperations(timeoutMillis, dispatcher) { listOf(workManager().enqueueUniqueWork(name, policy, request)) }

    override suspend fun enqueueUniquePeriodic(name: String, policy: ExistingPeriodicWorkPolicy, request: PeriodicWorkRequest) =
        settleWorkOperations(timeoutMillis, dispatcher) { listOf(workManager().enqueueUniquePeriodicWork(name, policy, request)) }

    override suspend fun cancelUnique(names: List<String>, timeoutMillis: Long) =
        settleWorkOperations(timeoutMillis, dispatcher) { names.map { workManager().cancelUniqueWork(it) } }

    override suspend fun cancelByTag(tag: String) =
        settleWorkOperations(timeoutMillis, dispatcher) { listOf(workManager().cancelAllWorkByTag(tag)) }

    override suspend fun isRunning(name: String): WorkRunning =
        withinTheWholeTime(timeoutMillis, dispatcher) {
            try {
                val running = workManager().getWorkInfosForUniqueWorkFlow(name).first().any { it.state == WorkInfo.State.RUNNING }
                if (running) WorkRunning.Running else WorkRunning.NotRunning
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") _: Exception) { // not told: the caller takes the safe side
                WorkRunning.Unknown
            }
        } ?: WorkRunning.Unknown
}

/**
 * Whether a unique work has a run going. [Unknown] (WorkManager did not tell in time) is its own case, so a caller decides
 * it with `when` and cannot fold it into "not running": a retry that took unknown as not running replaced, and so
 * cancelled, a run sending its batch.
 */
enum class WorkRunning { Running, NotRunning, Unknown }

/**
 * Starts the operations ([start], on [dispatcher]) and waits for each one's write, all within [timeoutMillis]: stored when
 * every one is, refused with the first failure (at the start or later), unknown when the time ran out first. A cancel of
 * the caller goes on as a cancel. The time counts from the call, the wait for a thread of [dispatcher] included; work not
 * begun by then is never begun, and a start already blocking is left to end alone (unknown either way).
 */
internal suspend fun settleWorkOperations(
    timeoutMillis: Long,
    dispatcher: CoroutineDispatcher,
    start: () -> List<Operation>,
): WorkRequestOutcome = withinTheWholeTime(timeoutMillis, dispatcher) {
    try {
        start().forEach { it.await() }
        WorkRequestOutcome.Stored
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any failure of WorkManager is told
        WorkRequestOutcome.Refused((failure as? java.util.concurrent.ExecutionException)?.cause ?: failure)
    }
} ?: WorkRequestOutcome.Unknown

/**
 * [work] on [dispatcher], within [timeoutMillis] counted from this call: before, the time began once a thread of
 * [dispatcher] took the work, so a busy one let a 100 ms call end after 500 ms and still start WorkManager. The work
 * runs apart from the caller, so a call that blocks (WorkManager's start, its database) never holds the caller past the
 * deadline: null then. Work not yet begun is cancelled before it begins, so it never begins; work begun is cancelled and
 * ends alone.
 */
internal suspend fun <T : Any> withinTheWholeTime(
    timeoutMillis: Long,
    dispatcher: CoroutineDispatcher,
    work: suspend () -> T,
): T? {
    val running = wholeTimeWork.async(dispatcher) { work() }
    try {
        return withTimeoutOrNull(timeoutMillis) { running.await() }
    } finally {
        // Not taken in time, or the caller cancelled: work not begun never begins; work begun is cancelled at its next
        // suspension (a blocking call ends alone).
        if (!running.isCompleted) running.cancel()
    }
}

/**
 * Where [withinTheWholeTime]'s work runs apart from its caller: one for the process, so the work has an owner (a scope
 * made at each call before, which no one ended). A failed work is the caller's answer, never this scope's.
 */
private val wholeTimeWork = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
