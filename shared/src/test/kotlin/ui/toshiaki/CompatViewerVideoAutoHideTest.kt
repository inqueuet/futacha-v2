package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.board.VideoPlayerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

/** aimg seq46: 「動画の操作パネルを自動で隠す」 hides the panel once the video plays. */
class CompatViewerVideoAutoHideTest {
    @Test
    fun theSwitchOnHidesOnlyAPlayingVideosChrome() {
        val on = toshiakiViewerBehaviour(mapOf(classicPreferenceStorageKey("viewer", TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY) to "ON"))
            .videoOptions.controlsAutoHideMillis ?: 0
        assertEquals(TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_MILLIS, on)
        assertTrue(toshiakiViewerShouldAutoHideVideoChrome(true, VideoPlayerState.Ready, true, on))
        assertFalse(toshiakiViewerShouldAutoHideVideoChrome(true, VideoPlayerState.Buffering, true, on))
        assertFalse(toshiakiViewerShouldAutoHideVideoChrome(true, VideoPlayerState.Idle, true, on))
        assertFalse(toshiakiViewerShouldAutoHideVideoChrome(false, VideoPlayerState.Ready, true, on))
        assertFalse(toshiakiViewerShouldAutoHideVideoChrome(true, VideoPlayerState.Ready, false, on))
    }

    @Test
    fun theSwitchOffKeepsThePanelUntilATap() {
        val off = toshiakiViewerBehaviour(emptyMap()).videoOptions.controlsAutoHideMillis ?: 0
        assertFalse(toshiakiViewerShouldAutoHideVideoChrome(true, VideoPlayerState.Ready, true, off))
    }
}
