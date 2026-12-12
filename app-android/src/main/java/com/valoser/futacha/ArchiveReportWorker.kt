package com.valoser.futacha

import com.valoser.futacha.shared.util.readResponseBody
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_CONFIG_HOLD_MILLIS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENDPOINT
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAX_RESPONSE_BYTES
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_SEND_DELAY_MILLIS
import com.valoser.futacha.shared.classic.ArchiveReportDisposition
import com.valoser.futacha.shared.classic.ArchiveReportOutboxBatch
import com.valoser.futacha.shared.classic.ArchiveReportPayload
import com.valoser.futacha.shared.classic.ArchiveReportResponse
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.NormalizedArchiveThread
import com.valoser.futacha.shared.classic.archiveReportNetworkFailureDisposition
import com.valoser.futacha.shared.classic.buildArchiveReportPayload
import com.valoser.futacha.shared.classic.classifyArchiveReportResponse
import com.valoser.futacha.shared.network.MainThreadSafeResponseCloseInterceptor
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.saturatingEpochAdd
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.network.http.ResponseTooLargeException
import com.valoser.futacha.shared.network.http.readBytesCapped
import okhttp3.OkHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

@androidx.hilt.work.HiltWorker
class ArchiveReportWorker @dagger.assisted.AssistedInject constructor(
    @dagger.assisted.Assisted appContext: Context,
    @dagger.assisted.Assisted params: WorkerParameters,
    private val compatibilityStoreProvider: dagger.Lazy<com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore>
) : CoroutineWorker(appContext, params) {

    // 12-S1 (design part 2, 1-4): nothing before the compatibility database opened. A stop or a slow open retries
    // this run, within the retry limit (external review 12-07: it ended as success, and as the next run is scheduled
    // only by a run that reached the database, the reports waited until something else scheduled one).
    override suspend fun doWork(): Result = BackgroundDatabaseGate.runWhenOpen(applicationContext, quiet = archiveReportRetryOrGiveUp(runAttemptCount)) {
        doWorkWhenDatabaseOpen()
    }

    private suspend fun doWorkWhenDatabaseOpen(): Result {
        val store = runCatching { compatibilityStoreProvider.get() }.getOrNull() ?: return Result.failure()
        val enabled = runSuspendCatchingPreservingCancellation {
            store.loadPreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY) == "ON"
        }.getOrElse {
            Logger.w(TAG, "Unable to read archive report setting")
            return archiveReportRetryOrGiveUp(runAttemptCount)
        }
        if (!enabled) return Result.success()

        runSuspendCatchingPreservingCancellation {
            store.maintainArchiveReportOutbox(System.currentTimeMillis())
        }
            .onFailure { Logger.w(TAG, "Unable to maintain archive report outbox") }
        runSuspendCatchingPreservingCancellation {
            store.recoverStaleArchiveReports(System.currentTimeMillis())
        }
            .onFailure { Logger.w(TAG, "Unable to recover stale archive report batches") }

        val client = createArchiveReportOkHttpClient()
        val sender = ArchiveReportSender(OkHttpFutachaHttp(client))
        return try {
            var processedBatches = 0
            while (processedBatches < MAX_BATCHES_PER_RUN) {
                val now = System.currentTimeMillis()
                val batch = store.claimArchiveReportBatch(now, newArchiveReportRequestId()) ?: break
                processBatch(store, sender, batch, splitDepth = 0)
                processedBatches += 1
            }
            // Success only once the next run is stored with WorkManager (audit 58); a failed registration retries.
            archiveReportFinishRun(runAttemptCount) { scheduleNextDue(store) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Logger.w(TAG, "Archive report worker failed before the current batch was finalized")
            // A scheduled retry already covers the outbox. Result.retry() as well would keep
            // this work unfinished through its backoff, and work appended behind it would
            // wait for that backoff on top of its own delay.
            val scheduled = runSuspendCatchingPreservingCancellation { scheduleNextDue(store) }
                .getOrDefault(false)
            if (scheduled) Result.success() else archiveReportRetryOrGiveUp(runAttemptCount)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private suspend fun processBatch(
        store: ClassicStore,
        sender: ArchiveReportSender,
        batch: ArchiveReportOutboxBatch,
        splitDepth: Int
    ) {
        val payload = batch.payload
        val now = System.currentTimeMillis()
        val httpResult = try {
            sender.send(payload, now)
        } catch (_: TimeoutCancellationException) {
            // The sender's own withTimeout expired: a network failure to retry, not a cancelled
            // worker. ensureActive() still rethrows when this work itself was cancelled.
            currentCoroutineContext().ensureActive()
            null
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }
        val disposition = if (httpResult == null) {
            archiveReportNetworkFailureDisposition(
                previousAttemptCount = batch.attemptCount,
                jitterFactor = archiveReportJitter(),
                errorCode = "network_failure"
            )
        } else {
            classifyArchiveReportResponse(
                status = httpResult.status,
                response = httpResult.response,
                retryAfterMillis = httpResult.retryAfterMillis,
                previousAttemptCount = batch.attemptCount,
                jitterFactor = archiveReportJitter()
            )
        }
        // A wait the server asked for counts from when its answer arrived, not from before the request (audit 57).
        val waitBase = maxOf(httpResult?.respondedAtMillis ?: System.currentTimeMillis(), now)
        when (disposition) {
            ArchiveReportDisposition.Accepted -> {
                store.markArchiveReportAccepted(payload.requestId, now)
                Logger.d(TAG, "Archive report accepted count=${payload.urls.size} status=${httpResult?.status ?: 0} attempt=${batch.attemptCount}")
            }
            ArchiveReportDisposition.Split -> {
                if (payload.urls.size <= 1 || splitDepth >= MAX_SPLIT_DEPTH) {
                    store.markArchiveReportAbandoned(
                        payload.requestId,
                        now,
                        if (httpResult?.status == 413) "http_413:body_too_large" else "http_400:invalid_thread_url"
                    )
                    Logger.w(TAG, "Archive report abandoned single row status=${httpResult?.status ?: 0}")
                } else {
                    splitAndProcess(store, sender, batch, splitDepth, now)
                }
            }
            is ArchiveReportDisposition.Retry -> {
                store.markArchiveReportRetry(
                    payload.requestId,
                    safeNextAttemptAt(waitBase, disposition.delayMillis),
                    disposition.errorCode
                )
                val nextAttempt = (batch.attemptCount.toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong())
                Logger.w(TAG, "Archive report deferred count=${payload.urls.size} status=${httpResult?.status ?: 0} attempt=$nextAttempt")
            }
            is ArchiveReportDisposition.Hold -> {
                store.markArchiveReportRetry(
                    payload.requestId,
                    safeNextAttemptAt(waitBase, disposition.delayMillis),
                    disposition.errorCode
                )
                Logger.w(TAG, "Archive report held count=${payload.urls.size} status=${httpResult?.status ?: 0}")
            }
            is ArchiveReportDisposition.Abandon -> {
                store.markArchiveReportAbandoned(payload.requestId, now, disposition.errorCode)
            }
        }
    }

    private suspend fun splitAndProcess(
        store: ClassicStore,
        sender: ArchiveReportSender,
        original: ArchiveReportOutboxBatch,
        splitDepth: Int,
        now: Long
    ) {
        val rows = original.payload.threadIds.zip(original.payload.urls).map { (id, url) ->
            NormalizedArchiveThread(id, url)
        }
        val middle = rows.size / 2
        val first = buildArchiveReportPayload(newArchiveReportRequestId(), rows.subList(0, middle))
        val second = buildArchiveReportPayload(newArchiveReportRequestId(), rows.subList(middle, rows.size))
        if (first == null || second == null || !store.splitSendingArchiveReportBatch(
                original.payload.requestId,
                first,
                second,
                now
            )
        ) {
            store.markArchiveReportRetry(
                original.payload.requestId,
                safeNextAttemptAt(now, 60_000L),
                "split_transaction_failure"
            )
            return
        }
        // Both halves are assigned in one DB transaction before either request is sent.
        // Process both even if the first is deferred, so the second never remains sending.
        processBatch(store, sender, ArchiveReportOutboxBatch(first, original.attemptCount), splitDepth + 1)
        processBatch(store, sender, ArchiveReportOutboxBatch(second, original.attemptCount), splitDepth + 1)
    }

    /** Schedules the retry work for the outbox's next due row; false when nothing is due. */
    private suspend fun scheduleNextDue(store: ClassicStore): Boolean {
        val next = store.archiveReportNextAttemptAt() ?: return false
        if (next == Long.MAX_VALUE) return false
        enqueueRetry(applicationContext, next, calledFromRetryWork = RETRY_WORK_TAG in tags)
        return true
    }

    companion object {
        private const val TAG = "ArchiveReportWorker"
        private const val WORK_TAG = "archive_report_upload"
        private const val DELAYED_WORK_NAME = "archive_report_delayed"
        private const val URGENT_WORK_NAME = "archive_report_urgent"
        private const val STARTUP_WORK_NAME = "archive_report_startup"
        private const val RETRY_WORK_NAME = "archive_report_retry"
        private const val RETRY_WORK_TAG = "archive_report_retry_work"
        private const val MAX_BATCHES_PER_RUN = 8
        /**
         * Same limit as the history refresh. The outbox is kept; the next app start or thread view enqueues a run
         * that takes it (this worker has no periodic run).
         */
        internal const val MAX_RETRY_ATTEMPTS = 3
        private const val MAX_SPLIT_DEPTH = 5

        fun enqueueAfterView(context: Context, sendableCount: Int) {
            enqueue(
                context = context,
                uniqueName = if (sendableCount >= 20) URGENT_WORK_NAME else DELAYED_WORK_NAME,
                delayMillis = if (sendableCount >= 20) 0L else ARCHIVE_REPORT_SEND_DELAY_MILLIS,
                policy = ExistingWorkPolicy.KEEP
            )
        }

        fun enqueueStartup(context: Context) {
            enqueue(context, STARTUP_WORK_NAME, 0L, ExistingWorkPolicy.KEEP)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelAllWorkByTag(WORK_TAG)
        }

        private suspend fun enqueueRetry(context: Context, nextAttemptAt: Long, calledFromRetryWork: Boolean) {
            val retryWorkRunning = !calledFromRetryWork && runSuspendCatchingPreservingCancellation {
                WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(RETRY_WORK_NAME).first()
                    .any { it.state == WorkInfo.State.RUNNING }
            }.getOrDefault(false)
            enqueueAwaitingRegistration(
                context,
                RETRY_WORK_NAME,
                (nextAttemptAt - System.currentTimeMillis()).coerceAtLeast(0L),
                archiveReportRetryWorkPolicy(calledFromRetryWork, retryWorkRunning),
                extraTag = RETRY_WORK_TAG
            )
        }

        private fun enqueue(
            context: Context,
            uniqueName: String,
            delayMillis: Long,
            policy: ExistingWorkPolicy,
            extraTag: String? = null
        ) {
            val request = OneTimeWorkRequestBuilder<ArchiveReportWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .addTag(WORK_TAG)
                .apply { extraTag?.let(::addTag) }
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(uniqueName, policy, request)
        }

        /** As [enqueue], and waits until WorkManager has stored the request; a failure to store it throws. */
        private suspend fun enqueueAwaitingRegistration(
            context: Context,
            uniqueName: String,
            delayMillis: Long,
            policy: ExistingWorkPolicy,
            extraTag: String? = null
        ) {
            val request = OneTimeWorkRequestBuilder<ArchiveReportWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .addTag(WORK_TAG)
                .apply { extraTag?.let(::addTag) }
                .build()
            awaitArchiveReportWorkRegistered(WorkManager.getInstance(context).enqueueUniqueWork(uniqueName, policy, request))
        }
    }
}

/**
 * Policy for the single retry work, whose delay is always computed from the outbox's
 * earliest due row. Appending to a pending retry (the old policy) chained the new
 * delay behind the old one, and behind its backoff, so the waits added up. The new
 * wake-up replaces the pending one instead; only a retry that another run finds
 * running is appended to, so its batches are not cancelled midway (it then replaces
 * that follower when it schedules its own next run).
 */
internal fun archiveReportRetryWorkPolicy(
    calledFromRetryWork: Boolean,
    retryWorkRunning: Boolean
): ExistingWorkPolicy =
    if (!calledFromRetryWork && retryWorkRunning) ExistingWorkPolicy.APPEND_OR_REPLACE
    else ExistingWorkPolicy.REPLACE

/** Waits for WorkManager to store an enqueued request (audit 58); throws when it could not. */
internal suspend fun awaitArchiveReportWorkRegistered(operation: androidx.work.Operation) {
    operation.await()
}

/**
 * The end of a run whose batches were all finalized: success once the next run is registered (or nothing is due),
 * otherwise a retry within the run limit, as when the run itself failed (audit 58: a run that ended as success
 * without its follow-up registered left the outbox waiting for the next app start).
 */
internal suspend fun archiveReportFinishRun(
    runAttemptCount: Int,
    scheduleNext: suspend () -> Boolean
): androidx.work.ListenableWorker.Result = try {
    val _ = scheduleNext()
    androidx.work.ListenableWorker.Result.success()
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (_: Exception) {
    archiveReportRetryOrGiveUp(runAttemptCount)
}

internal data class ArchiveReportHttpResult(
    val status: Int,
    val response: ArchiveReportResponse?,
    val retryAfterMillis: Long?,
    /** When the response arrived: a relative Retry-After counts from here, not from the request (audit 57). */
    val respondedAtMillis: Long = 0L
)

internal class ArchiveReportSender(
    private val client: FutachaHttp,
    private val endpoint: String = ARCHIVE_REPORT_ENDPOINT,
    private val allowTestEndpoint: Boolean = false,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** [nowEpochMillis] is when the request starts; the response time is read again when it arrives. */
    suspend fun send(payload: ArchiveReportPayload, nowEpochMillis: Long): ArchiveReportHttpResult {
        check(
            allowTestEndpoint ||
                (endpoint == ARCHIVE_REPORT_ENDPOINT && endpoint.startsWith("https://api.inqueuet.com/"))
        ) {
            "Untrusted archive report endpoint"
        }
        // Streamed: the body is read with a bound inside the call (10-9: on the port, was Ktor's preparePost).
        return readResponseBody {
            withTimeout(ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS) {
                client.execute(HttpRequestSpec(
                    method = HttpMethodName.POST,
                    url = endpoint,
                    headers = listOf("Accept" to JSON_CONTENT_TYPE, "User-Agent" to "Futacha/5"),
                    body = HttpBodySpec.Bytes(payload.bytes, JSON_CONTENT_TYPE),
                )) { response ->
                    val bytes = response.readArchiveReportResponseBytes()
                    val decoded = bytes?.let { body ->
                        runCatching { json.decodeFromString<ArchiveReportResponse>(body.decodeToString()) }.getOrNull()
                    }
                    val respondedAt = maxOf(nowMillis(), nowEpochMillis)
                    val retryAfter = parseRetryAfterMillis(response.headers["Retry-After"], respondedAt)
                        ?: decoded?.retryAfterSeconds?.coerceIn(0L, MAX_SERVER_RETRY_SECONDS)?.times(1_000L)
                    ArchiveReportHttpResult(response.status, decoded, retryAfter, respondedAt)
                }
            }
        }
    }

    /** The body, or null when it is larger than [ARCHIVE_REPORT_MAX_RESPONSE_BYTES] (declared or read). */
    private suspend fun HttpResponseView.readArchiveReportResponseBytes(): ByteArray? =
        withTimeout(ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS) {
            try {
                readResponseBody { readBytesCapped(ARCHIVE_REPORT_MAX_RESPONSE_BYTES.toLong()) }
            } catch (_: ResponseTooLargeException) {
                null
            }
        }

    private fun parseRetryAfterMillis(value: String?, nowEpochMillis: Long): Long? {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return null
        raw.toLongOrNull()?.let { seconds ->
            return seconds.coerceIn(0L, MAX_SERVER_RETRY_SECONDS) * 1_000L
        }
        return runCatching {
            val epochMillis = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()
            (epochMillis - nowEpochMillis).coerceIn(0L, MAX_SERVER_RETRY_SECONDS * 1_000L)
        }.getOrNull()
    }

    private companion object {
        const val JSON_CONTENT_TYPE = "application/json"
        const val MAX_SERVER_RETRY_SECONDS = 7L * 24L * 60L * 60L
    }
}

/** No redirects and no connection retry; the report timeout for connect, read, write and the whole call. */
internal fun createArchiveReportOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    // Keeps a main-thread cancellation from closing the TLS socket there (was KTOR-9773 on the Ktor engine).
    .addInterceptor(MainThreadSafeResponseCloseInterceptor)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .readTimeout(ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .writeTimeout(ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .callTimeout(ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .build()

private fun newArchiveReportRequestId(): String = UUID.randomUUID().toString()

private fun archiveReportJitter(): Double = Random.nextDouble(0.8, 1.2)

private fun safeNextAttemptAt(now: Long, delayMillis: Long): Long = when {
    delayMillis == ARCHIVE_REPORT_CONFIG_HOLD_MILLIS -> Long.MAX_VALUE
    delayMillis <= 0L -> now
    else -> saturatingEpochAdd(now, delayMillis)
}

/**
 * Retries a few times, then gives up this run instead of retrying with backoff forever. Giving up ends as success,
 * not failure: a run appended behind this one (APPEND_OR_REPLACE while a retry runs) would otherwise fail with it
 * and be dropped. The rows stay in the outbox either way.
 */
internal fun archiveReportRetryOrGiveUp(runAttemptCount: Int): androidx.work.ListenableWorker.Result =
    if (runAttemptCount < ArchiveReportWorker.MAX_RETRY_ATTEMPTS) androidx.work.ListenableWorker.Result.retry()
    else androidx.work.ListenableWorker.Result.success()
