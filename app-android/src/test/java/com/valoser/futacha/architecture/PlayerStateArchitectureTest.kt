package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A player's state shown to the person (playing, buffering, idle) is decided from the playback state and the playing flag
 * read together in `onEvents` (`videoPlayerStateOf`), never by one of their own callbacks alone: the playing flag's
 * callback came after the buffering one and turned a video waiting for its buffer into Idle. A listener that only
 * releases something at the end (`onPlaybackStateChanged` with no state told) is listed.
 */
class PlayerStateArchitectureTest {
    /** File → why its own callback is not a state shown. */
    private val notAState = mapOf(
        "AppVideoAudio.kt" to "releases the audio focus hold when the video ends; it tells no state",
    )

    @Test fun aPlayersStateIsReadFromBothValuesTogether() {
        val callbacks = ProductionCode.files.filter { file ->
            Regex("""override\s+fun\s+on(IsPlayingChanged|PlaybackStateChanged)\s*\(""").containsMatchIn(blankCommentsAndStrings(file.text))
        }.map { it.nameWithExtension }
        assertEquals("state decided by one callback alone", emptyList<String>(), callbacks - notAState.keys)
        assertEquals("listed files that no longer have one", emptySet<String>(), notAState.keys - callbacks.toSet())
        val player = ProductionCode.files.single { it.nameWithExtension == "PlatformVideoPlayer.kt" }.text
        assertTrue("the player reads both together", "videoPlayerStateOf(player.playbackState, player.isPlaying)" in player)
    }
}
