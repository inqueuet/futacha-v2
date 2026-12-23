package com.valoser.futacha.wear.sync

import androidx.core.content.edit
import android.content.Context
import com.valoser.futacha.shared.watch.estimateWatchClockOffsetMillis
import com.valoser.futacha.shared.watch.WatchClockReading
import com.valoser.futacha.shared.watch.resolveWatchClockOffsetMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The boot count, read until it was read once (it cannot change while the process lives). A read that failed or gave
 * no value is tried again after [RETRY_MILLIS], not taken as the answer for the life of the process: before, one failed
 * first read left the boot count unknown, and every clock sample unchecked against a reboot, until the process ended.
 */
internal class BootCountRead(private val elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime) {
    /** The boot count, or [UNKNOWN]: a number, so set once by value (a boxed Int has no reliable identity). */
    private val known = java.util.concurrent.atomic.AtomicInteger(UNKNOWN)
    @Volatile private var nextTryAtElapsedMillis = Long.MIN_VALUE

    fun get(): Int? = known.get().takeIf { it != UNKNOWN }

    fun readIfNeeded(read: () -> Int?) {
        if (known.get() != UNKNOWN) return
        val now = elapsedMillis()
        if (now < nextTryAtElapsedMillis) return
        // A failure is an unknown boot count, tried again later.
        val value = runCatching(read).getOrNull()?.takeIf { it >= 0 }
        if (value != null) {
            val _ = known.compareAndSet(UNKNOWN, value)
        } else {
            nextTryAtElapsedMillis = now + RETRY_MILLIS
        }
    }

    companion object {
        const val RETRY_MILLIS = 60_000L
        private const val UNKNOWN = -1
    }
}

/** The watch's clocks now. The boot count is read until it was read once ([BootCountRead]). */
object WatchClocks {
    private val bootCount = BootCountRead()

    fun now(context: Context?): WatchClockReading {
        if (context != null) {
            bootCount.readIfNeeded {
                android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
            }
        }
        return nowKnown()
    }

    /** Without reading anything: the boot count when it was read already, else unknown. */
    fun nowKnown(): WatchClockReading =
        WatchClockReading(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime(), bootCount.get())
}

/**
 * The phone clock offset learned from a snapshot request/response exchange. The watch clock can be
 * minutes off the phone's; every comparison with a phone-made timestamp (snapshot age, read-aloud
 * freshness, the command DataItem age the phone checks) then used the wrong time and the phone's
 * data was rejected or shown as stale. Without a trusted sample the offset is 0 and the watch behaves
 * as before. A sample is kept with the time since boot and the boot count, and is trusted only while the wall clock
 * and the time since boot moved together on the same boot (resolveWatchClockOffsetMillis); a record from before that
 * (no time since boot) is not trusted, once, until the next sample.
 */
object WatchClockOffsetStore {
    private const val PREFS_NAME = "futacha_watch_clock"
    private const val KEY_OFFSET_MILLIS = "offset_millis"
    private const val KEY_LEARNED_AT_MILLIS = "learned_at_watch_millis"
    private const val KEY_LEARNED_AT_ELAPSED_MILLIS = "learned_at_elapsed_millis"
    private const val KEY_LEARNED_BOOT_COUNT = "learned_boot_count"
    private const val KEY_REQUEST_SENT_AT_MILLIS = "request_sent_at_watch_millis"

    /** [requestSentAtWatchMillis]: the watch time of the request the sample answered (null in a record from before). */
    private class Learned(val offsetMillis: Long, val at: WatchClockReading?, val requestSentAtWatchMillis: Long? = null)

    /** What is known: nothing read yet, or what was read or learned (null: no sample). */
    private class Known(val learned: Learned?)

    /**
     * Read from the file the first time outside any lock (opening the file reads the disk), and put in only when nothing
     * is known yet: a sample learned meanwhile is newer and stays.
     */
    private val known = java.util.concurrent.atomic.AtomicReference<Known?>(null)

    private fun learnedState(context: Context): Learned? {
        known.get()?.let { return it.learned }
        val prefs = WatchPreferences.open(context, PREFS_NAME)
        val read = if (prefs.contains(KEY_OFFSET_MILLIS)) {
            val at = if (prefs.contains(KEY_LEARNED_AT_ELAPSED_MILLIS)) {
                WatchClockReading(
                    wallMillis = prefs.getLong(KEY_LEARNED_AT_MILLIS, 0L),
                    elapsedMillis = prefs.getLong(KEY_LEARNED_AT_ELAPSED_MILLIS, 0L),
                    bootCount = if (prefs.contains(KEY_LEARNED_BOOT_COUNT)) prefs.getInt(KEY_LEARNED_BOOT_COUNT, 0) else null,
                )
            } else {
                null // written before the time since boot was kept: not trusted
            }
            Learned(
                offsetMillis = prefs.getLong(KEY_OFFSET_MILLIS, 0L),
                at = at,
                requestSentAtWatchMillis = if (prefs.contains(KEY_REQUEST_SENT_AT_MILLIS)) prefs.getLong(KEY_REQUEST_SENT_AT_MILLIS, 0L) else null,
            )
        } else {
            null
        }
        known.compareAndSet(null, Known(read))
        return known.get()?.learned
    }

