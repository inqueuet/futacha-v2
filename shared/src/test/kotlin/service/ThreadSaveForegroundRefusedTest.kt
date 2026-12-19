package com.valoser.futacha.shared.service

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import com.valoser.futacha.shared.model.SaveProgress
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// P12-21, tested since Gemini 12-07 §3-1: Android 15 refusing the foreground start left the service holding the locks
// and the notification for the save it could not protect, and it never stopped.
@RunWith(RobolectricTestRunner::class)
class ThreadSaveForegroundRefusedTest {
    @Test fun aRefusedForegroundStartStopsTheServiceWithoutTakingTheLocks() {
        val job = Job()
        val sessionId = AndroidProtectedThreadSaveRegistry.register(
            AndroidProtectedThreadSave("スレ", MutableStateFlow<SaveProgress?>(null), job)
        )
        val controller = Robolectric.buildService(AndroidThreadSaveForegroundService::class.java).create()
        val service = controller.get()
        try {
            service.enterForeground = { _, _ -> throw IllegalStateException("refused, as Android 15 does") }
            val start = Intent(service, AndroidThreadSaveForegroundService::class.java)
                .setAction(AndroidThreadSaveForegroundService.ACTION_START)
                .putExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID, sessionId)
            service.onStartCommand(start, 0, 1)

            assertTrue(shadowOf(service).isStoppedBySelf, "the service stops")
            val wakeLock = ShadowPowerManager.getLatestWakeLock()
            assertTrue(wakeLock == null || !wakeLock.isHeld, "no wake lock is held")
            val notifications = RuntimeEnvironment.getApplication().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertEquals(0, shadowOf(notifications).allNotifications.size, "no progress notification without the foreground")
        } finally {
            controller.destroy()
            AndroidProtectedThreadSaveRegistry.remove(sessionId)
            job.cancel()
        }
    }

    /**
     * The progress notification and the one for the next save refused by the system: the saves go on, the next one
     * is taken up, and when none is left the service stops and lets go of the locks.
     */
    @Test fun refusedNotificationsLeaveTheSavesRunningAndTheLocksAreLetGoAtTheEnd() {
        val first = Job()
        val second = Job()
        val firstProgress = MutableStateFlow<SaveProgress?>(null)
        val firstId = AndroidProtectedThreadSaveRegistry.register(AndroidProtectedThreadSave("スレ1", firstProgress, first))
        val secondId = AndroidProtectedThreadSaveRegistry.register(
            AndroidProtectedThreadSave("スレ2", MutableStateFlow<SaveProgress?>(null), second)
        )
        val controller = Robolectric.buildService(AndroidThreadSaveForegroundService::class.java).create()
        val service = controller.get()
        val looper = shadowOf(android.os.Looper.getMainLooper())
        try {
            var refused = 0
            service.notifications = com.valoser.futacha.shared.notification.AppNotifications(
                notify = { _, _ -> refused++; throw SecurityException("refused by the system") },
                cancelId = {},
                shown = { emptyMap<Int, com.valoser.futacha.shared.notification.ShownNotification<android.app.Notification>>() },
                mark = { notification, _ -> notification },
            )
            service.onStartCommand(
                Intent(service, AndroidThreadSaveForegroundService::class.java)
                    .setAction(AndroidThreadSaveForegroundService.ACTION_START)
                    .putExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID, firstId),
                0, 1
            )
            looper.idle()
            // A progress update whose notification is refused.
            firstProgress.value = SaveProgress(com.valoser.futacha.shared.model.SavePhase.DOWNLOADING, current = 1, total = 3, currentItem = "1.jpg")
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
            looper.idle()
            assertTrue(first.isActive && second.isActive, "the saves go on")
            assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld == true, "the save is still protected")
            // The first save ends: the notification for the next one is refused, and the next one is taken up.
            AndroidProtectedThreadSaveRegistry.remove(firstId)
            looper.idle()
            assertTrue(refused > 0, "the system refused the notifications")
            assertTrue(!shadowOf(service).isStoppedBySelf, "the next save keeps the service")
            assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld == true, "the next save is protected")
            // The last save ends: the service stops and lets go of the locks.
            AndroidProtectedThreadSaveRegistry.remove(secondId)
            looper.idle()
            assertTrue(shadowOf(service).isStoppedBySelf, "the service stops")
            assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld != true, "no wake lock is held")
        } finally {
            controller.destroy()
            AndroidProtectedThreadSaveRegistry.remove(firstId)
            AndroidProtectedThreadSaveRegistry.remove(secondId)
            first.cancel()
            second.cancel()
        }
    }
}
