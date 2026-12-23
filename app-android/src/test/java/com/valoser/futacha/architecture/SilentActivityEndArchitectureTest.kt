package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A failure is not an empty block, nor just the end of the screen: the viewer of saved pages closed, or did nothing at
 * a tap, with no word of why (a file taken away, a page too large, no app for a link). What a failure means is written
 * where it is received: told, or the reason it is not.
 */
class SilentActivityEndArchitectureTest {
    private val silent = Regex("""\bonFailure\s*(?:=\s*(?:\{\s*(?:_\s*->\s*)?(?:finish\(\)\s*)?\}|::finish\b)|\(?\s*\{\s*(?:_\s*->\s*)?(?:finish\(\)\s*)?\})""")

    @Test fun noFailureIsAnEmptyBlockOrOnlyTheScreensEnd() {
        val handled = ProductionCode.files.sumOf { Regex("""\bonFailure\b""").findAll(it.text).count() }
        assertTrue("found only $handled failures handled", handled >= 100)
        val found = ProductionCode.files.filter { silent.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals("failures nobody is told of", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierViewer() {
        for (code in listOf("open(uri, onFailure = {})", "open(uri, onFailure = ::finish)", "open(uri, onFailure = { finish() })", "r.onFailure { }", "r.onFailure { _ -> finish() }")) {
            assertTrue(code, silent.containsMatchIn(code))
        }
        for (code in listOf("open(uri, onFailure = { tell(it) })", "r.onFailure { giveUp(it) }", "open(uri, onFailure = onFailure)")) {
            assertTrue(code, !silent.containsMatchIn(code))
        }
    }
}
