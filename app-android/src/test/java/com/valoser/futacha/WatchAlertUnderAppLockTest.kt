package com.valoser.futacha

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner 2026-12-07 (external review): with the app lock set, the watch's own alert (boards and titles) is not sent; the
 * phone's alert, which then shows the count only, is bridged to the watch instead. The phone's alert hides the details
 * on the same check (P12-14).
 */
class WatchAlertUnderAppLockTest {
    private val worker = java.io.File("src/main/java/com/valoser/futacha/HistoryRefreshWorker.kt").readText()
    private val notifier = java.io.File("src/main/java/com/valoser/futacha/WatchAlertNotifier.kt").readText()

    @Test fun theWatchsOwnAlertIsSentOnlyWithoutTheAppLock() {
        val sendLine = worker.lines().single { "watchSyncManager.sendWatchAlert(newMatches)" in it }
        assertTrue(sendLine, sendLine.trim().startsWith("val watchSend = if (notifier.hidesDetails()) null else watchSyncManager.sendWatchAlert("))
    }

    @Test fun theCheckIsTheOneThePhonesAlertHidesItsDetailsOn() {
        assertTrue(notifier.contains("fun hidesDetails(): Boolean = detailsHidden()"))
        assertTrue(notifier.contains("hidden -> WATCH_ALERT_HIDDEN_BODY"))
        // A lock that cannot be read counts as set.
        assertTrue(notifier.contains("}.getOrNull() ?: true"))
    }
}
