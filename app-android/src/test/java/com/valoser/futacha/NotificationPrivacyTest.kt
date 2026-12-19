package com.valoser.futacha

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P12-14: the watch-word alert and the save's progress are private on the lock screen (a public version without the
 * board or the thread), and with the app lock set they leave the board and the thread out altogether, as the
 * continue-reading shortcut does. Checked from the source: this module has no Robolectric.
 */
class NotificationPrivacyTest {
    private fun read(path: String) = File(path).readText()

    @Test fun thePhonesAlertIsPrivateAndLeavesTheThreadsOutWhileTheLockIsSet() {
        val notifier = read("src/main/java/com/valoser/futacha/WatchAlertNotifier.kt")
        assertTrue(notifier.contains(".setVisibility(NotificationCompat.VISIBILITY_PRIVATE)"))
        assertTrue(notifier.contains(".setPublicVersion(publicVersion)"))
        assertTrue(notifier.contains("hidden -> WATCH_ALERT_HIDDEN_BODY"))
        assertTrue(notifier.contains("if (!hidden) entries.take(MAX_INBOX_LINES)"))
        assertTrue(notifier.contains(".setStyle(if (hidden) null else style)"))
        assertTrue("an unreadable lock counts as set", notifier.contains("}.getOrNull() ?: true"))
    }

    @Test fun theSavesProgressIsPrivateAndLeavesTheTitleOutWhileTheLockIsSet() {
        val service = read("../shared/src/main/kotlin/service/AndroidThreadSaveForegroundService.kt")
        assertTrue(service.contains(".setVisibility(Notification.VISIBILITY_PRIVATE)"))
        assertTrue(service.contains(".setContentText(if (detailsHidden) null else title"))
        val app = read("src/main/java/com/valoser/futacha/FutachaApplication.kt")
        assertTrue(app.contains("TitlesOutsideTheApp.setLockSet(hash != null)"))
        // Gemini 12-07 M-10: hidden until the lock's state is read.
        // Audit 2026-12-08 G27: the flag is a flow now (the shown notification follows it), still true until read.
        val titles = read("../shared/src/main/kotlin/service/TitlesOutsideTheApp.kt")
        assertTrue(titles.contains("private val hiddenState = MutableStateFlow(true)"))
        assertTrue(service.contains("get() = TitlesOutsideTheApp.hidden.value"))
    }

    @Test fun theWatchsAlertIsPrivate() {
        val watch = read("../app-wear/src/main/java/com/valoser/futacha/wear/live/WatchAlertNotifier.kt")
        assertTrue(watch.contains(".setVisibility(NotificationCompat.VISIBILITY_PRIVATE)"))
        assertTrue(watch.contains(".setPublicVersion("))
    }
}
