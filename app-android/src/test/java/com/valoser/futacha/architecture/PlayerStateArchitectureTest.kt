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
        assertTrue("the player reads both together", "videoPlayerStateOf(player.playbackState, player.isPlaying, wasReady)" in player)
    }

    /** The player itself and the pure rules beside it: where the states are made and their meaning is written down. */
    private val comparesStates = setOf("PlatformVideoPlayer.kt", "VideoPlayerSupport.kt")

    /**
     * A screen asks a state what it means (`holdsControls`, `showsPoster`...), each answered for every state with no
     * `else`. Compared with one state, a new one falls on the wrong side unseen: "not Ready" took a moment's wait for data
     * for a stopped video, and the controls and the still picture came up over a playing one in three modes.
     */
    @Test fun noScreenComparesThePlayersStateItself() {
        val comparison = Regex("""(==|!=|\bin\b|\bis\b|->)\s*(com\.valoser\.futacha\.shared\.ui\.board\.)?VideoPlayerState\.(?!Rebuffering\b)\w+|VideoPlayerState\.\w+\s*(==|!=|->|,\s*VideoPlayerState)""")
        fun of(code: String) = comparison.findAll(blankCommentsAndStrings(code)).map { it.value }.toList()
        val found = ProductionCode.files.filter { it.nameWithExtension !in comparesStates }
            .flatMap { file -> of(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("a player's state compared in a screen", emptyList<String>(), found)
        assertEquals(4, listOf("state != VideoPlayerState.Ready", "VideoPlayerState.Error == next", "VideoPlayerState.Idle -> 1",
            "state == com.valoser.futacha.shared.ui.board.VideoPlayerState.Ready").count { of(it).isNotEmpty() })
        assertTrue(of("mutableStateOf(VideoPlayerState.Buffering); playbackState = VideoPlayerState.Buffering").isEmpty())
        assertTrue("the screens that hold a state are read", ProductionCode.files.count { "VideoPlayerState.Buffering" in it.text } > comparesStates.size)
    }
}
