package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The video player is made in one place, and everything made with it (the pins of what it plays, the player, its audio)
 * is handed to OwnedResources as it is made: no release or pin is written by hand there. By hand, a `try` covered only
 * the build, so a failure while making the audio holder or starting it left the player and both pins held, and a failing
 * release of the audio holder skipped the player's own release.
 */
class OwnedPlayerArchitectureTest {
    private val maker = Regex("""\bExoPlayer\.Builder\(""")

    /** `own(...) { x -> x.release() }`: the release of what was owned. */
    private val ownedRelease = Regex("""\{\s*(\w+)\s*->\s*\1\.release\(\)\s*}""")
    private val release = Regex("""\.release\(\)""")

    /** A pin taken (`.retain()`) and owned at once. */
    private val ownedPin = Regex("""\.retain\(\)\??\.let\s*\{\s*own\(""")
    private val pin = Regex("""\.retain\(\)""")

    @Test fun aPlayerIsMadeOnlyByThePlayersPart() {
        val makers = ProductionCode.files.filter { maker.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals(listOf("PlatformVideoPlayer.kt"), makers)
    }

    @Test fun whatIsMadeWithAPlayerIsClosedOnlyByWhatOwnsIt() {
        val file = ProductionCode.files.single { it.nameWithExtension == "PlatformVideoPlayer.kt" }
        assertEquals(emptyList<String>(), handWritten(blankCommentsAndStrings(file.text)))
    }

    /** The rule finds the code it replaced. */
    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val pin = playback?.retain()
            val editPin = editing?.retain()
            val createdPlayer = try { ExoPlayer.Builder(context, renderersFactory).build()
            } catch (failure: Throwable) { pin?.close(); editPin?.close(); throw failure }
            onDispose {
                try { createdAudio.release(); createdPlayer.release() } finally { pin?.close(); editPin?.close() }
            }
        """
        assertEquals(listOf("2 releases by hand", "2 pins by hand"), handWritten(earlier))
        val now = """
            editing?.retain()?.let { own(it) { pinned -> pinned.close() } }
            val createdPlayer = own(ExoPlayer.Builder(context).build()) { made -> made.release() }
        """
        assertTrue(handWritten(now).isEmpty())
    }

    private fun handWritten(code: String): List<String> = buildList {
        val releases = release.findAll(code).count() - ownedRelease.findAll(code).count()
        if (releases > 0) add("$releases releases by hand")
        val pins = pin.findAll(code).count() - ownedPin.findAll(code).count()
        if (pins > 0) add("$pins pins by hand")
    }
}
