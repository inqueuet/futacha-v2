package com.valoser.futacha.shared.ui.board

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Android player's effects, read from its source: ExoPlayer cannot prepare a video in a unit test, so what a
 * setting change re-runs is pinned here (11-12 checks the behaviour on the emulator).
 */
class PlatformVideoPlayerSourceContractTest {
    private val source = File("src/main/kotlin/ui/board/PlatformVideoPlayer.android.kt").readText()

    // Audit 64: the effect that sets the video up and prepares it was keyed on the auto-play setting, so changing the
    // setting prepared the same video again from the start.
    @Test fun changingAutoPlayDoesNotPrepareTheVideoAgain() {
        // Each effect runs to the next one; the one that calls setMediaItem is the prepare effect.
        val effects = Regex("""LaunchedEffect\(([^)]*)\)""").findAll(source).toList()
        val prepare = effects.indices.firstOrNull { index ->
            val end = effects.getOrNull(index + 1)?.range?.first ?: source.length
            "activePlayer.setMediaItem" in source.substring(effects[index].range.last, end)
        }
        assertTrue(prepare != null, "the effect that prepares the video was not found")
        val keys = effects[prepare].groupValues[1]
        assertFalse("autoPlay" in keys, "prepare effect keys: $keys")
        assertTrue("rememberUpdatedState(options.autoPlay)" in source)
    }

    // Audit 65: the auto-hide time and whether the panel follows the bars were applied only when the view was made.
    @Test fun thePanelSettingsFollowChangesOnTheOpenPlayer() {
        val update = source.substringAfter("update = { view ->").substringBefore("modifier = modifier")
        assertTrue("controllerShowTimeoutMs = timeout" in update, "the update block does not apply the auto-hide time")
        assertTrue("if (currentFollowChrome)" in source)
        assertFalse("if (options.controlsFollowChrome)" in source)
    }

    @Test @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun aTimeoutThatIsNotSetIsThePlatformPlayersOwn() {
        kotlin.test.assertEquals(androidx.media3.ui.PlayerControlView.DEFAULT_SHOW_TIMEOUT_MS, videoControllerShowTimeoutMillis(null))
        kotlin.test.assertEquals(0, videoControllerShowTimeoutMillis(0))
        kotlin.test.assertEquals(3_500, videoControllerShowTimeoutMillis(3_500))
    }
}
