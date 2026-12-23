package com.valoser.futacha.shared.watch

import kotlinx.serialization.Serializable

const val WATCH_SNAPSHOT_PATH = "/futacha/watch_snapshot"
const val WATCH_SNAPSHOT_ACK_PATH = "/futacha/watch_snapshot_ack"
const val WATCH_REQUEST_SNAPSHOT_PATH = "/futacha/request_snapshot"
const val WATCH_COMMAND_PATH = "/futacha/command"
const val WATCH_READ_ALOUD_STATUS_PATH = "/futacha/read_aloud_status"
const val WATCH_ALERT_PATH = "/futacha/watch_alert"
/**
 * Watch to phone message: the watch shows its own alert for [WatchAlert.alertId] (the payload, UTF-8). Sent only once
 * the system shows the alert, not when it took the post: the phone keeps its own alert off the watch only while every
 * watch it sent to says so. An older watch app never sends it, and the phone's alert is bridged to it as well.
 */
const val WATCH_ALERT_SHOWN_PATH = "/futacha/watch_alert_shown"
/**
 * Phone to watch message: the app lock is set, so the watch's alerts detected up to the phone clock in the payload
 * (decimal milliseconds, UTF-8) show no boards or titles: those shown become count-only, and one arriving later is
 * posted count-only. A newer alert (detected after it) means the lock was taken off since. A watch that declares
 * [WATCH_LOCK_ORDER_CAPABILITY] is sent the ordered form instead ([WatchTitlesHiddenWord]).
 */
const val WATCH_TITLES_HIDDEN_PATH = "/futacha/titles_hidden"
/** The decimal form an older watch reads (it drops anything longer, or not a number). */
const val WATCH_TITLES_HIDDEN_MAX_BYTES = 32
/** The ordered form ([encodeWatchTitlesHiddenPayload]), sent only to a watch that declares [WATCH_LOCK_ORDER_CAPABILITY]. */
const val WATCH_TITLES_HIDDEN_ORDERED_MAX_BYTES = 96
/**
 * Capability a watch declares when it reads the ordered form of [WATCH_TITLES_HIDDEN_PATH]: the phone sends that form only
 * to such a watch (an older one would drop it and keep its titles), and the decimal form to every other.
 */
const val WATCH_LOCK_ORDER_CAPABILITY = "futacha_watch_lock_order"

/**
 * The phone's word that its app lock is set: its clock then ([phoneMillis]) and, in the ordered form, where it stood among
 * its snapshots then ([order], read after the lock was set, so a snapshot made after it was made under the lock or after
 * the lock was taken off). [order] is null in the decimal form (an older phone, or a watch the phone does not know reads
 * the ordered form): the watch then has nothing but the clock to go by.
 */
data class WatchTitlesHiddenWord(val phoneMillis: Long, val order: WatchReadAloudOrder?)

/** "millis" when [order] is null, else "millis;sessionOrder;sessionId;sequence" (UTF-8). */
fun encodeWatchTitlesHiddenPayload(phoneMillis: Long, order: WatchReadAloudOrder?): ByteArray =
    (if (order == null) "$phoneMillis" else "$phoneMillis;${order.sessionOrder};${order.sessionId};${order.sequence}")
        .encodeToByteArray()

/** Either form; null when it is neither (or too long). An order that cannot be compared counts as none. */
fun decodeWatchTitlesHiddenPayload(payload: ByteArray): WatchTitlesHiddenWord? {
    if (payload.isEmpty() || payload.size > WATCH_TITLES_HIDDEN_ORDERED_MAX_BYTES) return null
    val parts = payload.decodeToString().split(';')
    val millis = parts[0].toLongOrNull() ?: return null
    return when (parts.size) {
        1 -> WatchTitlesHiddenWord(millis, null)
        4 -> {
            val numbers = parts.drop(1).map { it.toLongOrNull() ?: return null }
            val order = WatchReadAloudOrder(numbers[0], numbers[1], numbers[2])
                .takeIf { it.sessionOrder > 0L && it.sessionId != 0L && it.sequence >= 0L }
            WatchTitlesHiddenWord(millis, order)
        }
        else -> null
    }
}

