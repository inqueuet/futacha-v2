package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoPlayerSupportTest {
    /** A decoder retry of a paused video stays paused even with auto-play on; auto-play applies to a first start only. */
    @Test
    fun softwareDecoderRetryKeepsThePausedState() {
        fun plays(autoPlay: Boolean, retryWasPlaying: Boolean?) =
            videoStartOf(null, retryWasPlaying?.let { 1_000L }, retryWasPlaying, autoPlay, screenShown = true).playWhenReady
        assertFalse(plays(autoPlay = true, retryWasPlaying = false))
        assertTrue(plays(autoPlay = false, retryWasPlaying = true))
        assertTrue(plays(autoPlay = true, retryWasPlaying = null))
        assertFalse(plays(autoPlay = false, retryWasPlaying = null))
    }

    @Test
    fun videoPreview_doesNotAutoplay() {
        assertFalse(FUTACHA_VIDEO_PREVIEW_AUTOPLAY)
    }

    @Test
    fun referenceViewerDoubleTapSeeksTenSecondsAndClampsAtMediaEdges() {
        assertEquals(10_000L, REFERENCE_VIDEO_SEEK_STEP_MILLIS)
        assertEquals(15_000L, resolveReferenceVideoDoubleTapPosition(5_000L, 30_000L, true))
        assertEquals(0L, resolveReferenceVideoDoubleTapPosition(5_000L, 30_000L, false))
        assertEquals(30_000L, resolveReferenceVideoDoubleTapPosition(25_000L, 30_000L, true))
        assertEquals(15_000L, resolveReferenceVideoDoubleTapPosition(25_000L, 30_000L, false))
        assertEquals(Long.MAX_VALUE, resolveReferenceVideoDoubleTapPosition(Long.MAX_VALUE, -1L, true))
    }

    @Test
    fun resolveVideoPreviewChromeState_maps_preview_ui_flags() {
        val idle = resolveVideoPreviewChromeState(VideoPlayerState.Idle)
        assertFalse(idle.isBuffering)
        assertFalse(idle.showsError)
        assertTrue(idle.showsCloseButton)

        val ready = resolveVideoPreviewChromeState(VideoPlayerState.Ready)
        assertFalse(ready.isBuffering)
        assertFalse(ready.showsError)
        assertFalse(ready.showsCloseButton)
        assertFalse(ready.showsControlPanel)

        val readyTouched = resolveVideoPreviewChromeState(VideoPlayerState.Ready, controlsVisible = true)
        assertTrue(readyTouched.showsCloseButton)
        assertTrue(readyTouched.showsControlPanel)

        val error = resolveVideoPreviewChromeState(VideoPlayerState.Error)
        assertFalse(error.isBuffering)
        assertTrue(error.showsError)
        assertTrue(error.showsCloseButton)
        assertTrue(error.showsControlPanel)
    }

    @Test
    fun extractVideoUrlExtension_ignores_query_and_lowercases() {
        assertEquals("mp4", extractVideoUrlExtension("https://example.com/movie.MP4?token=1"))
        assertEquals("webm", extractVideoUrlExtension("//example.com/video.webm"))
        assertEquals("", extractVideoUrlExtension("https://example.com/noext"))
    }

    @Test
    fun iosPlaybackBackendRoutesAppleContainersToAvPlayerAndKeepsWebmInWebView() {
        assertEquals(
            IosVideoPlaybackBackend.AV_PLAYER,
            resolveIosVideoPlaybackBackend("https://example.com/movie.MP4?token=1")
        )
        assertEquals(
            IosVideoPlaybackBackend.AV_PLAYER,
            resolveIosVideoPlaybackBackend("file:///saved/clip.mov")
        )
        assertEquals(
            IosVideoPlaybackBackend.AV_PLAYER,
            resolveIosVideoPlaybackBackend("https://example.com/clip.m4v")
        )
        assertEquals(
            IosVideoPlaybackBackend.WEB_VIEW,
            resolveIosVideoPlaybackBackend("https://example.com/movie.webm")
        )
        assertEquals(
            IosVideoPlaybackBackend.WEB_VIEW,
            resolveIosVideoPlaybackBackend("https://example.com/video")
        )
    }

    @Test
    fun playbackErrorFormatsBoundedCodeAndReasonForViewer() {
        assertEquals(
            "エラー: ERROR_CODE_DECODING_FAILED (4003) / decoder unavailable",
            formatVideoPlaybackError(
                VideoPlaybackError(
                    code = "ERROR_CODE_DECODING_FAILED (4003)",
                    message = "decoder\nunavailable"
                )
            )
        )
        assertEquals(null, formatVideoPlaybackError(VideoPlaybackError()))
    }

    @Test
    fun videoMediaInfoFormatsTheTechnicalRowsShownByTheReferenceViewer() {
        assertEquals(
            listOf(
                "映像コーデック: video/webm",
                "Codec ID: vp09.00.10.08",
                "Profile: 0",
                "Level: 1.0",
                "解像度: 1920 × 1080",
                "フレームレート: 30 fps",
                "ビットレート: 2500 kbps",
                "音声コーデック: audio/opus",
                "サンプルレート: 48000 Hz",
                "チャンネル数: 2",
                "長さ: 12.5 秒"
            ),
            formatVideoMediaInfoLines(
                VideoMediaInfo(
                    videoCodec = "video/webm",
                    codecId = "vp09.00.10.08",
                    profile = "0",
                    level = "1.0",
                    width = 1920,
                    height = 1080,
                    frameRate = 30f,
                    bitrate = 2_500_000,
                    audioCodec = "audio/opus",
                    sampleRate = 48_000,
                    channelCount = 2,
                    durationMillis = 12_500
                )
            )
        )
    }

    @Test
    fun codecIdsExposeReferenceProfileAndLevelRows() {
        assertEquals(
            VideoCodecProfileLevel(profile = "High", level = "3.0"),
            parseVideoCodecProfileLevel("avc1.64001E")
        )
        assertEquals(
            VideoCodecProfileLevel(profile = "0", level = "1.0"),
            parseVideoCodecProfileLevel("vp09.00.10.08")
        )
    }

    @Test
    fun resolveReadyVideoPlayerState_and_normalizeVolume_match_expected_behavior() {
        assertEquals(VideoPlayerState.Ready, videoPlayerStateOf(androidx.media3.common.Player.STATE_READY, true, wasReady = false))
        assertEquals(VideoPlayerState.Idle, videoPlayerStateOf(androidx.media3.common.Player.STATE_READY, false, wasReady = false))

        assertEquals(0f, normalizeVideoPlayerVolume(0.8f, isMuted = true))
        assertEquals(0f, normalizeVideoPlayerVolume(-1f, isMuted = false))
        assertEquals(1f, normalizeVideoPlayerVolume(2f, isMuted = false))
        assertEquals(0.35f, normalizeVideoPlayerVolume(0.35f, isMuted = false))
    }

    @Test
    fun resolveVideoPlayerWebSyncState_normalizesVolumeAndKeepsControlState() {
        assertEquals(
            VideoPlayerWebSyncState(
                isMuted = true,
                volume = 0f,
                areControlsVisible = false
            ),
            resolveVideoPlayerWebSyncState(
                volume = 0.8f,
                isMuted = true,
                areControlsVisible = false
            )
        )
        assertEquals(
            VideoPlayerWebSyncState(
                isMuted = false,
                volume = 1f,
                areControlsVisible = true
            ),
            resolveVideoPlayerWebSyncState(
                volume = 2f,
                isMuted = false,
                areControlsVisible = true
            )
        )
    }

    @Test
    fun shouldApplyVideoPlayerWebSyncState_skipsAppliedAndPendingStates() {
        val nextState = VideoPlayerWebSyncState(
            isMuted = false,
            volume = 0.9f,
            areControlsVisible = true
        )

        assertTrue(
            shouldApplyVideoPlayerWebSyncState(
                appliedState = null,
                pendingState = null,
                nextState = nextState
            )
        )
        assertFalse(
            shouldApplyVideoPlayerWebSyncState(
                appliedState = nextState,
                pendingState = null,
                nextState = nextState
            )
        )
        assertFalse(
            shouldApplyVideoPlayerWebSyncState(
                appliedState = null,
                pendingState = nextState,
                nextState = nextState
            )
        )
        assertTrue(
            shouldApplyVideoPlayerWebSyncState(
                appliedState = nextState,
                pendingState = null,
                nextState = nextState.copy(areControlsVisible = false)
            )
        )
    }

    /** L116: the embedded (WebM) player gets the loop option, and only an autoplay option starts it. */
    @Test
    fun webVideoScriptsCarryLoopAndOnlyAutoplayStartsPlayback() {
        val sync = buildWebVideoSyncJavaScript(resolveVideoPlayerWebSyncState(0.5f, isMuted = false, areControlsVisible = true, loop = true))
        assertTrue("v.loop=true;" in sync, sync)
        assertTrue("v.loop=false;" in buildWebVideoSyncJavaScript(resolveVideoPlayerWebSyncState(0.5f, false, true)))
        assertTrue("v.play()" in buildWebVideoStartJavaScript(loop = false, autoPlay = true))
        assertFalse("v.play()" in buildWebVideoStartJavaScript(loop = true, autoPlay = false))
    }

    /**
     * The state is the same whatever order the playback state and the playing flag change in: a playing video that
     * runs out of buffer is Buffering, not Idle, and an error's idle changes nothing (the error callback tells it).
     * Before, the playing flag's own callback came after the buffering one and said Idle.
     */
    @Test
    fun aStateReadTogetherDoesNotDependOnTheOrderOfItsChanges() {
        val player = androidx.media3.common.Player::class.java
        val states = listOf("STATE_IDLE", "STATE_BUFFERING", "STATE_READY", "STATE_ENDED").map { player.getField(it).getInt(null) }
        for (state in states) for (playing in listOf(true, false)) for (wasReady in listOf(true, false)) {
            val expected = when (state) {
                androidx.media3.common.Player.STATE_BUFFERING -> if (wasReady) VideoPlayerState.Rebuffering else VideoPlayerState.Buffering
                androidx.media3.common.Player.STATE_READY -> if (playing) VideoPlayerState.Ready else VideoPlayerState.Idle
                androidx.media3.common.Player.STATE_ENDED -> VideoPlayerState.Idle
                else -> null
            }
            assertEquals(expected, videoPlayerStateOf(state, playing, wasReady), "$state $playing $wasReady")
        }
        // Playing, then out of buffer: the batch is BUFFERING with isPlaying false, in either order.
        assertEquals(VideoPlayerState.Rebuffering, videoPlayerStateOf(androidx.media3.common.Player.STATE_BUFFERING, false, wasReady = true))
    }

    /**
     * Reported: the controls came up during a video as if it had been tapped. Every order of up to four states told
     * after playing began, with the controls hidden or opened by the person at any point: only a stop (paused, ended,
     * failed, opening another) brings them up, and only playing begun after a stop hides them.
     */
    @Test
    fun aWaitForDataNeitherBringsUpNorHidesTheControls() {
        fun sweep(left: Int, visible: Boolean, settled: VideoPlayerState) {
            if (left == 0) return
            for (opened in setOf(visible, true)) for (next in VideoPlayerState.entries) {
                val after = videoControlsAfter(opened, settled, next)
                val expected = when {
                    next.holdsControls -> true
                    next == VideoPlayerState.Rebuffering || settled == VideoPlayerState.Ready -> opened
                    else -> false
                }
                assertEquals(expected, after, "$opened, $settled, then $next")
                sweep(left - 1, after, if (next == VideoPlayerState.Rebuffering) settled else next)
            }
        }
        sweep(4, visible = false, settled = VideoPlayerState.Ready)
        val waiting = resolveVideoPreviewChromeState(VideoPlayerState.Rebuffering)
        assertTrue(waiting.isBuffering)
        assertFalse(waiting.showsControlPanel)
        assertFalse(waiting.showsCloseButton)
        assertTrue(resolveVideoPreviewChromeState(VideoPlayerState.Rebuffering, controlsVisible = true).showsControlPanel)
    }

    /** A screen drawn again for another reason leaves the panel alone: it may have hidden itself or been opened since. */
    @Test
    fun thePanelIsShownOrHiddenOncePerChange() {
        val controls = AppliedVideoControls()
        assertEquals(
            listOf(VideoControlsCommand.SHOW, VideoControlsCommand.LEAVE, VideoControlsCommand.HIDE, VideoControlsCommand.LEAVE, VideoControlsCommand.SHOW),
            listOf(true, true, false, false, true).map(controls::next)
        )
        controls.forget() // another player on the panel
        assertEquals(listOf(VideoControlsCommand.SHOW, VideoControlsCommand.LEAVE), listOf(true, true).map(controls::next))
    }
}
