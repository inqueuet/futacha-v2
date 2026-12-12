package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.board.VideoPlayerState
import kotlin.test.*

class CompatViewerKeepScreenOnTest {
    @Test fun onlyThePlayingVideoOnTheShownPageKeepsTheScreenOn() {
        assertTrue(toshiakiViewerKeepsScreenOn(true, VideoPlayerState.Ready))
        // Ready is reported only while playing; paused or ended is Idle.
        for (state in listOf(VideoPlayerState.Idle, VideoPlayerState.Buffering, VideoPlayerState.Error)) {
            assertFalse(toshiakiViewerKeepsScreenOn(true, state), "$state")
        }
        assertFalse(toshiakiViewerKeepsScreenOn(false, VideoPlayerState.Ready))
    }
}
