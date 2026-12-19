package com.valoser.futacha.shared.classic

import okio.ByteString.Companion.toByteString

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.util.saturatingEpochSubtract

const val ARCHIVE_REPORT_API_BASE_URL = "https://api.inqueuet.com"
const val ARCHIVE_REPORT_ENDPOINT = "$ARCHIVE_REPORT_API_BASE_URL/api/v1/viewed-threads"
const val ARCHIVE_REPORT_PROTOCOL_VERSION = 1
const val ARCHIVE_REPORT_MAX_BATCH_SIZE = 20
const val ARCHIVE_REPORT_MAX_BODY_BYTES = 8_192
const val ARCHIVE_REPORT_MAX_URL_BYTES = 2_048
const val ARCHIVE_REPORT_SEND_DELAY_MILLIS = 15_000L
const val ARCHIVE_REPORT_RETENTION_MILLIS = 30L * 24L * 60L * 60L * 1_000L
const val ARCHIVE_REPORT_SENDING_STALE_MILLIS = 10L * 60L * 1_000L
const val ARCHIVE_REPORT_MAX_ROWS = 5_000
/** Background-only maintenance starts before the hard cap and deletes at most one small batch. */
const val ARCHIVE_REPORT_MAINTENANCE_START_ROWS = 4_500
const val ARCHIVE_REPORT_MAINTENANCE_TARGET_ROWS = 4_000
const val ARCHIVE_REPORT_MAINTENANCE_BATCH_ROWS = 100
const val ARCHIVE_REPORT_MAX_RESPONSE_BYTES = 65_536
const val ARCHIVE_REPORT_HTTP_TIMEOUT_MILLIS = 10_000L
const val ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY = "compat.archive_report.enabled"
const val ARCHIVE_REPORT_CONFIG_HOLD_MILLIS = Long.MAX_VALUE

fun archiveReportStaleCutoffEpochMillis(nowEpochMillis: Long): Long =
    saturatingEpochSubtract(nowEpochMillis, ARCHIVE_REPORT_SENDING_STALE_MILLIS)

private val archiveReportAllowedTargets = setOf(
    "may/layout",
    "img/b",
    "may/b",
    "may/id",
    "may/39",
    "may/26",
    "may/40"
)
private val archiveThreadPathRegex = Regex("^/([a-z0-9]+)/res/([0-9]+)\\.htm$", RegexOption.IGNORE_CASE)
private val archiveAuthorityRegex = Regex("^[^/?#]+://([^/?#]+)", RegexOption.IGNORE_CASE)
private val archiveHostRegex = Regex("^([a-z0-9]+)\\.2chan\\.net$", RegexOption.IGNORE_CASE)

data class NormalizedArchiveThread(
    val threadId: String,
    val url: String
)

/** Strict normalization for the seven production targets in client.txt §3/§5. */
fun normalizeArchiveReportThreadUrl(rawUrl: String): NormalizedArchiveThread? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || '%' in trimmed.substringBefore('?').substringBefore('#')) return null
    val authority = archiveAuthorityRegex.find(trimmed)?.groupValues?.getOrNull(1) ?: return null
    if ('@' in authority || ':' in authority) return null // Explicit userinfo or port, including :443.

    val withoutFragment = trimmed.substringBefore('#')
    val withoutQuery = withoutFragment.substringBefore('?')
    val schemeSeparator = withoutQuery.indexOf("://")
    if (schemeSeparator <= 0) return null
    val scheme = withoutQuery.substring(0, schemeSeparator)
    if (!scheme.equals("http", true) && !scheme.equals("https", true)) return null
    val afterScheme = withoutQuery.substring(schemeSeparator + 3)
    val slash = afterScheme.indexOf('/')
    if (slash <= 0) return null
    val host = afterScheme.substring(0, slash).lowercase()
    val server = archiveHostRegex.matchEntire(host)?.groupValues?.getOrNull(1)?.lowercase() ?: return null
    val normalizedPath = afterScheme.substring(slash).replace(Regex("/{2,}"), "/")
    val pathMatch = archiveThreadPathRegex.matchEntire(normalizedPath) ?: return null
    val board = pathMatch.groupValues[1].lowercase()
    val threadNo = pathMatch.groupValues[2]
    if ("$server/$board" !in archiveReportAllowedTargets) return null
    val normalizedUrl = "https://$host/$board/res/$threadNo.htm"
    if (normalizedUrl.encodeToByteArray().size > ARCHIVE_REPORT_MAX_URL_BYTES) return null
    return NormalizedArchiveThread("$server/$board/$threadNo", normalizedUrl)
}

