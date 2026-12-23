package com.valoser.futacha.shared.service

import android.app.Notification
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The notification shown while a thread is saved has the one button that stops that save, and the button stops it. */
@RunWith(RobolectricTestRunner::class)
class ThreadSaveCancelButtonTest {
    @Test fun theShownSaveHasACancelButtonThatStopsThatSaveOnly() {
        val job = Job()
        val other = Job()
        val id = AndroidProtectedThreadSaveRegistry.register(AndroidProtectedThreadSave("スレ1", MutableStateFlow<SaveProgress?>(null), job))
        val otherId = AndroidProtectedThreadSaveRegistry.register(AndroidProtectedThreadSave("スレ2", MutableStateFlow<SaveProgress?>(null), other))
        val controller = Robolectric.buildService(AndroidThreadSaveForegroundService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(
                Intent(service, AndroidThreadSaveForegroundService::class.java)
                    .setAction(AndroidThreadSaveForegroundService.ACTION_START)
                    .putExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID, id),
                0, 1
            )
            val button = shown().single().actions.orEmpty().single()
            assertEquals("キャンセル", button.title.toString())
            val pending = shadowOf(button.actionIntent)
            assertTrue(pending.isService, "the button starts the service")
            assertEquals(AndroidThreadSaveForegroundService::class.java.name, pending.savedIntent.component?.className)
            // What the system does on the press: the button's own intent comes to the service.
            service.onStartCommand(pending.savedIntent, 0, 2)
            assertTrue(job.isCancelled, "the shown save is stopped")
            assertTrue(other.isActive, "the other save goes on")
        } finally {
            controller.destroy()
            listOf(id, otherId).forEach(AndroidProtectedThreadSaveRegistry::remove)
            job.cancel()
            other.cancel()
        }
    }

    private fun shown(): List<Notification> =
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
}
