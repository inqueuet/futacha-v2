package com.valoser.futacha.shared.watch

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