@Serializable
data class ArchiveReportRequest(
    @SerialName("protocol_version") val protocolVersion: Int = ARCHIVE_REPORT_PROTOCOL_VERSION,
    @SerialName("request_id") val requestId: String,
    val threads: List<String>
)

data class ArchiveReportPayload(
    val requestId: String,
    val threadIds: List<String>,
    val urls: List<String>,
    val bytes: ByteArray,
    val sha256: String
)

data class ArchiveReportEnqueueResult(
    val inserted: Boolean,
    /** Rows waiting to be sent, due or not: the host is told whenever some wait. */
    val sendableCount: Int,
    val droppedForCapacity: Boolean = false,
    /** Rows a run started now could send (audit 56): what the urgent send at 20 counts. */
    val dueCount: Int = 0
)

/**
 * The archive reports' switch as the store had it "ON" when a view or a run started (CLAUDE.md, asynchronous 3). A
 * thread is noted, and a batch is sent, only while this is still the switch's current ticket: turning the switch off,
 * off and on again, or erasing the reports in between makes it stale, so a view or a run begun before cannot note or
 * send after. Only the store makes one ([ClassicStore.archiveReportTicket]).
 */
class ArchiveReportTicket internal constructor(internal val generation: Long)

data class ArchiveReportOutboxBatch(
    val payload: ArchiveReportPayload,
    val attemptCount: Int
)

data class ArchiveReportOutboxStats(
    val total: Int,
    val pendingOrRetry: Int
)

@Serializable
data class ArchiveReportResponse(
    val accepted: Boolean? = null,
    val received: Int? = null,
    val reason: String? = null,
    @SerialName("retry_after_seconds") val retryAfterSeconds: Long? = null
)

sealed interface ArchiveReportDisposition {
    data object Accepted : ArchiveReportDisposition
    data object Split : ArchiveReportDisposition
    data class Retry(val delayMillis: Long, val errorCode: String) : ArchiveReportDisposition
    data class Abandon(val errorCode: String) : ArchiveReportDisposition
    /** Long.MAX_VALUE means that a corrected app build must explicitly release the batch. */
    data class Hold(val delayMillis: Long, val errorCode: String) : ArchiveReportDisposition
}

private val archiveReportJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

fun buildArchiveReportPayload(
    requestId: String,
    rows: List<NormalizedArchiveThread>,
    maxCount: Int = ARCHIVE_REPORT_MAX_BATCH_SIZE,
    maxBodyBytes: Int = ARCHIVE_REPORT_MAX_BODY_BYTES
): ArchiveReportPayload? {
    if (!requestId.matches(Regex("^[A-Za-z0-9][A-Za-z0-9_-]{7,127}$"))) return null
    val sorted = rows.distinctBy(NormalizedArchiveThread::threadId)
        .sortedBy(NormalizedArchiveThread::threadId)
    if (sorted.isEmpty()) return null
    var accepted = emptyList<NormalizedArchiveThread>()
    for (candidate in sorted.take(maxCount.coerceIn(1, ARCHIVE_REPORT_MAX_BATCH_SIZE))) {
        val next = accepted + candidate
        val bytes = archiveReportJson.encodeToString(
            ArchiveReportRequest(requestId = requestId, threads = next.map(NormalizedArchiveThread::url))
        ).encodeToByteArray()
        if (bytes.size > maxBodyBytes) break
        accepted = next
    }
    if (accepted.isEmpty()) return null
    val bytes = archiveReportJson.encodeToString(
        ArchiveReportRequest(requestId = requestId, threads = accepted.map(NormalizedArchiveThread::url))
    ).encodeToByteArray()
    return ArchiveReportPayload(
        requestId = requestId,
        threadIds = accepted.map(NormalizedArchiveThread::threadId),
        urls = accepted.map(NormalizedArchiveThread::url),
        bytes = bytes,
        sha256 = archiveSha256(bytes)
    )
}

/** Shortest wait after a server-requested retry (429/5xx with Retry-After). */
internal const val ARCHIVE_REPORT_MIN_RETRY_AFTER_MILLIS = 60_000L

