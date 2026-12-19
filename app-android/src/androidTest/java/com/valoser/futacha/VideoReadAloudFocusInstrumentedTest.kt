@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.audio.AndroidSpeechPlaybackService
import com.valoser.futacha.shared.ui.board.AppVideoAudio
import com.valoser.futacha.testing.video.VideoPlaybackFixtures
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** L117: this app's video with sound pauses the reading aloud (not stops it), which goes on once the video stops. */
@UnstableApi
class VideoReadAloudFocusInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = File(context.cacheDir, "l117-${System.nanoTime()}.webm")
    private val pauses = AtomicInteger()
    private val resumes = AtomicInteger()
    private val stops = AtomicInteger()
    private var lease: AutoCloseable? = null
    private var exo: ExoPlayer? = null
    private var audio: AppVideoAudio? = null

    @Before fun prepare() {
        file.writeBytes(VideoPlaybackFixtures.webm())
        lease = runBlocking {
            AndroidSpeechPlaybackService.acquire(context,
                onFocusPause = { pauses.incrementAndGet() },
                onFocusResume = { resumes.incrementAndGet() }) { stops.incrementAndGet() }
        }
    }

    @After fun cleanUp() {
        instrumentation.runOnMainSync { audio?.release(); exo?.release() }
        lease?.close()
        file.delete()
    }

    private fun startVideo(audible: Boolean) = instrumentation.runOnMainSync {
        val player = ExoPlayer.Builder(context).build()
        exo = player
        audio = AppVideoAudio(player, audible).also { created ->
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            player.prepare()
            created.player.play()
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            assertTrue(what, SystemClock.uptimeMillis() < end)
            SystemClock.sleep(50)
        }
    }

    @Test fun consecutiveSpeechSessionsDoNotStartOnAServiceThatIsBeingDestroyed() {
        repeat(12) {
            lease?.close()
            lease = runBlocking {
                AndroidSpeechPlaybackService.acquire(context,
                    onFocusPause = { pauses.incrementAndGet() },
                    onFocusResume = { resumes.incrementAndGet() }) { stops.incrementAndGet() }
            }
        }
        assertEquals(0, stops.get())
    }

    @Test fun aVideoHeardPausesTheReadingWhichGoesOnAfterIt() {
        startVideo(audible = true)
        waitFor("The reading paused for the video") { pauses.get() == 1 }
        SystemClock.sleep(1_000) // the video's own focus request has been answered
        assertEquals("The reading was not stopped by the video", 0, stops.get())

        instrumentation.runOnMainSync { audio!!.player.pause() }
        waitFor("The reading goes on once the video is paused") { resumes.get() == 1 }
        assertEquals(0, stops.get())
    }

    /**
     * A video that ended lets the reading go on, and the reading takes the focus back: the video is then no longer set
     * to play, so a seek back (through the part, or on the raw player as the double tap did) does not play it over the
     * reading. Checked because a seek out of the end takes no hold of its own.
     */
    @Test fun aSeekAfterTheEndDoesNotPlayOverTheReading() {
        startVideo(audible = true)
        waitFor("The reading paused for the video") { pauses.get() == 1 }
        waitFor("The video ended and the reading goes on") { resumes.get() == 1 }
        SystemClock.sleep(1_000) // the reading's focus request has been answered
        instrumentation.runOnMainSync {
            assertEquals(androidx.media3.common.Player.STATE_ENDED, exo!!.playbackState)
            assertEquals("The reading took the focus back from the ended video", false, exo!!.playWhenReady)
            audio!!.player.seekTo(0)
            exo!!.seekTo(0)
        }
        SystemClock.sleep(1_500)
        instrumentation.runOnMainSync { assertEquals("The video does not play over the reading", false, exo!!.isPlaying) }
        assertEquals(1, pauses.get())
        assertEquals(0, stops.get())
    }

    @Test fun mutingTheVideoLetsTheReadingGoOn() {
        startVideo(audible = true)
        waitFor("The reading paused for the video") { pauses.get() == 1 }
        instrumentation.runOnMainSync { audio!!.setAudible(false) }
        waitFor("The reading goes on with the video muted") { resumes.get() == 1 }
        assertEquals(0, stops.get())
    }

    @Test fun aMutedVideoPausesNothing() {
        startVideo(audible = false)
        SystemClock.sleep(1_500)
        assertEquals(0, pauses.get())
        assertEquals(0, stops.get())
    }

    /** L161: unplugged headphones stop the reading, also one paused for this app's video, instead of the speaker. */
    @Test fun headphonesUnpluggedStopTheReadingEvenWhilePausedForAVideo() {
        startVideo(audible = true)
        waitFor("The reading paused for the video") { pauses.get() == 1 }
        // What the system's headphones-unplugged broadcast runs (only the system may send that broadcast).
        AndroidSpeechPlaybackService.onAudioBecomingNoisy()
        waitFor("The reading stopped") { stops.get() == 1 }
        instrumentation.runOnMainSync { audio!!.player.pause() }
        SystemClock.sleep(1_000)
        assertEquals("It does not come back after the video", 0, resumes.get())
    }
}
