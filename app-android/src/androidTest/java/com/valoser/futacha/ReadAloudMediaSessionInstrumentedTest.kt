@file:Suppress("DEPRECATION")
package com.valoser.futacha

import com.valoser.futacha.shared.testing.letTimePass
import android.app.Notification
import android.app.NotificationManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.valoser.futacha.shared.audio.AndroidSpeechPlaybackService
import com.valoser.futacha.shared.audio.ReadAloudMediaControl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

/**
 * 9-4: what the read-aloud media session shows to the system (the notification, Bluetooth, the watch's media
 * controls). Reached through the session token the read-aloud notification carries, as the system UI does.
 */
class ReadAloudMediaSessionInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun readAloudController(): MediaController {
        val notifications = rule.activity.getSystemService(NotificationManager::class.java)
        var token: MediaSession.Token? = null
        rule.waitUntil(5_000) {
            token = notifications.activeNotifications.firstOrNull {
                it.notification.channelId == "read_aloud" && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
            }?.notification?.extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION)
            token != null
        }
        return MediaController(rule.activity, assertNotNull(token).let { token!! })
    }

    @Test fun sessionIsPlayingAndPauseStopsTheReading() = runBlocking {
        rule.activity.getSystemService(NotificationManager::class.java).cancelAll()
        val stopped = CompletableDeferred<Unit>()
        val lease = AndroidSpeechPlaybackService.acquire(rule.activity) { stopped.complete(Unit) }
        try {
            val controller = readAloudController()
            assertEquals("読み上げ", controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(PlaybackState.STATE_PLAYING, controller.playbackState?.state)
            // With no reader registered a pause from outside still ends the reading, as before 9-4.
            controller.transportControls.pause()
            withTimeout(5_000) { stopped.await() }
        } finally {
            lease.close()
        }
    }

    @Test fun aRegisteredReaderGetsPauseNextAndPreviousAndShowsItsThread() = runBlocking {
        rule.activity.getSystemService(NotificationManager::class.java).cancelAll()
        val stopped = CompletableDeferred<Unit>()
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val registration = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            ReadAloudMediaControl.register(
                ReadAloudMediaControl.State("スレの題", "虹裏", isPlaying = true, index = 11, total = 80),
                ReadAloudMediaControl.Handlers({ calls += "play" }, { calls += "pause" }, { calls += "stop" },
                    { calls += "next" }, { calls += "previous" }))
        }
        val lease = AndroidSpeechPlaybackService.acquire(rule.activity) { stopped.complete(Unit) }
        try {
            val controller = readAloudController()
            rule.waitUntil(5_000) { controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == "スレの題" }
            assertEquals(PlaybackState.STATE_PLAYING, controller.playbackState?.state)
            val actions = controller.playbackState!!.actions
            assertEquals(PlaybackState.ACTION_SKIP_TO_NEXT, actions and PlaybackState.ACTION_SKIP_TO_NEXT)
            assertEquals(PlaybackState.ACTION_SKIP_TO_PREVIOUS, actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            assertEquals(0L, actions and PlaybackState.ACTION_SEEK_TO)
            controller.transportControls.pause()
            rule.waitUntil(5_000) { "pause" in calls }
            controller.transportControls.skipToNext()
            rule.waitUntil(5_000) { "next" in calls }
            controller.transportControls.skipToPrevious()
            rule.waitUntil(5_000) { "previous" in calls }
            // A pause goes to the reader; it does not end the protected reading.
            org.junit.Assert.assertFalse(stopped.isCompleted)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { registration.unregister() }
            lease.close()
        }
    }

    private fun readAloudNotificationShown(): Boolean =
        rule.activity.getSystemService(NotificationManager::class.java).activeNotifications.any {
            it.notification.channelId == "read_aloud" && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }

    /**
     * ふたちゃ and 互換 close their lease when paused: the notification and session stay (paused) so the reading can
     * be resumed from outside; play reaches the reader; the reader going away removes the notification.
     */
    @Test fun aPausedReaderKeepsTheNotificationUntilItGoesAway() = runBlocking {
        rule.activity.getSystemService(NotificationManager::class.java).cancelAll()
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val registration = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            ReadAloudMediaControl.register(
                ReadAloudMediaControl.State("スレの題", isPlaying = true, index = 0, total = 3),
                ReadAloudMediaControl.Handlers({ calls += "play" }, {}, { calls += "stop" }, {}, {}))
        }
        try {
            val lease = AndroidSpeechPlaybackService.acquire(rule.activity) {}
            readAloudController()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                registration.publish(ReadAloudMediaControl.State("スレの題", isPlaying = false, index = 0, total = 3))
            }
            lease.close()
            rule.letTimePass(1_000)
            org.junit.Assert.assertTrue(readAloudNotificationShown())
            val controller = readAloudController()
            rule.waitUntil(5_000) { controller.playbackState?.state == PlaybackState.STATE_PAUSED }
            controller.transportControls.play()
            rule.waitUntil(5_000) { "play" in calls }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { registration.unregister() }
            rule.waitUntil(5_000) { !readAloudNotificationShown() }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { registration.unregister() }
        }
    }

    /** 停止 (or a swipe) while held paused stops the paused reader, which has no lease to stop. */
    @Test fun stopWhileHeldPausedStopsTheReader() = runBlocking {
        rule.activity.getSystemService(NotificationManager::class.java).cancelAll()
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val registration = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            ReadAloudMediaControl.register(
                ReadAloudMediaControl.State("スレの題", isPlaying = false, index = 0, total = 3),
                ReadAloudMediaControl.Handlers({}, {}, { calls += "stop" }, {}, {}))
        }
        try {
            AndroidSpeechPlaybackService.acquire(rule.activity) {}.close()
            rule.letTimePass(1_000)
            org.junit.Assert.assertTrue(readAloudNotificationShown())
            rule.activity.startService(android.content.Intent(rule.activity, AndroidSpeechPlaybackService::class.java)
                .setAction(AndroidSpeechPlaybackService.ACTION_STOP))
            rule.waitUntil(5_000) { "stop" in calls && !readAloudNotificationShown() }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { registration.unregister() }
        }
    }

    private fun readAloudNotificationText(): String? =
        rule.activity.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull {
            it.notification.channelId == "read_aloud" && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    /**
     * Phase 9 audit 4: a resume from the paused hold takes its lease in the already-foreground service (no
     * startForegroundService, which Android 12+ refuses from the background): the notification says it is reading
     * again and unplugging headphones stops the reading.
     */
    @Test fun aResumeFromThePausedHoldReadsAgainInTheForegroundService() = runBlocking {
        rule.activity.getSystemService(NotificationManager::class.java).cancelAll()
        val registration = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            ReadAloudMediaControl.register(
                ReadAloudMediaControl.State("スレの題", isPlaying = false, index = 0, total = 3),
                ReadAloudMediaControl.Handlers({}, {}, {}, {}, {}))
        }
        try {
            AndroidSpeechPlaybackService.acquire(rule.activity) {}.close()
            rule.waitUntil(5_000) { readAloudNotificationText() == "一時停止中（通知から再開できます）" }
            val stopped = CompletableDeferred<Unit>()
            val lease = AndroidSpeechPlaybackService.acquire(rule.activity) { stopped.complete(Unit) }
            try {
                rule.waitUntil(5_000) { readAloudNotificationText() == "画面を消しても読み上げを続けます" }
                val listening = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    AndroidSpeechPlaybackService.listensForNoisyForTest()
                }
                org.junit.Assert.assertTrue(listening)
                AndroidSpeechPlaybackService.onAudioBecomingNoisy()
                withTimeout(5_000) { stopped.await() }
            } finally {
                lease.close()
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { registration.unregister() }
        }
    }
}
