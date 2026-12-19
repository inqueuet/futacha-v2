package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A value shown for a while (a notice, a highlight) is timed by its show, not by its value (`TimedShowState`, `shows`).
 * A timer keyed by the text, or one that ends the value when it still equals what it showed, also ends a later show of
 * the same value: a second jump to one post lost its highlight early, and the same notice shown again went early.
 *
 * The rule: no `LaunchedEffect` keyed by a value that, after a `delay`, sets that value to null or dismisses or clears
 * without saying which show (unless it is keyed by a show); and no `if (x == y) x = …` right after a `delay`.
 */
class TimedShowArchitectureTest {
    @Test fun noTimerEndsAShowByItsValue() {
        val breaking = ProductionCode.files.flatMap { file ->
            breaches(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("timers that end a show by its value", emptyList<String>(), breaking)
        assertTrue("the part is seen", ProductionCode.files.any { it.nameWithExtension == "TimedShow.kt" })
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            LaunchedEffect(jumpHighlightedPostId) { if (jumpHighlightedPostId != null) { kotlinx.coroutines.delay(2500); jumpHighlightedPostId = null } }
            LaunchedEffect(message, isAppUnlocked) {
                val shownMessage = message ?: return@LaunchedEffect
                delay(toshiakiAppNoticeMillis(shownMessage))
                if (message == shownMessage) message = null
            }
            LaunchedEffect(message) { delay(5_000); dismiss() }
            LaunchedEffect(notice) { if (notice != null) { delay(5000); runtime.clearNotice() } }
            scope.launch {
                highlight = index
                kotlinx.coroutines.delay(1_000)
                if (highlight == index) highlight = null
            }
        """
        assertEquals(6, breaches(earlier).size)
        val now = """
            LaunchedEffect(show) { delay(5_000); dismiss() }
            LaunchedEffect(this, show, running) { delay(millis(shownValue)); endShow(show) }
            LaunchedEffect(notice) { notice?.let { shown -> delay(5000); runtime.clearNotice(shown) } }
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    private fun breaches(code: String): List<String> {
        val found = mutableListOf<String>()
        EFFECT.findAll(code).forEach { match ->
            val keys = match.groupValues[1].split(',').map { it.trim() }.filter { NAME.matches(it) }.map { it.substringAfterLast('.') }
            if (keys.any { it == "show" || it == "shows" }) return@forEach
            val block = block(code, match.range.last)
            val delayAt = block.indexOf("delay(")
            if (delayAt < 0) return@forEach
            val after = block.substring(delayAt)
            val endsByValue = keys.any { key -> Regex("""\b${Regex.escape(key)}\s*=\s*null""").containsMatchIn(after) }
            if (endsByValue || (keys.isNotEmpty() && BLIND_END.containsMatchIn(after))) found += match.value.take(80)
        }
        COMPARE_CLEAR.findAll(code).forEach { found += it.value.trim().take(80) }
        return found
    }

    private fun block(code: String, open: Int): String {
        var depth = 0
        var at = open
        while (at < code.length) {
            when (code[at]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return code.substring(open, at + 1) } }
            at++
        }
        return code.substring(open)
    }

    private val EFFECT = Regex("""LaunchedEffect\(([^)]*)\)\s*\{""")
    private val NAME = Regex("""[\w.]+""")
    private val BLIND_END = Regex("""\b(dismiss|clear\w*|hide\w*|onDismiss)\s*\(\s*\)""")
    private val COMPARE_CLEAR = Regex("""delay\([^\n]*\)[^\n]*\n(?:[^\n]*\n){0,2}?\s*if \(([\w.]+) == ([\w.]+)\) \1 = """)
}
