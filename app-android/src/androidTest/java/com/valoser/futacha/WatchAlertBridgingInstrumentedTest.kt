package com.valoser.futacha

import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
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
        val sent = kotlinx.coroutines.runBlocking { notifier.newNotificationId() }.getOrThrow()
        assertTrue(kotlinx.coroutines.runBlocking { notifier.notifyMatches(listOf(match), watchShowsItsOwn = true, notificationId = sent) })
        assertEquals(WATCH_ALERT_BRIDGE_TAG, NotificationCompat.WearableExtender(posted(sent)).bridgeTag)
        val other = kotlinx.coroutines.runBlocking { notifier.newNotificationId() }.getOrThrow()
        assertTrue(kotlinx.coroutines.runBlocking { notifier.notifyMatches(listOf(match), watchShowsItsOwn = false, notificationId = other) })
        assertNull("bridged as before", NotificationCompat.WearableExtender(posted(other)).bridgeTag)
    }

    @Test fun theLockScreenAndTheAppLockHideTheThread() {
        val open = WatchAlertNotifier(context, detailsHidden = { false })
        val id = kotlinx.coroutines.runBlocking { open.newNotificationId() }.getOrThrow()
        assertTrue(kotlinx.coroutines.runBlocking { open.notifyMatches(listOf(match), notificationId = id) })
        val shown = posted(id)
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, shown.visibility)
        assertTrue(shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("監視のスレ"))
        val public = checkNotNull(shown.publicVersion)
        assertNull(public.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))

        val locked = WatchAlertNotifier(context, detailsHidden = { true })
        val hiddenId = kotlinx.coroutines.runBlocking { locked.newNotificationId() }.getOrThrow()
        assertTrue(kotlinx.coroutines.runBlocking { locked.notifyMatches(listOf(match), notificationId = hiddenId) })
        val hidden = posted(hiddenId)
        val texts = listOf(android.app.Notification.EXTRA_TEXT, android.app.Notification.EXTRA_BIG_TEXT)
            .joinToString { hidden.extras.getCharSequence(it)?.toString().orEmpty() } +
            hidden.extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES).orEmpty().joinToString()
        assertTrue("no thread while the app lock is on: $texts", !texts.contains("監視のスレ") && !texts.contains("虹裏"))
    }

    /**
     * Alerts posted before the app lock was set kept the board and the thread in the shade. Once the lock is set (or the
     * app starts with it set) they are posted again under their own ids with the count only: no thread in the body or
     * the expanded lines, the same count title, the same tap target and bridging. Another channel's notification is not
     * touched, a second run posts nothing, and nothing happens while the lock is not set.
     */
    @Test fun alertsShownBeforeTheLockLoseTheirTitlesWhenItIsSet() {
        val open = WatchAlertNotifier(context, detailsHidden = { false })
        val one = kotlinx.coroutines.runBlocking { open.newNotificationId() }.getOrThrow()
        val two = kotlinx.coroutines.runBlocking { open.newNotificationId() }.getOrThrow()
        assertTrue(kotlinx.coroutines.runBlocking { open.notifyMatches(listOf(match), watchShowsItsOwn = true, notificationId = one) })
        assertTrue(kotlinx.coroutines.runBlocking { open.notifyMatches(listOf(match, match.copy(threadId = "124")), notificationId = two) })
        val otherChannel = "test_other"
        manager.createNotificationChannel(android.app.NotificationChannel(otherChannel, "other", NotificationManager.IMPORTANCE_LOW))
        val otherId = 777_001
        manager.notify(otherId, NotificationCompat.Builder(context, otherChannel).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("別の通知").setContentText("監視のスレ").build())
        val before = mapOf(one to posted(one), two to posted(two))
        posted(otherId)

        assertEquals("not set: nothing", 0, kotlinx.coroutines.runBlocking { open.hideShownDetails() }.reposted)
        val locked = WatchAlertNotifier(context, detailsHidden = { true })
        val beforePass = manager.activeNotifications.map { it.id }
        val pass = kotlinx.coroutines.runBlocking { locked.hideShownDetails() }
        assertEquals("one=$one two=$two other=$otherId before=$beforePass after=${manager.activeNotifications.map { it.id }} $pass", 2, pass.reposted)
        for (id in listOf(one, two)) {
            val after = waitFor(id) { it.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString() == "アプリを開いて確認してください" }
            val texts = listOf(android.app.Notification.EXTRA_TEXT, android.app.Notification.EXTRA_BIG_TEXT, android.app.Notification.EXTRA_SUMMARY_TEXT)
                .joinToString { after.extras.getCharSequence(it)?.toString().orEmpty() } +
                after.extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES).orEmpty().joinToString()
            assertTrue("$id still shows the thread: $texts", !texts.contains("監視のスレ") && !texts.contains("虹裏"))
            assertEquals(
                before.getValue(id).extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(),
                after.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(),
            )
            assertEquals(before.getValue(id).contentIntent, after.contentIntent)
            assertEquals(android.app.Notification.VISIBILITY_PRIVATE, after.visibility)
        }
        assertEquals(WATCH_ALERT_BRIDGE_TAG, NotificationCompat.WearableExtender(posted(one)).bridgeTag)
        assertNull(NotificationCompat.WearableExtender(posted(two)).bridgeTag)
        assertEquals("監視のスレ", posted(otherId).extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
        assertEquals("already hidden: nothing posted again", 0, kotlinx.coroutines.runBlocking { locked.hideShownDetails() }.reposted)
    }

    private fun waitFor(id: Int, done: (android.app.Notification) -> Boolean): android.app.Notification {
        val deadline = android.os.SystemClock.uptimeMillis() + 5_000
        while (true) {
            val now = posted(id)
            if (done(now)) return now
            check(android.os.SystemClock.uptimeMillis() < deadline) { "notification $id did not change within 5 s" }
            Thread.sleep(50)
        }
    }
}
