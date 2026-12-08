package com.valoser.futacha.shared.audio

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 9 follow-up: a paused reading keeps its notification for 10 minutes and says it can be resumed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadAloudPausedHoldTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var service: ServiceController<AndroidSpeechPlaybackService>
    private var registration: ReadAloudMediaControl.Registration? = null

    @Before fun setUp() {
        registration = ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("スレの題", isPlaying = false, index = 0, total = 3),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {}))
        service = Robolectric.buildService(AndroidSpeechPlaybackService::class.java).create()
    }

    @After fun tearDown() {
        registration?.unregister()
        service.destroy()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun acquireAsync(): Deferred<AutoCloseable> =
        GlobalScope.async(Dispatchers.Main, CoroutineStart.UNDISPATCHED) { AndroidSpeechPlaybackService.acquire(app) {} }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun advance(millis: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    /** Starts a reading the way the system does: acquire asks for the service, the service starts. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startReading(): AutoCloseable {
        val lease = acquireAsync()
        idle()
        assertTrue(shadowOf(app).nextStartedService != null)
        service.startCommand(0, 1)
        idle()
        return lease.getCompleted()
    }

    private fun notificationText(): String? =
        shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.lastOrNull()
            ?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun stopped() = shadowOf(service.get()).isStoppedBySelf

    @Test fun thePausedHoldEndsAfterTenMinutes() {
        startReading().close()
        idle()
        assertEquals(readAloudNotificationText(paused = true), notificationText())
        advance(AndroidSpeechPlaybackService.PAUSED_HOLD_MILLIS - 1_000)
        assertFalse(stopped())
        advance(2_000)
        assertTrue(stopped())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aResumeCancelsTheTimeoutAndNeedsNoNewServiceStart() {
        startReading().close()
        idle()
        advance(9 * 60_000L)
        val resumed = acquireAsync()
        idle()
        // The lease starts in the running foreground service; nothing asks Android to start it again.
        assertNull(shadowOf(app).nextStartedService)
        val lease = resumed.getCompleted()
        assertEquals(readAloudNotificationText(paused = false), notificationText())
        advance(5 * 60_000L)
        assertFalse(stopped())
        lease.close()
        idle()
        assertEquals(readAloudNotificationText(paused = true), notificationText())
    }

    private fun readerPlays(playing: Boolean) =
        registration!!.publish(ReadAloudMediaControl.State("スレの題", isPlaying = playing, index = 0, total = 3))

    /** Audit 4: a stop or a skip (the reader still says it plays) does not show 一時停止中 before going away. */
    @Test fun aLeaseClosedWhileTheReaderPlaysDoesNotEnterTheHold() {
        readerPlays(true)
        startReading().close()
        idle()
        assertEquals(readAloudNotificationText(paused = false), notificationText())
        assertFalse(stopped())
        advance(AndroidSpeechPlaybackService.NO_LEASE_GRACE_MILLIS + 100)
        assertTrue(stopped())
        assertNotEquals(readAloudNotificationText(paused = true), notificationText())
    }

    @Test fun aPausePublishedJustAfterItsLeaseClosedStillEntersTheHold() {
        readerPlays(true)
        startReading().close()
        idle()
        readerPlays(false)
        idle()
        assertEquals(readAloudNotificationText(paused = true), notificationText())
        advance(AndroidSpeechPlaybackService.NO_LEASE_GRACE_MILLIS + 100)
        assertFalse(stopped())
    }

    @Test fun aStopThatUnregistersTheReaderEndsAtOnce() {
        readerPlays(true)
        startReading().close()
        idle()
        registration!!.unregister()
        registration = null
        idle()
        assertTrue(stopped())
    }

    /** Audit 4: a reader that stops but keeps its thread open (idle) leaves nothing to resume: the hold ends. */
    @Test fun aReaderGoingIdleEndsTheHold() {
        startReading().close()
        idle()
        assertFalse(stopped())
        registration!!.publish(ReadAloudMediaControl.State("スレの題", idle = true))
        idle()
        assertTrue(stopped())
    }

    @Test fun aLeaseClosedByAnIdleReaderEndsAtOnce() {
        registration!!.publish(ReadAloudMediaControl.State("スレの題", idle = true))
        startReading().close()
        idle()
        assertTrue(stopped())
    }

    @Test fun heldForTenMinutes() {
        assertEquals(10 * 60 * 1000L, AndroidSpeechPlaybackService.PAUSED_HOLD_MILLIS)
    }

    @Test fun thePausedNotificationSaysSo() {
        assertEquals("画面を消しても読み上げを続けます", readAloudNotificationText(paused = false))
        assertEquals("一時停止中（通知から再開できます）", readAloudNotificationText(paused = true))
        assertNotEquals(readAloudNotificationText(false), readAloudNotificationText(true))
    }
}
