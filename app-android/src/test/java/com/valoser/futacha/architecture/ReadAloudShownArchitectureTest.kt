package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What is read aloud is what the screen shows at that moment. A reading that kept the texts of its start read posts that
 * were hidden or deleted since, and one that judged new posts by a rule of its own read what the screen hid. So every
 * place that speaks is listed here with how it asks, and a page of a thread is put on the screen in one place per mode.
 */
class ReadAloudShownArchitectureTest {
    /** Where text goes to a speech engine, and what is asked right before. */
    private val speaking = mapOf(
        "TextSpeaker.kt" to "the engines themselves",
        "FutaberQuoteVoice.kt" to "an engine (the quoted lines apart)",
        "ThreadReadAloudSupport.kt" to "an engine (the quoted lines apart)",
        "FutaberReadAloud.kt" to "the session asks segmentNow",
        "ToshiakiThreadActions.kt" to "the speech snapshot is asked right before whether it is of the posts, rules and pictures of now",
        "ToshiakiSpeechSettingsScreen.kt" to "a fixed sample",
    )

    @Test fun everyPlaceThatSpeaksIsListed() {
        val found = code().filter { (_, text) -> Regex("""\.speak\(""").containsMatchIn(text) }.map { it.first }.toSet()
        assertEquals(emptySet<String>(), found - speaking.keys)
        assertTrue(found.toString(), found.containsAll(setOf("TextSpeaker.kt", "FutaberReadAloud.kt", "ToshiakiThreadActions.kt")))
    }

    @Test fun theSessionAsksRightBeforeItSpeaks() {
        val session = code().single { it.first == "ThreadReadAloudRunnerSupport.kt" }.second
        assertEquals(1, Regex("""callbacks\.speakSegment\(""").findAll(session).count())
        assertTrue(Regex("""segmentNow\(planned\)\?\.let \{ callbacks\.speakSegment\(it\) }""").containsMatchIn(session))
        assertTrue("no default", Regex("""segmentNow: suspend \(ReadAloudSegment\) -> ReadAloudSegment\?,""").containsMatchIn(session))
        val toshiaki = code().single { it.first == "ToshiakiThreadActions.kt" }.second
        assertTrue(Regex("""if \(opening\.hiding\.speechNow\(speechSnapshot\) !== currentSpeechSnapshot\) continue\s+speaker\.speak\(""").containsMatchIn(toshiaki))
    }

    /** ふたばー loads its thread's page in one part, whoever asks (the refresh, the reading waiting for new posts). */
    @Test fun futabersPageIsPutOnTheScreenInOnePart() {
        val futaber = ProductionCode.files.filter { "/ui/futaber/" in it.path.replace('\\', '/') }
            .map { it.nameWithExtension to AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(it.text) }
        val fetching = futaber.filter { (_, text) -> Regex("""\bfetchShownThreadPage\(""").containsMatchIn(text) }.map { it.first }
        assertEquals(listOf("FutaberThreadPages.kt"), fetching)
        val judging = futaber.filter { (_, text) -> Regex("""\bfutaberNgChain\(""").containsMatchIn(text) }.map { it.first }.toSet()
        assertEquals(setOf("FutaberThreadViewSupport.kt", "FutaberShownPosts.kt"), judging)
    }

    private fun code() = ProductionCode.files.map { it.nameWithExtension to AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(it.text) }
}
