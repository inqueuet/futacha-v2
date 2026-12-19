package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A probe of a thread answers ThreadPresence (alive, gone, unknown), never a Boolean: two Booleans with opposite meanings
 * stood for it, and "not alive" from a failed or busy-server probe was read as deleted.
 */
class ThreadPresenceArchitectureTest {
    private val booleanProbe = Regex("""\bfun\s+(?:[\w.]+\.)?(probe\w*)\s*\([^)]*\)\s*:\s*Boolean\b""")

    @Test fun noProbeAnswersABoolean() {
        val found = ProductionCode.files.flatMap { file ->
            booleanProbe.findAll(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:${it.groupValues[1]}" }.toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            suspend fun probeThreadExists(threadUrl: String): Boolean = false
            override suspend fun probeThreadGone(threadUrl: String): Boolean {
        """
        assertEquals(listOf("probeThreadExists", "probeThreadGone"), booleanProbe.findAll(earlier).map { it.groupValues[1] }.toList())
        assertEquals(0, booleanProbe.findAll("suspend fun probeThread(threadUrl: String): ThreadPresence").count())
    }
}
