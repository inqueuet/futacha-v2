package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `yield()` is no wait for the screen to be composed again: it only lets other work of the dispatcher go first, and the
 * rows a filter hides or shows are laid out at the next frame. ふたばー's jump from its marks cleared the filter, yielded,
 * looked the post up in the rows as they still were, and went to another post. A scroll that depends on new rows is an
 * effect on those rows (it runs once they are there).
 *
 * So a `yield()` in a screen is never followed, in the same block, by a scroll or a read of the latest rows. The places
 * kept scroll to the rows the same effect just set or was started by.
 */
class YieldAsRecompositionArchitectureTest {
    private val known = mapOf(
        // The filter's own effect scrolls to the anchor among the rows it has just set, and the opening's effect restarts
        // by the rows' number: both put the reader back where the row was, and a frozen mode's look is not changed here.
        "ToshiakiThreadEffects.kt" to 2,
    )

    @Test fun noScrollTakesAYieldForANewComposition() {
        val screens = ProductionCode.files.filter { "/ui/" in it.path.replace('\\', '/') }
        assertTrue(screens.any { "yield()" in it.text })
        val found = screens.map { it.nameWithExtension to yieldsBeforeAScroll(it.text) }.filter { it.second > 0 }.sumByName()
        assertEquals("a yield before a scroll or a read of the latest rows: make it an effect on the rows", known, found)
    }

    @Test fun theRuleFindsTheEarlierJump() {
        assertEquals(1, yieldsBeforeAScroll("scope.launch {\n filter = null\n yield()\n val at = latestRows.value.indexOf(post)\n list.scrollToItem(at)\n}"))
        assertEquals(0, yieldsBeforeAScroll("for (row in rows) { if (n % 64 == 0) yield() }\nscope.launch { list.scrollToItem(0) }"))
        assertEquals(0, yieldsBeforeAScroll("scope.launch { yield()\n popup = post }"))
    }

    private fun yieldsBeforeAScroll(source: String): Int {
        val code = blankCommentsAndStrings(source)
        return Regex("""(?<!\w)yield\(\)""").findAll(code).count { call ->
            var depth = 0
            var end = call.range.last + 1
            while (end < code.length && depth >= 0) { when (code[end]) { '{' -> depth++; '}' -> depth-- }; end++ }
            Regex("""\b(?:animateScroll|scroll)\w*\s*[({]|\blatest(?:Rows|Posts|Items|VisiblePosts)\b""").containsMatchIn(code.substring(call.range.last + 1, end))
        }
    }
}
