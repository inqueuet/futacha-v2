package com.valoser.futacha

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The watches' replies that they show an alert ([com.valoser.futacha.shared.watch.WATCH_ALERT_SHOWN_PATH]). A sent
 * message is not a shown alert: the watch may refuse it, have notifications off, or drop it. The phone keeps its own
 * alert off the watch only while every watch it sent to says it shows its own; before, one message handed to one watch
 * was taken as delivered to all, and a watch that showed nothing got no alert at all.
 *
 * [allShown] is the one way in: what it registers is removed when it ends, however it ends (an answer, a failure, a
 * cancel). At most [cap] replies are waited for at once; past that an alert is taken as not shown (the phone's alert is
 * bridged), never waited on without a place. Only short sections hold the lock; nothing waits under it.
 */
internal class WatchAlertShownReplies(private val cap: Int = WATCH_ALERT_SHOWN_REPLIES_CAP) {
    private val lock = Any()
    private val waiting = HashMap<Pair<String, String>, CompletableDeferred<Unit>>()

    /** How many replies are waited for now (for tests). */
    val waitingCount: Int get() = synchronized(lock) { waiting.size }

    /** A watch says it shows [alertId]; a reply nobody waits for (late, or not ours) is dropped. */
    fun received(alertId: String, nodeId: String) {
        val reply = synchronized(lock) { waiting.remove(alertId to nodeId) }
        val _ = reply?.complete(Unit) // false only when already complete: nothing more to do
    }

    /**
     * Registers a reply for [alertId] from each of [nodeIds] before anything is sent (a reply may come before the send
     * returns), runs [sendToEach], and answers whether it sent to all and every watch replied within [waitMillis].
     */
    suspend fun allShown(alertId: String, nodeIds: List<String>, waitMillis: Long, sendToEach: suspend () -> Boolean): Boolean {
        val keys = nodeIds.distinct().map { alertId to it }
        val replies = synchronized(lock) {
            if (waiting.size + keys.size > cap || keys.any { it in waiting }) return false
            keys.map { key -> CompletableDeferred<Unit>().also { waiting[key] = it } }
        }
        try {
            if (keys.isEmpty() || !sendToEach()) return false
            return withTimeoutOrNull(waitMillis) { replies.awaitAll() } != null
        } finally {
            synchronized(lock) { keys.zip(replies).forEach { (key, reply) -> if (waiting[key] === reply) waiting.remove(key) } }
        }
    }
}

/** The replies of this process: the phone's listener completes them, the watch sync waits on them. */
internal val watchAlertShownReplies = WatchAlertShownReplies()

/** Watches a run sends to at most, times a few runs at once. */
internal const val WATCH_ALERT_SHOWN_REPLIES_CAP = 64

/** How long the watches are given to show the alert and say so: the watch looks for up to 2 s, then replies. */
internal const val WATCH_ALERT_SHOWN_WAIT_MILLIS = 8_000L
