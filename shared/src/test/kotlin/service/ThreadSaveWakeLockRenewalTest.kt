package com.valoser.futacha.shared.service

import android.content.Intent
import com.valoser.futacha.shared.model.SaveProgress
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The save's wake lock has a 3-hour limit (against a lock left behind); a save still running past it kept the CPU awake
 * no longer. The limit is started again while the save runs, and the lock is let go when it ends.
 */
@RunWith(RobolectricTestRunner::class)
class ThreadSaveWakeLockRenewalTest {
    @Test fun aSaveLongerThanTheLimitKeepsTheLockUntilItEnds() {
        val job = Job()
        val sessionId = AndroidProtectedThreadSaveRegistry.register(
            AndroidProtectedThreadSave("スレ", MutableStateFlow<SaveProgress?>(null), job)
        )
        val controller = Robolectric.buildService(AndroidThreadSaveForegroundService::class.java).create()
        val service = controller.get()
        val looper = shadowOf(android.os.Looper.getMainLooper())
        try {
            service.onStartCommand(
                Intent(service, AndroidThreadSaveForegroundService::class.java)
                    .setAction(AndroidThreadSaveForegroundService.ACTION_START)
                    .putExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID, sessionId),
                0, 1
            )
            looper.idle()
            assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld == true, "the save is protected")
            repeat(48) {
                looper.idleFor(Duration.ofMinutes(5))
                assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld == true, "still held after ${(it + 1) * 5} minutes")
            }
            AndroidProtectedThreadSaveRegistry.remove(sessionId)
            looper.idle()
            assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld != true, "let go when the save ends")
            looper.idleFor(Duration.ofHours(2))
            assertTrue(ShadowPowerManager.getLatestWakeLock()?.isHeld != true, "not taken again after the end")
        } finally {
            controller.destroy()
            AndroidProtectedThreadSaveRegistry.remove(sessionId)
            job.cancel()
        }
    }
}
