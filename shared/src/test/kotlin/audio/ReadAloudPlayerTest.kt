package com.valoser.futacha.shared.audio

import android.os.Looper
import androidx.media3.common.Player
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class ReadAloudPlayerTest {
    @BeforeTest fun noLock() = com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(false)

    @AfterTest fun reset() {
        ReadAloudMediaControl.resetForTest()
        com.valoser.futacha.shared.service.TitlesOutsideTheApp.resetForTest()
    }

    /**
     * With the app lock set, the lock screen's controls (and the shade, Bluetooth, a car) show no thread title and no
     * board, whether the lock was set before the reading or during it; taken off, they come back.
     */
    @Test fun theLockKeepsTheTitleAndBoardOffTheControls() {
        val registration = ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("スレの題", "虹裏", isPlaying = true, index = 11, total = 80),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {})
        )
        com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(true)
        player.setActive(true); idle()
        assertEquals("読み上げ", player.mediaMetadata.title.toString())
        assertNull(player.mediaMetadata.artist)
        assertEquals("12／80", player.mediaMetadata.subtitle.toString())
        com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(false); idle()
        assertEquals("スレの題", player.mediaMetadata.title.toString())
        assertEquals("虹裏", player.mediaMetadata.artist.toString())
        com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(true); idle()
        assertEquals("読み上げ", player.mediaMetadata.title.toString(), "a lock set during the reading left the title shown")
        assertNull(player.mediaMetadata.artist)
        registration.unregister()
    }

    private var stopsWithoutReader = 0
    private val player = ReadAloudPlayer(Looper.getMainLooper()) { stopsWithoutReader++ }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun inactiveIsIdleAndEmpty() {
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(0, player.mediaItemCount)
        player.setActive(true)
        player.setActive(false)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(0, player.mediaItemCount)
    }

    @Test fun withoutReaderShowsTheOldTitleAndPauseStops() {
        player.setActive(true)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.playWhenReady)
        assertEquals("読み上げ", player.mediaMetadata.title.toString())
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        player.pause(); idle()
        assertEquals(1, stopsWithoutReader)
        player.stop(); idle()
        assertEquals(2, stopsWithoutReader)
    }

    @Test fun readerGetsTheButtonsAndItsStateIsShown() {
        val log = mutableListOf<String>()
        val registration = ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("スレの題", "虹裏", isPlaying = true, index = 11, total = 80),
            ReadAloudMediaControl.Handlers({ log += "play" }, { log += "pause" }, { log += "stop" }, { log += "next" }, { log += "previous" })
        )
        player.setActive(true); idle()
        assertEquals("スレの題", player.mediaMetadata.title.toString())
        assertEquals("虹裏", player.mediaMetadata.artist.toString())
        assertEquals("12／80", player.mediaMetadata.subtitle.toString())
        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        player.pause(); idle()
        assertEquals(listOf("pause"), log)
        assertEquals(0, stopsWithoutReader)
        registration.publish(ReadAloudMediaControl.State("スレの題", "虹裏", isPlaying = false, index = 11, total = 80)); idle()
        assertFalse(player.playWhenReady)
        player.play(); idle()
        player.seekToNext(); idle()
        player.seekToPrevious(); idle()
        player.stop(); idle()
        assertEquals(listOf("pause", "play", "next", "previous", "stop"), log)
        // Stop also ends the protected reading in the service, whoever is registered.
        assertEquals(1, stopsWithoutReader)
    }

    @Test fun readerLeavingGoesBackToTheDefault() {
        val registration = ReadAloudMediaControl.register(ReadAloudMediaControl.State("題"),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {}))
        player.setActive(true); idle()
        registration.unregister(); idle()
        assertEquals("読み上げ", player.mediaMetadata.title.toString())
        assertNull(player.mediaMetadata.subtitle)
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
    }

    /** Audit 1: the button keeps the requested state until the reader reports it, instead of flickering back. */
    @Test fun playPauseWaitsForTheReaderInsteadOfFlickering() {
        val registration = ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("題", isPlaying = true),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {})
        )
        player.setActive(true); idle()
        assertTrue(player.playWhenReady)
        player.pause(); idle()
        assertFalse(player.playWhenReady, "the pause shows while the reader is still stopping")
        registration.publish(ReadAloudMediaControl.State("題", isPlaying = false)); idle()
        assertFalse(player.playWhenReady)
        // A reader that never follows: after the timeout the reader's own state is shown again.
        player.play(); idle()
        assertTrue(player.playWhenReady)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertFalse(player.playWhenReady)
    }

    /** Audit 2: a second tap while the first is pending must not show the reader's old state for a moment. */
    @Test fun aSecondTapWhileWaitingDoesNotFlicker() {
        ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("題", isPlaying = true),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {})
        )
        player.setActive(true); idle()
        player.pause(); idle()
        val shown = mutableListOf<Boolean>()
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { shown += playWhenReady }
        })
        player.pause(); idle()
        assertEquals(emptyList(), shown)
        assertFalse(player.playWhenReady)
    }

    /** Audit 2: release drops the pending timeout too. */
    @Test fun releaseRemovesThePendingTimeout() {
        ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("題", isPlaying = true),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {})
        )
        player.setActive(true); idle()
        player.pause(); idle()
        player.release(); idle()
        assertTrue(shadowOf(Looper.getMainLooper()).isIdle)
        assertEquals(java.time.Duration.ZERO, shadowOf(Looper.getMainLooper()).nextScheduledTaskTime)
    }

    /** Audit 3: release must not drop the queued completion of a replaced request. */
    @Test fun releaseCompletesAReplacedRequestStillQueued() {
        ReadAloudMediaControl.register(
            ReadAloudMediaControl.State("題", isPlaying = true),
            ReadAloudMediaControl.Handlers({}, {}, {}, {}, {})
        )
        player.setActive(true); idle()
        player.pause(); idle()
        player.pause()
        assertEquals(1, player.queuedCompletionCountForTest)
        player.release()
        assertEquals(0, player.queuedCompletionCountForTest)
    }
}
