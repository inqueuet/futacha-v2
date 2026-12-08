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
}