/** An alert id is a UUID (36 bytes); anything longer is not one. */
const val WATCH_ALERT_ID_MAX_BYTES = 64
/**
 * Phone to watch message. Answers a snapshot request with the phone clock (so the watch can
 * estimate its own clock offset) and tells the watch when the phone cannot serve it.
 */
const val WATCH_PHONE_STATUS_PATH = "/futacha/phone_status"
/** The Data Layer protocol this build speaks (Phase 9, 9-1). Older builds had no number (1). */
const val WATCH_PROTOCOL_VERSION = 2
/** Long key in the snapshot DataMap; an older phone does not write it. */
const val WATCH_PROTOCOL_VERSION_KEY = "protocolVersion"
/** Capability the phone app declares in res/values/wear.xml. Older builds declare none. */
const val WATCH_PHONE_CAPABILITY = "futacha_phone_v2"
/** Capability the watch app declares in res/values/wear.xml. Older builds declare none. */
const val WATCH_WATCH_CAPABILITY = "futacha_watch_v2"
const val WATCH_SNAPSHOT_KEY = "snapshot"
const val WATCH_SNAPSHOT_ACK_KEY = "snapshotAck"
const val WATCH_COMMAND_KEY = "command"
const val WATCH_READ_ALOUD_STATUS_KEY = "readAloudStatus"
const val WATCH_ALERT_KEY = "watchAlert"
const val WATCH_UPDATED_AT_KEY = "updatedAtMillis"
const val WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS = 10 * 60 * 1000L
const val WATCH_SNAPSHOT_STALE_AGE_MILLIS = 30 * 60 * 1000L
const val WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS = 5 * 60 * 1000L
/** A clock sample is only trusted when the request/response round trip was this quick. */
const val WATCH_CLOCK_MAX_ROUND_TRIP_MILLIS = 10_000L
/** The learned offset is dropped after this long (the watch clock may have been changed). */
const val WATCH_CLOCK_OFFSET_MAX_AGE_MILLIS = 6 * 60 * 60 * 1000L
const val WATCH_SNAPSHOT_MAX_BOARDS = 80
const val WATCH_SNAPSHOT_MAX_THREADS = 20
const val WATCH_SNAPSHOT_MAX_WATCH_WORDS = 50
const val WATCH_SNAPSHOT_MAX_PREVIEW_POSTS_PER_THREAD = 5

/** Before the watch knows the phone clock, a stored snapshot is taken as broken only this far ahead (audit 04). */
const val WATCH_SNAPSHOT_UNCALIBRATED_MAX_SKEW_MILLIS = 24 * 60 * 60_000L

/**
 * [tolerateIncomingClockSkew] is for a watch that has not learned the phone clock offset (see
 * [estimateWatchClockOffsetMillis]): a watch clock more than the allowed skew behind the phone
 * made every snapshot look "from the future" and rejected all of them for good. Ordering is still
 * enforced against the stored snapshot.
 */
