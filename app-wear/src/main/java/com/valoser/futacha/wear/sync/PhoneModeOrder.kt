package com.valoser.futacha.wear.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the phone serves the watch, decided by what the phone said last, not by what arrived last. Messages and
 * snapshots can arrive late and out of order (a status answering an old request after a newer snapshot; a snapshot sent
 * again), and each used to set the flag as it came: a late "not served" won over a newer snapshot, and the same old
 * snapshot sent again cleared a newer "not served".
 *
 * The watch's own send order comes first: a request is stamped through [requestSent], which keeps the order the requests
 * were sent in (the stamps are unique), so between two answers to requests this process sent, the answer to the later
 * request is newer whatever either clock says. Before, an answer to an earlier request, delayed, with a later phone time
 * (the phone's clock set back in between) won over the answer to the later request. Only when the order is not known (an
 * older phone that answers no request, a request from before this process, a snapshot's decision) do the clocks decide.
 *
 * Each decision keeps the phone's time it was made at and the watch's time it was applied at. A status is newer when its
 * phone time is later, or when it answers a request the watch sent after the last decision (that one holds across a
 * phone clock change). A snapshot says "served" only when it was made after the last decision. Equal is not newer.
 *
 * The decision's phone time is the one it was made at, not the latest ever seen: a status taken because it answers a
 * newer request, after the phone's clock was set back, sets the phone time back too. Before, the larger time stayed, and
 * every snapshot the phone made after (on its new clock) was refused, so "not served" stayed after the phone served
 * again. Snapshots that are older on the phone's own send order are refused by the store before they reach here.
 */
internal class PhoneModeOrder {
    /**
     * The decision, published inside the same lock it is made in: two answers deciding at once can never publish in the
     * other order (one decided, the other decided and published, then the first published its older value).
     */
    private val decided = MutableStateFlow(false)
    val state: StateFlow<Boolean> = decided.asStateFlow()
    val unsupported: Boolean get() = decided.value
    private var decidedAtPhoneMillis: Long? = null
    private var appliedAtWatchMillis: Long? = null
    /** The send order of the request the decision answered, when this process sent it. */
    private var decidedRequestOrder: Long? = null
    /** The watch stamps of the requests this process sent, with their send order (the latest [MAX_REQUESTS_KEPT]). */
    private val sentOrder = LinkedHashMap<Long, Long>()
    private var nextOrder = 1L

    /** The stamp to send with a request made at [watchNowMillis]: unique, so its answer names this request alone. */
    @Synchronized
    fun requestSent(watchNowMillis: Long): Long {
        var stamp = watchNowMillis.coerceAtLeast(1L)
        while (stamp in sentOrder) stamp++
        sentOrder[stamp] = nextOrder++
        while (sentOrder.size > MAX_REQUESTS_KEPT) sentOrder.remove(sentOrder.keys.first())
        return stamp
    }

    /**
     * A phone status: true when it is taken. [answersRequestSentAtWatchMillis] is the watch time the answered request
     * carried (0 when it answers none, as an older phone may send).
     */
    @Synchronized
    fun status(supported: Boolean, phoneNowMillis: Long, answersRequestSentAtWatchMillis: Long, watchNowMillis: Long): Boolean {
        val decidedPhone = decidedAtPhoneMillis
        val appliedWatch = appliedAtWatchMillis
        val answersOrder = if (answersRequestSentAtWatchMillis > 0L) sentOrder[answersRequestSentAtWatchMillis] else null
        val decidedOrder = decidedRequestOrder
        val newer = if (answersOrder != null && decidedOrder != null) {
            answersOrder > decidedOrder
        } else {
            decidedPhone == null || phoneNowMillis > decidedPhone ||
                (answersRequestSentAtWatchMillis > 0L && appliedWatch != null && answersRequestSentAtWatchMillis > appliedWatch)
        }
        if (!newer) return false
        decide(!supported, phoneNowMillis, watchNowMillis, answersOrder)
        return true
    }

    /** An accepted snapshot made at [generatedAtPhoneMillis]: the phone serves the watch, unless a later decision says not. */
    @Synchronized
    fun snapshot(generatedAtPhoneMillis: Long, watchNowMillis: Long): Boolean {
        val decidedPhone = decidedAtPhoneMillis
        if (decidedPhone != null && generatedAtPhoneMillis <= decidedPhone) return false
        decide(false, generatedAtPhoneMillis, watchNowMillis, requestOrder = null)
        return true
    }

    private fun decide(unsupported: Boolean, phoneMillis: Long, watchNowMillis: Long, requestOrder: Long?) {
        decidedAtPhoneMillis = phoneMillis
        appliedAtWatchMillis = watchNowMillis
        decidedRequestOrder = requestOrder
        decided.value = unsupported
    }

    private companion object {
        const val MAX_REQUESTS_KEPT = 64
    }
}
