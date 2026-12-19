@file:MustUseReturnValues

package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.util.commitEdits

/**
 * The next watch-word notification id after [lastIssued], the last one issued and kept across process restarts
 * (audit 72): the epoch second, or one more than the last when that is not later. With only an in-process counter,
 * a process made again in the same or the next second issued an id already on screen and replaced that alert.
 */
fun nextWatchAlertNotificationId(nowMillis: Long, lastIssued: Int): Int {
    val candidate = (nowMillis / 1000L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    return when {
        candidate > lastIssued -> candidate
        lastIssued == Int.MAX_VALUE -> 1
        else -> lastIssued + 1
    }
}

/** SharedPreferences file and key each app keeps its last issued watch-word notification id in. */
const val WATCH_ALERT_NOTIFICATION_ID_PREFS = "futacha_watch_alert_ids"
const val WATCH_ALERT_NOTIFICATION_ID_KEY = "last_issued"

/**
 * 12-7(b): the bridge tag of the phone's watch-word alert. The watch app shows its own alert for the same matches and
 * leaves this tag out of bridging, so the alert is not shown twice; a watch without the app still gets the bridged one.
 */
const val WATCH_ALERT_BRIDGE_TAG = "futacha_watch_alert"

/** The id was issued but could not be kept on disk: it is not used, so no later process can issue it again. */
class WatchAlertIdNotKept : IllegalStateException("the watch-word notification id could not be kept")

/**
 * Issues watch-word notification ids, one at a time on its own [com.valoser.futacha.shared.util.WorkQueue] (no lock is
 * held while the disk is written): the last one issued is read ([read]), the next one worked out
 * ([nextWatchAlertNotificationId]) and kept ([keep], SharedPreferences' commit: true only once it is on disk). An id is
 * given only once kept: when [keep] fails, the answer is a failure ([WatchAlertIdNotKept]) and the caller posts nothing
 * (and does not record the matches as notified), since a process made again in the same second would read the earlier
 * id and issue this one again over the alert on screen. Every failure comes back as a failed [Result], never thrown.
 */
class WatchAlertIds(
    private val read: () -> Int,
    private val keep: (Int) -> Boolean,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val queue: com.valoser.futacha.shared.util.WorkQueue =
        com.valoser.futacha.shared.util.WorkQueue("watch-alert-ids", maxRequests = WATCH_ALERT_IDS_MAX_WAITING),
) {
    // Free at once when cancelled: a caller that never got the id posts nothing with it, and the next issue queues behind.
    suspend fun issue(): Result<Int> = queue.run(com.valoser.futacha.shared.util.WorkQueue.CallerCancel.FreeAtOnce) {
        val next = nextWatchAlertNotificationId(nowMillis(), read())
        if (!keep(next)) throw WatchAlertIdNotKept()
        next
    }

    companion object {
        /** The process's one queue: every issuer made by [of] shares it, so ids are issued one at a time. */
        private val sharedQueue by lazy {
            com.valoser.futacha.shared.util.WorkQueue("watch-alert-ids", maxRequests = WATCH_ALERT_IDS_MAX_WAITING)
        }

        /** An issuer on the app's SharedPreferences file (read and written on the shared queue only). */
        fun of(context: android.content.Context): WatchAlertIds {
            val appContext = context.applicationContext
            fun prefs() = appContext.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, android.content.Context.MODE_PRIVATE)
            return WatchAlertIds(
                read = { prefs().getInt(WATCH_ALERT_NOTIFICATION_ID_KEY, 0) },
                keep = { id ->
                    // Not written: the id is never given (the memory may hold it, so the next id is past it either way).
                    when (prefs().commitEdits { putInt(WATCH_ALERT_NOTIFICATION_ID_KEY, id) }) {
                        com.valoser.futacha.shared.util.PreferencesCommit.Written -> true
                        is com.valoser.futacha.shared.util.PreferencesCommit.NotWritten -> false
                    }
                },
                queue = sharedQueue,
            )
        }
    }
}

/** At most this many ids waiting to be issued; one more is refused at once (an alert per run, rarely more). */
const val WATCH_ALERT_IDS_MAX_WAITING = 64
