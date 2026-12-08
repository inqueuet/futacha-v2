package com.valoser.futacha

import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION
import com.valoser.futacha.shared.watch.WatchPhoneStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import kotlinx.serialization.json.Json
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