fun archiveReportRetryDelayMillis(attemptCountAfterFailure: Int, jitterFactor: Double): Long {
    val base = when (attemptCountAfterFailure.coerceAtLeast(1)) {
        1 -> 60_000L
        2 -> 5L * 60_000L
        3 -> 15L * 60_000L
        4 -> 60L * 60_000L
        else -> 6L * 60L * 60_000L
    }
    return (base * jitterFactor.coerceIn(0.8, 1.2)).toLong()
}

/** HTTP policy from client.txt section 9. Response text is never persisted in errorCode. */
fun classifyArchiveReportResponse(
    status: Int,
    response: ArchiveReportResponse?,
    retryAfterMillis: Long?,
    previousAttemptCount: Int,
    jitterFactor: Double = 1.0
): ArchiveReportDisposition {
    val reason = response?.reason.archiveReportSafeReason()
    val errorCode = "http_$status:$reason"
    fun retry(): ArchiveReportDisposition.Retry {
        val backoff = archiveReportRetryDelayMillis(nextArchiveReportAttempt(previousAttemptCount), jitterFactor)
        // Retry-After can only lengthen the wait: "0" (or a short value) on a
        // 429/5xx would otherwise resend immediately, attempt after attempt.
        val delayMillis = if (retryAfterMillis == null) {
            backoff
        } else {
            maxOf(retryAfterMillis, backoff, ARCHIVE_REPORT_MIN_RETRY_AFTER_MILLIS)
        }
        return ArchiveReportDisposition.Retry(delayMillis = delayMillis, errorCode = errorCode)
    }
    return when {
        status == 200 || status == 202 -> when {
            response?.accepted == true -> ArchiveReportDisposition.Accepted
            previousAttemptCount == 0 -> retry()
            else -> ArchiveReportDisposition.Hold(ARCHIVE_REPORT_CONFIG_HOLD_MILLIS, "invalid_success_response")
        }
        status in 300..399 -> ArchiveReportDisposition.Hold(ARCHIVE_REPORT_CONFIG_HOLD_MILLIS, errorCode)
        status == 400 && response?.reason == "invalid_thread_url" -> ArchiveReportDisposition.Split
        status == 400 -> ArchiveReportDisposition.Hold(ARCHIVE_REPORT_CONFIG_HOLD_MILLIS, errorCode)
        status == 401 || status == 403 ->
            ArchiveReportDisposition.Hold(24L * 60L * 60L * 1_000L, errorCode)
        status == 404 || status == 405 || status == 415 ->
            ArchiveReportDisposition.Hold(ARCHIVE_REPORT_CONFIG_HOLD_MILLIS, errorCode)
        status == 408 -> retry()
        status == 413 -> ArchiveReportDisposition.Split
        status == 429 -> retry()
        status in 500..599 -> retry()
        status in 200..299 -> ArchiveReportDisposition.Hold(ARCHIVE_REPORT_CONFIG_HOLD_MILLIS, errorCode)
        status in 400..499 -> ArchiveReportDisposition.Hold(ARCHIVE_REPORT_CONFIG_HOLD_MILLIS, errorCode)
        else -> retry()
    }
}

fun archiveReportNetworkFailureDisposition(
    previousAttemptCount: Int,
    jitterFactor: Double = 1.0,
    errorCode: String = "network_failure"
): ArchiveReportDisposition.Retry = ArchiveReportDisposition.Retry(
    archiveReportRetryDelayMillis(nextArchiveReportAttempt(previousAttemptCount), jitterFactor),
    errorCode.archiveReportSafeReason()
)

private fun nextArchiveReportAttempt(previousAttemptCount: Int): Int = when {
    previousAttemptCount < 0 -> 1
    previousAttemptCount == Int.MAX_VALUE -> Int.MAX_VALUE
    else -> previousAttemptCount + 1
}

private fun String?.archiveReportSafeReason(): String =
    this?.takeIf { it.matches(Regex("^[a-z0-9_]{1,64}$")) } ?: "unknown"

/** Phase 14 stage 4 (11-S5): okio's SHA-256 (the hand-written one gave the same values, HashOutputPinTest). */
internal fun archiveSha256(bytes: ByteArray): String = bytes.toByteString().sha256().hex()
