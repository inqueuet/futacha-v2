package com.valoser.futacha

import com.valoser.futacha.shared.ui.board.VideoPlaybackOptions
import com.valoser.futacha.shared.ui.board.LocalVideoPlaybackOptions
import androidx.compose.runtime.CompositionLocalProvider
import androidx.media3.common.Player
import com.valoser.futacha.shared.testing.letTimePass
import android.net.Uri
import android.system.Os
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.ui.futaber.FutaberTheme
import com.valoser.futacha.shared.ui.futaber.FutaberThemeMode
import com.valoser.futacha.shared.ui.futaber.FutaberVideoPlayer
import com.valoser.futacha.testing.video.VideoPlaybackFixtures
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The video viewer of ふたばー風モード (the picture viewer's video page): its states and controls. A FIFO keeps the
 * player buffering (a missing file would fail at once), and a missing file shows the failed state.
 */
class FutaberVideoPlayerAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun withBlockingVideoSource(block: (String) -> Unit) {
        val fifo = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "futaber-player-${System.nanoTime()}.mp4")
        Os.mkfifo(fifo.path, "600".toInt(8))
        try {
            block(Uri.fromFile(fifo).toString())
        } finally {
            thread(isDaemon = true) { runCatching { FileOutputStream(fifo).close() } }.join(5_000L)
            fifo.delete()
        }
    }

    @Test
    fun whileTheVideoBuffersTheViewerShowsTheSpinnerAndTheControlsThatStopAndOpenTheBrowser() = withBlockingVideoSource { url ->
        var stopped = 0
        var opened = 0
        rule.setContent {
            FutaberTheme(FutaberThemeMode.Light) {
                FutaberVideoPlayer(
                    videoUrl = url, posterUrl = null, active = true,
                    onStop = { stopped++ }, onOpenExternal = { opened++ }
                )
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("futaber-video-spinner").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("futaber-video-panel").assertIsDisplayed()
        // 音量：ミュートの切り替えと音量の表示。
        rule.onNodeWithText("音量 90%").assertIsDisplayed()
        rule.onNodeWithTag("futaber-video-volume").assertIsDisplayed()
        rule.onNodeWithContentDescription("ミュート").performClick()
        rule.onNodeWithText("ミュート中").assertIsDisplayed()
        rule.onNodeWithContentDescription("ミュート解除").performClick()
        rule.onNodeWithText("音量 90%").assertIsDisplayed()
        // 停止とブラウザで開く。
        rule.onNodeWithTag("futaber-video-external").performClick()
        assertEquals(1, opened)
        rule.onNodeWithTag("futaber-video-stop").performClick()
        assertEquals(1, stopped)
    }

    @Test
    fun aVideoThatCannotPlayShowsTheErrorAndKeepsStopAndTheBrowserButOffersNoVolume() {
        val missing = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "no-such-video.mp4")
        missing.delete()
        var stopped = false
        rule.setContent {
            FutaberTheme(FutaberThemeMode.Light) {
                FutaberVideoPlayer(
                    videoUrl = Uri.fromFile(missing).toString(), posterUrl = null, active = true,
                    onStop = { stopped = true }, onOpenExternal = {}
                )
            }
        }
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("futaber-video-error").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("動画を再生できませんでした").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithTag("futaber-video-volume").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("futaber-video-external").assertIsDisplayed()
        rule.onNodeWithTag("futaber-video-stop").performClick()
        assertTrue(stopped)
    }

    /** The sample plays over and over (its end would keep the controls), so they hide by themselves and a tap brings them back. */
    @Test
    fun aVideoThatPlaysHidesItsControlsAndATapBringsThemBack() {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "futaber-play-${System.nanoTime()}.webm")
        file.writeBytes(VideoPlaybackFixtures.webm())
        try {
            var stopped = false
            rule.setContent {
                FutaberTheme(FutaberThemeMode.Light) {
                    CompositionLocalProvider(LocalVideoPlaybackOptions provides VideoPlaybackOptions(loop = true)) {
                        FutaberVideoPlayer(
                            videoUrl = Uri.fromFile(file).toString(), posterUrl = null, active = true,
                            onStop = { stopped = true }, onOpenExternal = {}
                        )
                    }
                }
            }
            val player = awaitReadyPlayer()
            // Stopped, the controls stay however long it takes.
            rule.letTimePass(6_000)
            rule.onNodeWithTag("futaber-video-panel").assertIsDisplayed()
            rule.onNodeWithTag("futaber-video-mute").performClick()
            rule.runOnIdle { player.play() }
            rule.waitUntil(10_000) { rule.runOnUiThread { player.isPlaying } }
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("futaber-video-panel").fetchSemanticsNodes().isEmpty() }
            assertNoVideoError()
            assertTrue("still playing", rule.runOnUiThread { player.isPlaying })
            rule.onNodeWithTag("futaber-video-player").performClick()
            rule.waitUntil(5_000) { rule.onAllNodesWithTag("futaber-video-panel").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("futaber-video-stop").performClick()
            assertTrue(stopped)
        } finally {
            file.delete()
        }
    }

    private fun player(): Player? = rule.runOnUiThread {
        rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content).findMedia3PlayerView()
            ?.let(::media3PlayerFromView) as Player?
    }

    /** The player with the sample read and ready. A sample this device cannot play fails the test: it then checked nothing. */
    private fun awaitReadyPlayer(): Player {
        rule.waitUntil(20_000) {
            assertNoVideoError()
            player()?.let { player -> rule.runOnUiThread { player.playbackState == Player.STATE_READY } } == true
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("futaber-video-spinner").fetchSemanticsNodes().isEmpty() }
        return checkNotNull(player())
    }

    private fun assertNoVideoError() =
        assertTrue("the sample video failed", rule.onAllNodesWithTag("futaber-video-error").fetchSemanticsNodes().isEmpty())

    @Test
    fun aVideoOpensStoppedAndDoesNotStartPlayingOnItsOwn() {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "futaber-stopped-${System.nanoTime()}.webm")
        file.writeBytes(VideoPlaybackFixtures.webm())
        try {
            rule.setContent {
                FutaberTheme(FutaberThemeMode.Light) {
                    FutaberVideoPlayer(
                        videoUrl = Uri.fromFile(file).toString(), posterUrl = null, active = true,
                        onStop = {}, onOpenExternal = {}
                    )
                }
            }
            val player = awaitReadyPlayer()
            // 読み込みが済んでも、再生は始まらない（押して初めて再生する）。
            rule.letTimePass(1_500)
            rule.runOnIdle {
                assertEquals(false, player.playWhenReady)
                assertEquals(false, player.isPlaying)
            }
        } finally {
            file.delete()
        }
    }
}
