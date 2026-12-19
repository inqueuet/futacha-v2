package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A failure to play a video reaches the screen that shows it: the players take their error callback with no default, and
 * no place passes one that does nothing. The video editor's check of an exported video passed none, so a video this
 * device could not play said nothing and looked like one still loading.
 */
class VideoPlaybackErrorArchitectureTest {
    private val defaulted = Regex("""\bonPlaybackError\s*:\s*\([^)]*\)\s*->\s*Unit\s*=""")
    private val ignored = Regex("""\bonPlaybackError\s*=\s*\{\s*(?:_\s*->\s*)?\}""")

    private fun findings(name: String, code: String): List<String> =
        (defaulted.findAll(code).map { "$name: a default" } + ignored.findAll(code).map { "$name: ignored" }).toList()

    @Test fun everyPlaceThatShowsAVideoHandlesItsFailure() {
        val files = ProductionCode.files
        assertTrue(files.size > 1000)
        val player = files.single { it.nameWithExtension == "PlatformVideoPlayer.kt" }
        assertEquals("the players and their inner steps take the callback", 4,
            Regex("""\bonPlaybackError\s*:""").findAll(blankCommentsAndStrings(player.text)).count())
        val found = files.flatMap { findings(it.nameWithExtension, blankCommentsAndStrings(it.text)) }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        assertEquals(1, findings("a", "    onPlaybackError: (VideoPlaybackError) -> Unit = {},").size)
        assertEquals(1, findings("a", "PlatformVideoPlayer(url, Modifier, onPlaybackError = {})").size)
        assertEquals(1, findings("a", "PlatformVideoPlayer(url, onPlaybackError = { _ -> })").size)
        assertEquals(0, findings("a", "PlatformVideoPlayer(url, onPlaybackError = { outputCheck.failedToPlay() })").size)
        assertEquals(0, findings("a", "    onPlaybackError: (VideoPlaybackError) -> Unit,").size)
    }
}