    /** Tests: as a new process, nothing read yet. */
    internal fun forgetForTest() = known.set(null)

    /** Runs between choosing the sample to write and writing it, so a test can put another writer's turn there. */
    @Volatile internal var beforeWriteForTest: (() -> Unit)? = null

    /** The offset to add to the watch clock, or null when none is currently trusted. */
    fun offsetMillisOrNull(context: Context, now: WatchClockReading = WatchClocks.now(context)): Long? {
        val state = learnedState(context)
        return resolveWatchClockOffsetMillis(state?.offsetMillis, state?.at, now)
    }

    fun isCalibrated(context: Context): Boolean = offsetMillisOrNull(context) != null

    /** [phoneNowMillis] off the caller's thread (the first call reads the file). */
    suspend fun phoneNowMillisOffMain(context: Context): Long =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { phoneNowMillis(context) }

    /** The phone's time from what is known without reading the file: the watch clock when nothing is known yet. */
    fun phoneNowMillisKnown(now: WatchClockReading = WatchClocks.nowKnown()): Long {
        val learned = known.get()?.learned ?: return now.wallMillis
        return now.wallMillis + (resolveWatchClockOffsetMillis(learned.offsetMillis, learned.at, now) ?: 0L)
    }

    /** The phone's current time, as far as the watch can tell. */
    fun phoneNowMillis(context: Context, now: WatchClockReading = WatchClocks.now(context)): Long =
        now.wallMillis + (offsetMillisOrNull(context, now) ?: 0L)

    /**
     * Returns false when the sample was unusable (queued request, no echo, clock moved) or older than the one kept: a
     * sample answers the request sent at [watchSentAtMillis], and one answering a request sent before the kept sample's
     * does not replace it while the kept one is trusted (answers can arrive in any order within the round-trip limit;
     * before, the last to arrive won, and an old answer put back an old offset). When the kept one is no longer trusted
     * (the watch clock was set, a reboot), any usable sample is taken.
     *
     * Several listener threads may answer at once. The choice is one compare-and-set on what is known. The file gets
     * whatever is newest, and each writer looks again after its write: one that wrote what is no longer newest writes
     * again, so the last write is never an older sample than one already taken (two writers' turns can otherwise cross).
     */
    fun recordSample(
        context: Context,
        watchSentAtMillis: Long,
        phoneNowMillis: Long,
        received: WatchClockReading = WatchClocks.now(context)
    ): Boolean {
        val offset = estimateWatchClockOffsetMillis(
            watchSentAtMillis = watchSentAtMillis,
            watchReceivedAtMillis = received.wallMillis,
            phoneNowMillis = phoneNowMillis
        ) ?: return false
        val sample = Learned(offset, received, watchSentAtMillis)
        while (true) {
            val kept = learnedState(context)
            val keptSentAt = kept?.requestSentAtWatchMillis
            val keptAt = kept?.at
            // Received before the kept one on the same boot (an answer handled late): the kept one is newer news. Before,
            // the kept one looked untrusted against the earlier reading (time since boot going back), and the older
            // sample replaced it without the request-order check.
            if (keptAt != null && keptAt.bootCount != null && keptAt.bootCount == received.bootCount &&
                received.elapsedMillis < keptAt.elapsedMillis) return false
            val keptTrusted = kept != null && resolveWatchClockOffsetMillis(kept.offsetMillis, kept.at, received) != null
            if (keptTrusted && keptSentAt != null && watchSentAtMillis <= keptSentAt) return false
            val before = known.get()
            if (before?.learned !== kept) continue
            if (known.compareAndSet(before, Known(sample))) break
        }
        val prefs = WatchPreferences.open(context, PREFS_NAME)
        while (true) {
            val newest = known.get()?.learned ?: return true
            beforeWriteForTest?.invoke()
            prefs.edit {
                putLong(KEY_OFFSET_MILLIS, newest.offsetMillis)
                val at = newest.at
                if (at != null) {
                    putLong(KEY_LEARNED_AT_MILLIS, at.wallMillis)
                    putLong(KEY_LEARNED_AT_ELAPSED_MILLIS, at.elapsedMillis)
                    val boot = at.bootCount
                    if (boot != null) putInt(KEY_LEARNED_BOOT_COUNT, boot) else remove(KEY_LEARNED_BOOT_COUNT)
                }
                val sentAt = newest.requestSentAtWatchMillis
                if (sentAt != null) putLong(KEY_REQUEST_SENT_AT_MILLIS, sentAt) else remove(KEY_REQUEST_SENT_AT_MILLIS)
            }
            if (known.get()?.learned === newest) return true
        }
    }
}