fun shouldAcceptWatchSnapshot(
    currentGeneratedAtMillis: Long?,
    incomingGeneratedAtMillis: Long,
    nowMillis: Long,
    maxFutureSkewMillis: Long = WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS,
    tolerateIncomingClockSkew: Boolean = false
): Boolean {
    if (nowMillis < 0L || maxFutureSkewMillis < 0L || incomingGeneratedAtMillis <= 0L) {
        return false
    }
    val latestPlausibleMillis = if (nowMillis > Long.MAX_VALUE - maxFutureSkewMillis) {
        Long.MAX_VALUE
    } else {
        nowMillis + maxFutureSkewMillis
    }
    if (tolerateIncomingClockSkew) {
        // Without a trustworthy clock only the stored snapshot's order can be checked, so an
        // out-of-order older snapshot is taken only when the stored one is itself implausible. That
        // is judged with a day's margin, not the skew allowed to a calibrated clock (audit 04): a
        // watch more than five minutes behind found every stored snapshot implausible and took any
        // older one that arrived late from the same phone.
        val latestUncalibratedPlausibleMillis = if (nowMillis > Long.MAX_VALUE - WATCH_SNAPSHOT_UNCALIBRATED_MAX_SKEW_MILLIS) {
            Long.MAX_VALUE
        } else {
            nowMillis + WATCH_SNAPSHOT_UNCALIBRATED_MAX_SKEW_MILLIS
        }
        return currentGeneratedAtMillis == null ||
            currentGeneratedAtMillis <= 0L ||
            currentGeneratedAtMillis > latestUncalibratedPlausibleMillis ||
            incomingGeneratedAtMillis >= currentGeneratedAtMillis
    }
    if (incomingGeneratedAtMillis > latestPlausibleMillis) {
        return false
    }
    val currentIsPlausible = currentGeneratedAtMillis != null &&
        currentGeneratedAtMillis > 0L &&
        currentGeneratedAtMillis <= latestPlausibleMillis
    return !currentIsPlausible || incomingGeneratedAtMillis >= currentGeneratedAtMillis
}

/**
 * Orders whole snapshots (12-7 (a)). Across phone processes, when both carry the phone's place with no clock
 * ([madeOrder]) and the incoming one comes later, it is taken whatever the clocks say (a phone clock set back and a new
 * process left every new snapshot refused until the clock caught up); the order only takes, never refuses (a watch
 * moved to another phone with a lower boot count would otherwise refuse it for good), so otherwise the clock decides
 * as before. When the stored and the incoming snapshot come from the same phone process
 * (same [WatchSnapshot.sessionId]), the phone's counter decides and neither clock does: an older snapshot that arrives
 * late is refused even when the watch has not learned the phone clock (audit 04), and a newer one is taken even when
 * the phone clock was set back. The incoming snapshot is still checked against [nowMillis] as before. A new phone
 * process, or a snapshot without the mark on either side (an older phone or a snapshot an older watch stored), falls
 * back to the generatedAtMillis comparison.
 */
fun shouldAcceptWatchSnapshot(
    current: WatchSnapshot?,
    incoming: WatchSnapshot,
    nowMillis: Long,
    maxFutureSkewMillis: Long = WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS,
    tolerateIncomingClockSkew: Boolean = false
): Boolean {
    if (current != null && current.hasSendOrder && incoming.hasSendOrder && current.sessionId == incoming.sessionId) {
        if (incoming.sequence < current.sequence) return false
        return shouldAcceptWatchSnapshot(
            currentGeneratedAtMillis = null,
            incomingGeneratedAtMillis = incoming.generatedAtMillis,
            nowMillis = nowMillis,
            maxFutureSkewMillis = maxFutureSkewMillis,
            tolerateIncomingClockSkew = tolerateIncomingClockSkew
        )
    }
    val laterProcess = current?.madeOrder?.let { stored -> incoming.madeOrder?.compareWithoutClock(stored) }
    if (laterProcess != null && laterProcess > 0) {
        return shouldAcceptWatchSnapshot(
            currentGeneratedAtMillis = null,
            incomingGeneratedAtMillis = incoming.generatedAtMillis,
            nowMillis = nowMillis,
            maxFutureSkewMillis = maxFutureSkewMillis,
            tolerateIncomingClockSkew = tolerateIncomingClockSkew
        )
    }
    return shouldAcceptWatchSnapshot(
        currentGeneratedAtMillis = current?.generatedAtMillis,
        incomingGeneratedAtMillis = incoming.generatedAtMillis,
        nowMillis = nowMillis,
        maxFutureSkewMillis = maxFutureSkewMillis,
        tolerateIncomingClockSkew = tolerateIncomingClockSkew
    )
}

/**
 * The snapshot's unread total: the threads' new replies, added as Long and held at Int.MAX_VALUE. The phone, the
 * payload fitting, the watch and the shape check all count it this way (audit 16: the watch added in Int and stored
 * a negative total that its own shape check then refused).
 */
