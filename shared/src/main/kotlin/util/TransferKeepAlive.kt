package com.valoser.futacha.shared.util

import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 14 11-D6: keeps the process out of Android's cached-app freezer while a download the user started runs (the
 * ずんだもん voice data, an analysis model).
 *
 * Measured on API 35: once the app went to the background its process became cached and was frozen about 10 s later;
 * the transfer stopped at the bytes it had and its connection broke, so it did not continue when the app came back.
 *
 * The app installs [enqueue] (a WorkManager job, no notification). [started] hands it each running transfer; the job
 * waits until none is left ([awaitAll]), and while a job runs the process is not cached, so it is not frozen. Nothing
 * the user sees changes: a transfer starts at once and its progress, cancel and failure stay its owner's.
 */
object TransferKeepAlive {
    private val running = ConcurrentHashMap.newKeySet<Job>()
    @Volatile private var enqueue: ((onResult: (Throwable?) -> Unit) -> Unit)? = null
    /** Each registration's number: only the latest one's result is recorded (an older one can end after it). */
    private val registrations = java.util.concurrent.atomic.AtomicLong()

    /**
     * The last time the job could not be registered (thrown at once, or the system's registration failed later):
     * the transfers then ran without it and could be frozen in the background. Null once the latest registration is
     * known to have worked; a failure of an older registration that ends after a newer one is not recorded.
     */
    @Volatile var lastRegistrationFailure: Throwable? = null
        private set

    /**
     * Called once per process by the app (its WorkManager job). [enqueue] registers the job and calls its argument
     * once with the result: null when the registration worked, the reason when it failed (at once or later).
     * Without it transfers run as before.
     */
    fun install(enqueue: (onResult: (Throwable?) -> Unit) -> Unit) { this.enqueue = enqueue }

    /** Registers [job]; it is dropped when it completes. Returns [job]. */
    fun started(job: Job): Job {
        running += job
        job.invokeOnCompletion { running -= job }
        if (job.isActive) register(retryOnFailure = true)
        return job
    }

    /**
     * Registers the job that keeps the process unfrozen. A failure is recorded and logged, and while a transfer still
     * runs the job is registered once more. Only the job is registered again: the transfers are never started twice.
     */
    @Suppress("TooGenericExceptionCaught") // any failure to register is recorded and retried; the transfers go on
    private fun register(retryOnFailure: Boolean) {
        val enqueue = enqueue ?: return
        val number = registrations.incrementAndGet()
        val told = java.util.concurrent.atomic.AtomicBoolean()
        // A registration's result counts once (a throw after it already told is not a second result).
        val onResult: (Throwable?) -> Unit = { failure ->
            if (told.compareAndSet(false, true)) registrationEnded(number, failure, retryOnFailure)
        }
        try {
            enqueue(onResult)
        } catch (failure: Exception) {
            onResult(failure)
        }
    }

    @Synchronized
    private fun registrationEnded(number: Long, failure: Throwable?, retry: Boolean) {
        // An older registration ending after a newer one was made says nothing about the job now.
        if (number != registrations.get()) return
        lastRegistrationFailure = failure
        if (failure == null) return
        Logger.w("TransferKeepAlive", "The job that keeps a download running could not be registered: ${failure::class.simpleName}")
        if (retry && isRunning()) register(retryOnFailure = false)
    }

    /** Waits until no registered transfer is running; returns at once when there is none. */
    suspend fun awaitAll() {
        while (true) {
            val next = running.firstOrNull { it.isActive } ?: return
            next.join()
        }
    }

    fun isRunning(): Boolean = running.any { it.isActive }
}
