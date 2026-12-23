package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A row swiped away stays hidden only when its removal took: the visible row is the list's. futacha's history row
 * settled at "dismissed" through `confirmValueChange`, so a failed delete left it swiped away with the entry still
 * listed (toshiaki's drawer row collapsed to nothing the same way; it now waits for a `ToshiakiRowRemoval`'s answer).
 * A Material swipe box calls its removal from `onDismiss` and snaps back; no `confirmValueChange` decides the row.
 */
class SwipeRemovalArchitectureTest {
    private val decided = Regex("""rememberSwipeToDismissBoxState\s*\([^)]*confirmValueChange""")

    private fun found(name: String, code: String): List<String> = decided.findAll(code)
        .map { "$name:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }.toList()

    @Test fun noSwipeBoxHidesItsRowBeforeTheRemovalTook() {
        val all = ProductionCode.files.filter { it.extension == "kt" }.flatMap { found(it.name, blankCommentsAndStrings(it.text)) }
        assertEquals("a swipe box decides its row in confirmValueChange: call the removal in onDismiss and snap back", emptyList<String>(), all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val dismissState = rememberSwipeToDismissBoxState(
                positionalThreshold = ::historyDismissThresholdDistance,
                confirmValueChange = { value ->
                    if (value == SwipeToDismissBoxValue.StartToEnd) latestOnDismissed(latestEntry)
                    true
                }
            )
        """.trimIndent()
        assertEquals(listOf("X:1"), found("X", blankCommentsAndStrings(earlier)))
        assertEquals(emptyList<String>(), found("X", blankCommentsAndStrings("val s = rememberSwipeToDismissBoxState(positionalThreshold = ::t)")))
    }
}
