package com.valoser.futacha

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataMap
import com.valoser.futacha.shared.watch.WATCH_ALERT_KEY
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION
import com.valoser.futacha.shared.watch.WATCH_UPDATED_AT_KEY
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchPhoneStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong

internal enum class WatchRefreshRequestDecision {
    StartRefresh,
    RequestSnapshotOnly
}

internal fun resolveWatchRefreshRequestDecision(
    isRefreshInFlight: Boolean,
    lastRefreshStartedElapsedMillis: Long,
    nowElapsedMillis: Long,
    minIntervalMillis: Long
): WatchRefreshRequestDecision {
    if (isRefreshInFlight) return WatchRefreshRequestDecision.RequestSnapshotOnly
    if (lastRefreshStartedElapsedMillis <= 0L) return WatchRefreshRequestDecision.StartRefresh
    val elapsedSinceLastStart = nowElapsedMillis - lastRefreshStartedElapsedMillis
    if (elapsedSinceLastStart < 0L) return WatchRefreshRequestDecision.RequestSnapshotOnly
    return if (elapsedSinceLastStart >= minIntervalMillis.coerceAtLeast(1L)) {
        WatchRefreshRequestDecision.StartRefresh
    } else {
        WatchRefreshRequestDecision.RequestSnapshotOnly
    }
}

internal fun shouldLoadWatchPreviewThreadPages(
    includePreviewThreadPages: Boolean,
    previewSuppressedUntilElapsedMillis: Long,
    nowElapsedMillis: Long
): Boolean {
    return includePreviewThreadPages && nowElapsedMillis >= previewSuppressedUntilElapsedMillis
}

internal fun shouldSendWatchReadAloudStatusUpdate(
    status: WatchReadAloudStatus?,
    lastSentStatus: WatchReadAloudStatus?,
    lastSentElapsedMillis: Long,
    nowElapsedMillis: Long,
    minIntervalMillis: Long
): Boolean {
    if (status == null) return true
    if (lastSentStatus == null) return true
    if (!status.hasSameReadAloudSessionState(lastSentStatus)) return true
    if (lastSentElapsedMillis <= 0L) return true
    val elapsedSinceLastSend = nowElapsedMillis - lastSentElapsedMillis
    if (elapsedSinceLastSend < 0L) return false
    return elapsedSinceLastSend >= minIntervalMillis.coerceAtLeast(1L)
}

private fun WatchReadAloudStatus.hasSameReadAloudSessionState(
    other: WatchReadAloudStatus
): Boolean {
    return boardId == other.boardId &&
        boardUrl == other.boardUrl &&
        threadId == other.threadId &&
        state == other.state
}

internal enum class WatchRefreshCommandAction {
    LaunchRefresh,
    CoalesceIntoRunningRefresh
}

/**
 * A watch Refresh command never cancels a refresh that is still running.
 * Cancelling it left the replacement seeing the old in-flight state (and the
 * minimum interval) so the watch got only a snapshot and no refresh at all.
 */
internal fun resolveWatchRefreshCommandAction(isRefreshJobActive: Boolean): WatchRefreshCommandAction =
    if (isRefreshJobActive) {
        WatchRefreshCommandAction.CoalesceIntoRunningRefresh
    } else {
        WatchRefreshCommandAction.LaunchRefresh
    }

/**
 * The reply to a watch snapshot request: the phone clock (echoing the watch clock the request
 * carried, so the watch can learn its clock offset) and whether this mode serves the watch.
 */
internal fun buildWatchPhoneStatusPayload(
    phoneNowMillis: Long,
    watchSentAtMillis: Long,
    isSupported: Boolean,
    droppedCommand: Boolean = false
): ByteArray = Json.encodeToString(
    WatchPhoneStatus.serializer(),
    WatchPhoneStatus(
        phoneNowMillis = phoneNowMillis,
        watchSentAtMillis = watchSentAtMillis,
        isSupported = isSupported,
        droppedCommand = droppedCommand,
        protocolVersion = WATCH_PROTOCOL_VERSION
    )
).encodeToByteArray()

/**
 * Whether a request came from a watch app older than Phase 9 (it declares no v2 capability).
 * [v2WatchNodeIds] is null when the lookup failed; the watch is then given the benefit of the doubt.
 */
internal fun isOutdatedWatchRequest(sourceNodeId: String?, v2WatchNodeIds: Set<String>?): Boolean =
    !sourceNodeId.isNullOrBlank() && v2WatchNodeIds != null && sourceNodeId !in v2WatchNodeIds

private val declaredVersionJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/**
 * The protocol version a watch message declares in its payload (audit 1). A v2 watch says so in
 * every request and command, so a freshly installed one is not taken for an older build while its
 * capability is still propagating. 1 when nothing is declared (older builds never declare).
 */
