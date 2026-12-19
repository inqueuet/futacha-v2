package com.valoser.futacha

import com.valoser.futacha.shared.network.NetworkException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal const val BACKGROUND_IMMEDIATE_REFRESH_MIN_INTERVAL_MILLIS = 15L * 60L * 1000L

internal fun isRetriableBackgroundRefreshError(error: Throwable): Boolean {
    return when (error) {
        is IOException,
        is NetworkException,
        is TimeoutCancellationException -> true
        else -> false
    }
}

internal fun shouldRetryBackgroundSettingRead(
    runAttemptCount: Int,
    maxSettingReadRetries: Int = 3
): Boolean {
    return runAttemptCount < maxSettingReadRetries
}

internal fun shouldRetryBackgroundRefreshFailure(
    error: Throwable,
    runAttemptCount: Int,
    maxRetryAttempts: Int = 3
): Boolean {
    return isRetriableBackgroundRefreshError(error) && runAttemptCount < maxRetryAttempts
}

internal fun shouldEnqueueImmediateBackgroundRefresh(
    enabled: Boolean,
    hasObservedBackgroundToggle: Boolean,
    lastImmediateEnqueueEpochMillis: Long,
    nowEpochMillis: Long,
    minIntervalMillis: Long = BACKGROUND_IMMEDIATE_REFRESH_MIN_INTERVAL_MILLIS
): Boolean {
    if (!enabled) return false
    if (hasObservedBackgroundToggle) return true
    if (lastImmediateEnqueueEpochMillis <= 0L) return true
    if (minIntervalMillis <= 0L) return true
    val elapsedMillis = nowEpochMillis - lastImmediateEnqueueEpochMillis
    return elapsedMillis < 0L || elapsedMillis >= minIntervalMillis
}

internal enum class NetworkServicesReadiness { READY, FAILED, TIMED_OUT }

/**
 * WorkManager can start the worker in a fresh process before the application
 * finished creating its HTTP client and repositories asynchronously; reading
 * them earlier throws. Wait for either outcome, bounded by [timeoutMillis].
 */
internal suspend fun awaitBackgroundNetworkServices(
    ready: StateFlow<Boolean>,
    error: StateFlow<String?>,
    timeoutMillis: Long
): NetworkServicesReadiness {
    val outcome = withTimeoutOrNull(timeoutMillis) {
        combine(ready, error) { isReady, failure -> isReady to failure }
            .first { (isReady, failure) -> isReady || failure != null }
    } ?: return NetworkServicesReadiness.TIMED_OUT
    return if (outcome.first) NetworkServicesReadiness.READY else NetworkServicesReadiness.FAILED
}

/** A registration of the history refresh WorkManager did not store: the schedule is applied again (the flow's retry). */
internal class BackgroundRefreshNotScheduled(what: String, outcome: WorkRequestOutcome) :
    IllegalStateException("$what: $outcome", (outcome as? WorkRequestOutcome.Refused)?.reason)

/**
 * Applies the history refresh's schedule through [work]. The immediate run is recorded ([recordImmediate]) only once
 * WorkManager stored it, and the first change seen counts as seen only once applied: a registration not stored fails the
 * step ([BackgroundRefreshNotScheduled]), so the same settings are applied again. Before 2026-12-15 the registrations'
 * answers were dropped: an immediate run whose write failed was recorded as made, and the unchanged settings were never
 * applied again.
 */
internal class BackgroundRefreshScheduler(
    private val work: BackgroundWork,
    private val lastImmediateEpochMillis: () -> Long,
    private val recordImmediate: (epochMillis: Long) -> Unit,
    private val nowEpochMillis: () -> Long,
) {
    private var hasObservedBackgroundToggle = false

    suspend fun apply(enabled: Boolean, profileGeneration: Long, unmeteredOnly: Boolean) {
        if (!enabled) {
            HistoryRefreshWorker.cancel(work).storedOrThrow("cancel")
            hasObservedBackgroundToggle = true
            return
        }
        HistoryRefreshWorker.enqueuePeriodic(work, profileGeneration, unmeteredOnly).storedOrThrow("periodic")
        val now = nowEpochMillis()
        if (shouldEnqueueImmediateBackgroundRefresh(true, hasObservedBackgroundToggle, lastImmediateEpochMillis(), now)) {
            HistoryRefreshWorker.enqueueImmediate(work, profileGeneration, unmeteredOnly).storedOrThrow("immediate")
            recordImmediate(now)
        }
        hasObservedBackgroundToggle = true
    }

    private fun WorkRequestOutcome.storedOrThrow(what: String) = when (this) {
        WorkRequestOutcome.Stored -> Unit
        is WorkRequestOutcome.Refused, WorkRequestOutcome.Unknown -> throw BackgroundRefreshNotScheduled(what, this)
    }
}
