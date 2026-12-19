package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The time of the last clear of everything is never removed: a restored or reopened row is excepted alone
 * (`classicHistoryKeptKey`). Removing the clear's time for one restored row let every other row the clear deleted come
 * back from a copy that still held it.
 *
 * The rule, over the production code: nothing deletes the tombstone `CLASSIC_HISTORY_CLEARED_MARKER` (only a newer
 * clear replaces it).
 */
class HistoryClearKeptArchitectureTest {
    private val lifted = Regex("""delete\w*\s*\(\s*(?:[\w.]+\.)?CLASSIC_HISTORY_CLEARED_MARKER\s*\)""")

    private fun found(name: String, text: String) = lifted.findAll(text).map { "$name: ${it.value}" }.toList()

    @Test
    fun theTimeOfTheLastClearIsNeverRemoved() {
        assertEquals(emptyList<String>(), ProductionCode.files.flatMap { found(it.nameWithExtension, blankCommentsAndStrings(it.text)) })
    }

    @Test
    fun theRuleFindsTheEarlierForm() {
        assertEquals(1, found("X.kt", "db.deleteHistoryTombstone(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER)").size)
        assertEquals(1, found("X.kt", "db.deleteHistoryTombstone(CLASSIC_HISTORY_CLEARED_MARKER)").size)
        assertEquals(0, found("X.kt", "db.putHistoryTombstone(com.valoser.futacha.shared.classic.CLASSIC_HISTORY_CLEARED_MARKER)").size)
    }
}