internal fun declaredWatchProtocolVersion(route: PhoneWatchRoute, payload: ByteArray): Int = when (route) {
    PhoneWatchRoute.RequestSnapshot ->
        com.valoser.futacha.shared.watch.decodeWatchClockRequestProtocolVersion(payload)
    PhoneWatchRoute.Command ->
        if (payload.isEmpty() || payload.size > 4 * 1024) 1
        else runCatching {
            declaredVersionJson.decodeFromString(
                com.valoser.futacha.shared.watch.WatchCommand.serializer(),
                payload.decodeToString()
            ).protocolVersion
        }.getOrDefault(1)
    else -> 1
}

/**
 * Numbers read-aloud status updates for the watch: a per-process [sessionId] and a
 * monotonic sequence, so the watch can order them without trusting either device's
 * clock (the watch's learned clock offset may not be calibrated yet).
 */
internal class WatchReadAloudSequenceSource(val sessionId: Long) {
    private val counter = AtomicLong(0L)

    fun next(): Long = counter.incrementAndGet()
}

internal val watchReadAloudSequenceSource = WatchReadAloudSequenceSource(
    sessionId = ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE)
)

internal fun buildWatchReadAloudStatusUpdate(
    status: WatchReadAloudStatus?,
    nowMillis: Long,
    sequenceSource: WatchReadAloudSequenceSource = watchReadAloudSequenceSource
): WatchReadAloudStatusUpdate = WatchReadAloudStatusUpdate(
    status = status,
    updatedAtMillis = nowMillis,
    sessionId = sequenceSource.sessionId,
    sequence = sequenceSource.next()
)

/**
 * Numbers snapshots for the watch the same way (12-7 (a)): a per-process session and a monotonic sequence, so a late
 * older snapshot is refused without trusting either clock. A new process starts a new session; the watch then
 * compares generatedAtMillis as before.
 */
internal val watchSnapshotSequenceSource = WatchReadAloudSequenceSource(
    sessionId = ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE)
)

internal fun WatchSnapshot.withWatchSendOrder(
    sequenceSource: WatchReadAloudSequenceSource = watchSnapshotSequenceSource
): WatchSnapshot = copy(sessionId = sequenceSource.sessionId, sequence = sequenceSource.next())

/** The largest watch alert message this phone sends; the watch drops a bigger one (its listener has the same cap). */
internal const val WATCH_ALERT_PAYLOAD_MAX_BYTES = 8 * 1024

/**
 * The watch alert message: a DataMap with the alert's JSON and its time. Over [WATCH_ALERT_PAYLOAD_MAX_BYTES] the titles
 * are cut, then matches dropped, instead of sending nothing (audit 08); null when even one shortened match is too large.
 */
internal fun fittedWatchAlertPayload(detected: WatchAlert, json: Json): ByteArray? {
    fun payloadOf(alert: WatchAlert): ByteArray = DataMap().apply {
        putString(WATCH_ALERT_KEY, json.encodeToString(WatchAlert.serializer(), alert))
        putLong(WATCH_UPDATED_AT_KEY, alert.detectedAtMillis)
    }.toByteArray()
    val alert = com.valoser.futacha.shared.watch.fitWatchAlertWithinPayload(detected, WATCH_ALERT_PAYLOAD_MAX_BYTES) {
        payloadOf(it).size
    } ?: return null
    return payloadOf(alert)
}

/** How long a send to the watch (snapshot, read-aloud status, alert) is waited for (Phase 14 3-5 pins it). */
internal const val WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS = 10_000L

/** How long the listener waits for the v2 watch capability lookup before serving the watch as before. */
internal const val WATCH_CAPABILITY_LOOKUP_TIMEOUT_MILLIS = 3_000L

/**
 * The task's result, or null when it fails or does not end within [timeoutMillis] (at least 1 ms). A result that comes
 * after the limit, or after the caller was cancelled, is dropped.
 */
internal suspend fun <T> Task<T>.awaitOrNull(timeoutMillis: Long): T? {
    return withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
        suspendCancellableCoroutine { continuation ->
            val continuationRef = AtomicReference<CancellableContinuation<T?>?>(continuation)
            continuation.invokeOnCancellation {
                continuationRef.set(null)
            }
            addOnCompleteListener { task ->
                val activeContinuation = continuationRef.getAndSet(null) ?: return@addOnCompleteListener
                if (!activeContinuation.isActive) return@addOnCompleteListener
                activeContinuation.resume(
                    if (task.isSuccessful) task.result else null
                )
            }
        }
    }
}

/**
 * The ids of the nodes in [lookup] (the v2 watch capability), or null when the lookup fails or does not end within
 * [timeoutMillis]; a null set means "unknown", so a watch is then served as before (isOutdatedWatchRequest). Blocks:
 * called on the listener's binder thread.
 */
internal fun v2WatchNodeIdsWithin(lookup: Task<CapabilityInfo>, timeoutMillis: Long = WATCH_CAPABILITY_LOOKUP_TIMEOUT_MILLIS): Set<String>? =
    runCatching {
        Tasks.await(lookup, timeoutMillis, TimeUnit.MILLISECONDS).nodes.mapTo(mutableSetOf()) { it.id }
    }.getOrNull()
