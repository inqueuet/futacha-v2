package com.valoser.futacha

import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.service.CatalogWatchAlertMatch
import com.valoser.futacha.shared.watch.WATCH_ALERT_BRIDGE_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Gemini 12-07 r2 §3-1: 12-7(b) and P12-14 were tested only by reading the source. Here the phone's watch-word alert
 * is posted and read back: the bridge tag (which a watch with the app leaves out of bridging) only when the watch got
 * its own alert, private visibility with a public version without the thread, and no title while the app lock is on.
 */
@RunWith(AndroidJUnit4::class)
class WatchAlertBridgingInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val match = CatalogWatchAlertMatch(
        threadId = "123", boardId = "b", boardName = "虹裏", boardUrl = "https://may.2chan.net/b/",
        title = "監視のスレ", titleImageUrl = "", replyCount = 1, detectedAtEpochMillis = 0L,
    )

    @Before fun grant() {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        manager.cancelAll()
    }

    @After fun clear() = manager.cancelAll()

    // notify() is asynchronous: the system can list the notification a moment after the call returns (the Mac's arm64
    // emulator, 2026-12-08: "Cannot find enqueued record"). Wait for it instead of reading once.
    private fun posted(id: Int): android.app.Notification {
        val deadline = android.os.SystemClock.uptimeMillis() + 5_000
        while (true) {
            manager.activeNotifications.singleOrNull { it.id == id }?.let { return it.notification }
            check(android.os.SystemClock.uptimeMillis() < deadline) { "notification $id was not posted within 5 s" }
            Thread.sleep(50)
        }
    }

    @Test fun onlyTheRunThatSentTheWatchItsAlertCarriesTheBridgeTag() {
        val notifier = WatchAlertNotifier(context, detailsHidden = { false })
        val sent = notifier.newNotificationId()
        assertTrue(notifier.notifyMatches(listOf(match), watchShowsItsOwn = true, notificationId = sent))
        assertEquals(WATCH_ALERT_BRIDGE_TAG, NotificationCompat.WearableExtender(posted(sent)).bridgeTag)
        val other = notifier.newNotificationId()
        assertTrue(notifier.notifyMatches(listOf(match), watchShowsItsOwn = false, notificationId = other))
        assertNull("bridged as before", NotificationCompat.WearableExtender(posted(other)).bridgeTag)
    }

    @Test fun theLockScreenAndTheAppLockHideTheThread() {
        val open = WatchAlertNotifier(context, detailsHidden = { false })
        val id = open.newNotificationId()
        assertTrue(open.notifyMatches(listOf(match), notificationId = id))
        val shown = posted(id)
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, shown.visibility)
        assertTrue(shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("監視のスレ"))
        val public = checkNotNull(shown.publicVersion)
        assertNull(public.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))

        val locked = WatchAlertNotifier(context, detailsHidden = { true })
        val hiddenId = locked.newNotificationId()
        assertTrue(locked.notifyMatches(listOf(match), notificationId = hiddenId))
        val hidden = posted(hiddenId)
        val texts = listOf(android.app.Notification.EXTRA_TEXT, android.app.Notification.EXTRA_BIG_TEXT)
            .joinToString { hidden.extras.getCharSequence(it)?.toString().orEmpty() } +
            hidden.extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES).orEmpty().joinToString()
        assertTrue("no thread while the app lock is on: $texts", !texts.contains("監視のスレ") && !texts.contains("虹裏"))
    }
}
