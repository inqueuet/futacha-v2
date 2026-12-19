package com.valoser.futacha.shared.audio

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.notification.RefusingNotificationManager
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The phone's read-aloud notification refused by the system, where the service really posts it (after it is in the
 * foreground): the reading goes on (a refusal once failed it), the paused hold still holds, and the next change of state
 * posts it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RefusingNotificationManager::class])
class ReadAloudNotificationRefusedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var service: ServiceController<AndroidSpeechPlaybackService>
    private var registration: ReadAloudMediaControl.Registration? = null

    @Before fun setUp() {
        RefusingNotificationManager.reset()
        registration = ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("スレの題", isPlaying = true, index = 0, total = 3),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {}))
        service = Robolectric.buildService(AndroidSpeechPlaybackService::class.java).create()
    }

    @After fun tearDown() {
        RefusingNotificationManager.reset()
        registration?.unregister()
        service.destroy()
        idle()
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun acquireAsync(): Deferred<AutoCloseable> =
        GlobalScope.async(Dispatchers.Main, CoroutineStart.UNDISPATCHED) { AndroidSpeechPlaybackService.acquire(app) {} }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun stopped() = shadowOf(service.get()).isStoppedBySelf

    private fun notificationText(): String? =
        shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.lastOrNull()
            ?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aRefusedNotificationLeavesTheReadingRunningAndTheNextChangePostsIt() {
        // The foreground start itself is taken (a refused one fails the reading through its lease, as it should).
        val reading = acquireAsync()
        idle()
        service.startCommand(0, 1)
        idle()
        val lease = reading.getCompleted()
        RefusingNotificationManager.refusing = true
        // The reader pauses: the service posts 一時停止中 and enters the paused hold, both refused.
        registration!!.publish(ReadAloudMediaControl.State("スレの題", isPlaying = false, index = 0, total = 3))
        lease.close()
        idle()
        assertTrue(RefusingNotificationManager.refused > 0, "the system refused the notifications")
        assertFalse(stopped(), "the reading (its paused hold) goes on")
        // The system takes notifications again: the next change of state posts it.
        RefusingNotificationManager.refusing = false
        val resumed = acquireAsync()
        idle()
        val again = resumed.getCompleted()
        assertEquals(readAloudNotificationText(paused = false), notificationText())
        assertFalse(stopped())
        again.close()
        idle()
    }
}