/** A snapshot's protocol version and when (elapsedRealtime) it arrived. */
data class PhoneProtocolVersion(val version: Int, val receivedElapsedMillis: Long)

/**
 * Whether the phone said it cannot serve the watch (only the ふたちゃ mode does). The watch
 * showed "要求しました" for commands the phone silently dropped.
 */
object WatchPhoneModeStore {
    /** Decides and publishes in one lock (see [PhoneModeOrder.state]). */
    private val order = PhoneModeOrder()

    fun observeUnsupported(): StateFlow<Boolean> = order.state

    /** The stamp a snapshot request carries (see [PhoneModeOrder.requestSent]). */
    fun requestSent(watchNowMillis: Long = System.currentTimeMillis()): Long = order.requestSent(watchNowMillis)

    /** A phone status (see [PhoneModeOrder.status]); an older one than what was decided changes nothing. */
    fun phoneStatus(supported: Boolean, phoneNowMillis: Long, answersRequestSentAtWatchMillis: Long,
        watchNowMillis: Long = System.currentTimeMillis()) {
        // Taken or not is in the published state; the answer is only for the tests of the order.
        val _ = order.status(supported, phoneNowMillis, answersRequestSentAtWatchMillis, watchNowMillis)
    }

    /** An accepted snapshot (see [PhoneModeOrder.snapshot]): served, unless a later decision says not. */
    fun snapshotAccepted(generatedAtPhoneMillis: Long, watchNowMillis: Long = System.currentTimeMillis()) {
        val _ = order.snapshot(generatedAtPhoneMillis, watchNowMillis)
    }

    private val phoneProtocolVersion = MutableStateFlow<PhoneProtocolVersion?>(null)

    /** The protocol version of the last snapshot DataItem (1 when it had none: an older phone) and when it arrived. */
    fun observePhoneProtocolVersion(): StateFlow<PhoneProtocolVersion?> = phoneProtocolVersion.asStateFlow()

    fun recordPhoneProtocolVersion(version: Int, receivedElapsedMillis: Long = android.os.SystemClock.elapsedRealtime()) {
        phoneProtocolVersion.value = PhoneProtocolVersion(version, receivedElapsedMillis)
    }

    /**
     * A version read back from a DataItem the Data Layer kept (audit 10). Written by a phone connected now, it is
     * that phone's current item, as the read after the grace period expects (audit 3). Written by another node (a
     * phone replaced since) or when the connected nodes are not known, its delivery time is not known: it never
     * counts as fresh and never replaces a version that was delivered. Stamping every item "received now" let one
     * from a replaced phone mark the current phone as outdated.
     */
    fun recordReadBackPhoneProtocolVersion(
        version: Int,
        sourceNodeId: String?,
        connectedNodeIds: Set<String>?,
        nowElapsedMillis: Long = android.os.SystemClock.elapsedRealtime()
    ) {
        if (sourceNodeId != null && connectedNodeIds != null && sourceNodeId in connectedNodeIds) {
            recordPhoneProtocolVersion(version, nowElapsedMillis)
        } else {
            phoneProtocolVersion.compareAndSet(null, PhoneProtocolVersion(version, STORED_VERSION_RECEIVED_ELAPSED_MILLIS))
        }
    }

    /** No elapsed time is earlier: a stored version is never at or after the moment the capability went missing. */
    internal const val STORED_VERSION_RECEIVED_ELAPSED_MILLIS = Long.MIN_VALUE

    private val droppedCommands = MutableStateFlow(0)

    /** Counts the phone's "a command was dropped" notices; the screen shows a message when it grows. */
    fun observeDroppedCommands(): StateFlow<Int> = droppedCommands.asStateFlow()

    fun recordDroppedCommand() {
        droppedCommands.value += 1
    }

    // The count a screen has already told the user about; it lives as long as the counter (the process).
    @Volatile private var droppedCommandsShown = 0

    /**
     * Whether [count] holds a drop no screen has shown yet, marking it shown. A screen opened later in the
     * same process sees the old count and stays quiet.
     */
    @Synchronized
    fun takeUnshownDroppedCommand(count: Int): Boolean {
        if (count <= droppedCommandsShown) return false
        droppedCommandsShown = count
        return true
    }
}
