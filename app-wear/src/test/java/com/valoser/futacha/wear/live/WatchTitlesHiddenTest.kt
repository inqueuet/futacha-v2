package com.valoser.futacha.wear.live

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_PREFS
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchAlertMatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The phone says its app lock is set: the watch's alerts shown with boards and titles become count-only, an alert
 * detected before that and arriving later is posted count-only, and one detected after it (the lock taken off since)
 * shows its titles again. Every order of the phone's word against an alert: before it is posted, and after it shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchTitlesHiddenTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        manager.cancelAll()
    }

    private fun alert(title: String, detectedAt: Long) =
        WatchAlert(detectedAt, listOf(WatchAlertMatch("1", "may-b", "may/b", "https://may.2chan.net/b/", title, 3)))

    private fun texts(): List<String> = manager.activeNotifications.map {
        it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString() +
            it.notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
    }

    private fun await() = runBlocking { WatchAlertNotifier.awaitAlerts() }

    @Test fun shownAlertsLoseTheirTitlesAndLaterOnesFollowTheLock() {
        WatchAlertNotifier.notify(context, alert("見えるスレ", detectedAt = 100))
        await()
        assertEquals(listOf(true), texts().map { "見えるスレ" in it })

        WatchAlertNotifier.hideShownTitles(context, phoneMillis = 200)
        await()
        assertEquals("shown before: count only", listOf(false), texts().map { "見えるスレ" in it })

        // Detected before the lock, arriving after the phone's word.
        WatchAlertNotifier.notify(context, alert("遅れたスレ", detectedAt = 150))
        await()
        assertEquals("detected before, arriving later: count only", 2, texts().size)
        assertEquals(false, texts().any { "遅れたスレ" in it || "見えるスレ" in it })

        // Detected after it: the lock was taken off since.
        WatchAlertNotifier.notify(context, alert("新しいスレ", detectedAt = 300))
        await()
        assertEquals(1, texts().count { "新しいスレ" in it })
        assertEquals(false, texts().any { "遅れたスレ" in it || "見えるスレ" in it })
    }
}
