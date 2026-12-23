package com.valoser.futacha

import com.valoser.futacha.shared.watch.encodeWatchTitlesHiddenPayload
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
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit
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

    /** The last number given out (0 before the first). */
    fun current(): Long = counter.get()
}

/**
 * This phone process's place among the phone's processes, with no clock anyone sets: the boot count, then the process's
 * start on the clock since boot (milliseconds, 40 bits: 34 years). 0 when either is unknown: the watch then orders
 * this process's updates as before. A phone reset restarts the boot count; pairing the watch with it again resets the
 * watch, so the watch starts with no order to compare against.
 */
internal fun watchSessionOrder(bootCount: Int, processStartElapsedMillis: Long): Long =
    if (bootCount < 0 || bootCount >= (1 shl 22) || processStartElapsedMillis < 0L) 0L
    else (bootCount.toLong() shl 40) or (processStartElapsedMillis and ((1L shl 40) - 1))

/**
 * The read-aloud order a snapshot's statuses are at least as new as: read before the statuses are read, so the statuses
 * are never older than the order says. Null before the first update (nothing to lay over it) or without a place.
 */
internal fun watchReadAloudOrderNow(
    sessionOrder: Long,
    sequenceSource: WatchReadAloudSequenceSource = watchReadAloudSequenceSource
): WatchReadAloudOrder? = sequenceSource.current().takeIf { it > 0L && sessionOrder > 0L }
    ?.let { WatchReadAloudOrder(sessionOrder, sequenceSource.sessionId, it) }

internal val watchReadAloudSequenceSource = WatchReadAloudSequenceSource(
    sessionId = ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE)
)

internal fun buildWatchReadAloudStatusUpdate(
    status: WatchReadAloudStatus?,
    nowMillis: Long,
    sessionOrder: Long,
    sequenceSource: WatchReadAloudSequenceSource = watchReadAloudSequenceSource
): WatchReadAloudStatusUpdate = WatchReadAloudStatusUpdate(
    status = status,
    updatedAtMillis = nowMillis,
    sessionId = sequenceSource.sessionId,
    sequence = sequenceSource.next(),
    sessionOrder = sessionOrder,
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
    sessionOrder: Long,
    sequenceSource: WatchReadAloudSequenceSource = watchSnapshotSequenceSource
): WatchSnapshot = copy(sessionId = sequenceSource.sessionId, sequence = sequenceSource.next(), sessionOrder = sessionOrder)

/**
 * Where this phone stands among its snapshots now ([WatchSnapshot.madeOrder]), for the lock word: read after the lock
 * was set, so every snapshot numbered after it was built with the lock set (its titles are left out when it is sent) or
 * after the lock was taken off. Null without a place for this process ([watchSessionOrder] 0).
 */
internal fun watchSnapshotOrderNow(
    sessionOrder: Long,
    sequenceSource: WatchReadAloudSequenceSource = watchSnapshotSequenceSource
): WatchReadAloudOrder? = if (sessionOrder > 0L) WatchReadAloudOrder(sessionOrder, sequenceSource.sessionId, sequenceSource.current()) else null

/**
 * The lock word for one watch: the ordered form only to a watch that declared it reads it ([readsOrdered]); an older one
 * drops it and would keep its titles, so it gets the decimal form.
 */
internal fun watchTitlesHiddenPayloadFor(phoneMillis: Long, order: WatchReadAloudOrder?, readsOrdered: Boolean): ByteArray =
    encodeWatchTitlesHiddenPayload(phoneMillis, order.takeIf { readsOrdered })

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
    // kotlinx-coroutines-play-services' await (Phase 14 stage 4, 11-S2). A failed or cancelled task still gives null:
    // await throws for both, and a cancellation that is not this coroutine's own is turned into null here.
    return withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
        try {
            await()
        } catch (_: kotlinx.coroutines.CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) {
            null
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

/**
 * The reachable watches as the lookup answered: [Known] (perhaps none) or [Unknown] (the lookup failed or ran out of
 * time). A failed lookup is not "no watch": a tell that must reach every watch (the titles hidden under the app lock)
 * counted it as taken by all, and was never tried again.
 */
internal sealed interface WatchNodes<out T> {
    data class Known<T>(val all: List<T>) : WatchNodes<T>
    data object Unknown : WatchNodes<Nothing>
}

/** [WatchNodes] from a lookup's answer, null when it failed or ran out of time. */
internal fun <T> watchNodesFrom(found: Collection<T>?): WatchNodes<T> =
    if (found == null) WatchNodes.Unknown else WatchNodes.Known(found.toList())

/** The nearby watches, or every one when none is nearby: for what one watch at hand is enough for (an alert, a reply). */
internal fun <T> List<T>.nearbyOrAll(isNearby: (T) -> Boolean): List<T> = filter(isNearby).ifEmpty { this }

/**
 * Sends to every reachable watch, nearby or not (one reached through the cloud shows what it was sent too), and answers
 * whether every one took it: false while the watches are [WatchNodes.Unknown], so the caller tries again. [stillWanted]
 * is read before each send (true at once when no longer wanted: nothing is left to tell).
 */
internal suspend fun <T> tellEveryWatch(nodes: WatchNodes<T>, stillWanted: () -> Boolean, send: suspend (T) -> Boolean): Boolean =
    when (nodes) {
        WatchNodes.Unknown -> false
        is WatchNodes.Known -> {
            var all = true
            for (node in nodes.all) {
                if (!stillWanted()) return true
                if (!send(node)) all = false
            }
            all
        }
    }