fun watchUnreadTotal(threads: List<WatchThreadSummary>): Int =
    threads.sumOf { it.newReplyCount.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

fun WatchSnapshot.hasValidTransportShape(): Boolean {
    if (
        generatedAtMillis <= 0L ||
        boards.size > WATCH_SNAPSHOT_MAX_BOARDS ||
        threads.size > WATCH_SNAPSHOT_MAX_THREADS ||
        watchWords.size > WATCH_SNAPSHOT_MAX_WATCH_WORDS ||
        unreadTotal < 0 ||
        watchMatchTotal < 0
    ) {
        return false
    }
    if (threads.any { thread ->
            thread.replyCount < 0 ||
                (thread.previousReplyCount != null && thread.previousReplyCount < 0) ||
                (thread.phoneReadCount != null && thread.phoneReadCount < 0) ||
                thread.newReplyCount < 0 ||
                thread.lastVisitedEpochMillis < 0L ||
                thread.previewPosts.size > WATCH_SNAPSHOT_MAX_PREVIEW_POSTS_PER_THREAD
        }
    ) {
        return false
    }
    return unreadTotal == watchUnreadTotal(threads) &&
        watchMatchTotal == threads.count { it.isWatchWordMatch } &&
        watchList?.hasValidShape() != false
}

/** Sent by the phone as the [WATCH_PHONE_STATUS_PATH] message. New fields must stay optional. */
@Serializable
data class WatchPhoneStatus(
    val phoneNowMillis: Long,
    /** The watch clock value carried by the request being answered; 0 when it had none. */
    val watchSentAtMillis: Long = 0L,
    /** False when the phone is not in a mode that serves the watch (only ふたちゃ does). */
    val isSupported: Boolean = true,
    /**
     * True when a command from the watch was dropped because no phone screen started in time. Optional
     * (Phase 8, the one allowed change to this JSON): an older watch ignores it, an older phone never sends it.
     */
    val droppedCommand: Boolean = false,
    /** The sender's [WATCH_PROTOCOL_VERSION]. Optional (Phase 9): an older phone never sends it. */
    val protocolVersion: Int = 1
)

private const val WATCH_CLOCK_REQUEST_PAYLOAD_MAX_BYTES = 24

/**
 * The snapshot request message carries the watch clock so the phone can echo it back, followed by
 * ";" and the watch's [WATCH_PROTOCOL_VERSION] (audit 1: the phone must not depend on the watch
 * capability having propagated to tell a fresh v2 watch from an older one). A pre-9-1 phone reads
 * no clock from this form; it is outdated anyway and the watch says so.
 */
fun encodeWatchClockRequestPayload(watchNowMillis: Long): ByteArray =
    "$watchNowMillis;$WATCH_PROTOCOL_VERSION".encodeToByteArray()

/** Returns 0 for an empty (older watch build) or malformed payload. */
fun decodeWatchClockRequestPayload(payload: ByteArray): Long {
    if (payload.isEmpty() || payload.size > WATCH_CLOCK_REQUEST_PAYLOAD_MAX_BYTES) return 0L
    return payload.decodeToString().substringBefore(';').trim().toLongOrNull()?.takeIf { it > 0L } ?: 0L
}

/** The protocol version a snapshot request declares; 1 for an older watch build that sends none. */
fun decodeWatchClockRequestProtocolVersion(payload: ByteArray): Int {
    if (payload.isEmpty() || payload.size > WATCH_CLOCK_REQUEST_PAYLOAD_MAX_BYTES) return 1
    val text = payload.decodeToString()
    if (';' !in text) return 1
    return text.substringAfter(';').trim().toIntOrNull()?.takeIf { it >= 1 } ?: 1
}

/**
 * Phone clock minus watch clock, from one request/response exchange (the phone is assumed to have
 * read its clock halfway through). Null when the sample is unusable: no echo, a slow round trip
 * (the message sat in a queue) or a watch clock that moved backwards meanwhile.
 */
fun estimateWatchClockOffsetMillis(
    watchSentAtMillis: Long,
    watchReceivedAtMillis: Long,
    phoneNowMillis: Long
): Long? {
    if (watchSentAtMillis <= 0L || phoneNowMillis <= 0L) return null
    val roundTripMillis = watchReceivedAtMillis - watchSentAtMillis
    if (roundTripMillis !in 0L..WATCH_CLOCK_MAX_ROUND_TRIP_MILLIS) return null
    return phoneNowMillis - (watchSentAtMillis + roundTripMillis / 2L)
}

/**
 * A reading of the watch's clocks at one moment: the wall clock (UTC milliseconds, so a time zone change does not move
 * it), the time since boot (elapsedRealtime, which no setting moves), and which boot it is (Settings.Global.BOOT_COUNT;
 * null when it cannot be read).
 */
data class WatchClockReading(val wallMillis: Long, val elapsedMillis: Long, val bootCount: Int?)

/** How far the wall clock may move apart from the time since boot (small corrections) before an offset is relearned. */
const val WATCH_CLOCK_JUMP_TOLERANCE_MILLIS = 10_000L

/**
 * The offset to add to the watch clock, or null when none was learned or it is no longer to be trusted: learned on
 * another boot, older than [WATCH_CLOCK_OFFSET_MAX_AGE_MILLIS] by the time since boot, or the wall clock moved apart
 * from the time since boot since then (2026-12-15: a watch 5 minutes slow learned +5 minutes; when its own clock was
 * then set right, the age still looked valid and the 5 minutes were added twice until the next sample). A record
 * without the time since boot ([learnedAt] null, written before this check) is not trusted.
 */
fun resolveWatchClockOffsetMillis(
    learnedOffsetMillis: Long?,
    learnedAt: WatchClockReading?,
    now: WatchClockReading
): Long? {
    if (learnedOffsetMillis == null || learnedAt == null || learnedAt.wallMillis <= 0L) return null
    if (learnedAt.bootCount != null && now.bootCount != null && learnedAt.bootCount != now.bootCount) return null
    val elapsedAge = now.elapsedMillis - learnedAt.elapsedMillis
    if (elapsedAge !in 0L..WATCH_CLOCK_OFFSET_MAX_AGE_MILLIS) return null
    val wallAge = now.wallMillis - learnedAt.wallMillis
    if (kotlin.math.abs(wallAge - elapsedAge) > WATCH_CLOCK_JUMP_TOLERANCE_MILLIS) return null
    return learnedOffsetMillis
}

enum class WatchSnapshotFreshness {
    Fresh,
    Stale,
    /** The snapshot is dated further in the future than the allowed skew: the watch clock is behind. */
    ClockSkew
}

/**
 * A snapshot a few seconds "ahead" of the watch clock (the clocks differ slightly) is fresh; the
 * previous check treated every negative age as stale.
 */
fun classifyWatchSnapshotFreshness(
    generatedAtMillis: Long,
    nowMillis: Long,
    maxFutureSkewMillis: Long = WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
): WatchSnapshotFreshness {
    if (generatedAtMillis <= 0L) return WatchSnapshotFreshness.Stale
    val ageMillis = nowMillis - generatedAtMillis
    return when {
        ageMillis < -maxFutureSkewMillis -> WatchSnapshotFreshness.ClockSkew
        ageMillis > WATCH_SNAPSHOT_STALE_AGE_MILLIS -> WatchSnapshotFreshness.Stale
        else -> WatchSnapshotFreshness.Fresh
    }
}

/** Same tolerance as [classifyWatchSnapshotFreshness] for the "読み上げ中" status of a thread. */
fun isWatchReadAloudStatusFreshOnWatch(
    updatedAtMillis: Long,
    nowMillis: Long,
    maxFutureSkewMillis: Long = WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
): Boolean {
    if (updatedAtMillis <= 0L) return false
    val ageMillis = nowMillis - updatedAtMillis
    return ageMillis in -maxFutureSkewMillis..WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS
}
