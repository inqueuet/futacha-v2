package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A finger on a list refuses a scroll with a CancellationException, and what comes after the scroll in the same work
 * never runs: the cover over the thread stayed, the auto-scroll ended. So in a screen's work a scroll that something
 * depends on (a state set after it, a loop around it) goes through `scrollUnlessHeld`. A suspend function that scrolls
 * outside `scrollUnlessHeld` is a scroll where it is called: ふたったー's helper hid one from this rule.
 */
class HeldListScrollArchitectureTest {
    @Test fun aScrollSomethingDependsOnGoesOnWhenAFingerHasTheList() {
        val scrolls = ProductionCode.files.sumOf { SCROLL.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the scrolls were found: $scrolls", scrolls >= 40)
        val helpers = ProductionCode.files.flatMap { scrollingHelpers(it.text) }.toSet()
        val found = ProductionCode.files.flatMap { file -> endedByAFinger(file.text, helpers).map { "${file.nameWithExtension}: $it" } }
        assertEquals("scrolls whose refusal ends the work around them", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        assertEquals(listOf("scrollToItem", "scrollBy"), endedByAFinger("""
            LaunchedEffect(tab.key, posts.size) {
                target?.let { listState.scrollToItem(it.index) }
                restored = true
            }
            LaunchedEffect(running) {
                while (running) { listState.scrollBy(1f) }
            }
        """))
        assertEquals(emptyList<String>(), endedByAFinger("""
            LaunchedEffect(tab.key) {
                scrollUnlessHeld { listState.scrollToItem(3) }
                restored = true
            }
            scope.launch { asked = true; listState.animateScrollToItem(0) }
        """))
        val helper = """
            private suspend fun LazyListState.toEdge(end: Boolean) { val at = if (end) 1 else 0; animateScrollToItem(at) }
            suspend fun toTop() = scrollUnlessHeld { animateScrollToItem(0) }
            suspend fun toEdgeHeld(list: LazyListState) { scrollUnlessHeld { list.animateScrollToItem(0) } }
        """
        assertEquals(setOf("toEdge"), scrollingHelpers(helper))
        assertEquals(listOf("toEdge"), endedByAFinger("scope.launch {\n    listState.toEdge(true)\n    moving = false\n}", setOf("toEdge")))
    }

    /**
     * A drawer's move stopped by a touch ends the same way: the thread, the board or the settings chosen in it never
     * opened. A move is alone in its work (`launch { drawerState.close() }`), or goes through `moveDrawerUnlessHeld`.
     */
    @Test fun aDrawerMoveIsAloneOrGoesOnWhenATouchStopsIt() {
        val moves = ProductionCode.files.sumOf { DRAWER_MOVE.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the drawers' moves were found: $moves", moves >= 15)
        val found = ProductionCode.files.flatMap { file -> List(endedByATouch(file.text)) { file.nameWithExtension } }
        assertEquals("drawer moves something waits for", listOf("ToshiakiApp.kt"), found) // the effect that only shows drawerPage
        assertEquals(2, endedByATouch("scope.launch {\n drawerState.close()\n onBack()\n}\nclose = { inputs.drawerState.close() }"))
        assertEquals(0, endedByATouch("scope.launch { drawerState.close() }\nmoveDrawerUnlessHeld { drawerState.close() }"))
    }

    /** The auto-scroll's own part keeps the step it is handed from ending with a finger. */
    @Test fun theAutoScrollRunsItsStepThroughThePart() {
        val part = ProductionCode.files.single { it.nameWithExtension == "ClassicThreadUpdatePresentation.kt" }.text
        assertTrue("scrollUnlessHeld { scrollStep() }" in part)
    }

    private companion object {
        val SCROLL = Regex("""\.(scrollToItem|animateScrollToItem|scrollToPage|animateScrollToPage|scrollBy|animateScrollBy|scrollTo|animateScrollTo)\(""")
        val ROOT = Regex("""\b(?:LaunchedEffect|launch|collect|collectLatest)\b\s*(?:\([^{}]*\))?\s*$""")
        val SET_AFTER = Regex("""(?m)^\s*[\w.]+\s*=(?!=)[^\n]*[^,\s]\s*$""")

        val DRAWER_MOVE = Regex("""[\w.]*\bdrawerState\.(?:open|close|snapTo|animateTo)\([^()]*\)""")
        val DRAWER_ALONE = Regex("""(?:\blaunch|\bmoveDrawerUnlessHeld)\s*\{\s*$""")

        /** How many lines of [source] move a drawer with something waiting for the move. */
        fun endedByATouch(source: String): Int {
            val code = blankCommentsAndStrings(source)
            return DRAWER_MOVE.findAll(code).filterNot { move ->
                DRAWER_ALONE.containsMatchIn(code.substring((move.range.first - 80).coerceAtLeast(0), move.range.first)) &&
                    code.substring(move.range.last + 1).trimStart().startsWith("}")
            }.map { move -> code.substring(0, move.range.first).count { it == '\n' } }.distinct().count()
        }

        /** The step handed to `runCompatAutoScroll`, which runs it through `scrollUnlessHeld` itself. */
        private fun inAutoScrollStep(head: String) = head.endsWith("scrollStep =") && "runCompatAutoScroll(" in head

        /** The suspend functions of [source] that scroll by themselves: a finger ends their caller's work too. */
        fun scrollingHelpers(source: String): Set<String> {
            val code = blankCommentsAndStrings(source)
            return Regex("""\bsuspend\s+(?:inline\s+)?fun\s+(?:[\w.<>?]+\.)?(\w+)\s*\(""").findAll(code).filter { declared ->
                val open = code.indexOf('{', declared.range.last).takeIf { it >= 0 } ?: return@filter false
                val between = code.substring(declared.range.last, open)
                if (Regex("""\bfun\b|\bscrollUnlessHeld\s*$""").containsMatchIn(between)) return@filter false
                var depth = 0
                var end = open
                while (end < code.length) { when (code[end]) { '{' -> depth++; '}' -> depth-- }; if (depth == 0) break; end++ }
                val body = code.substring(open, end).replace(Regex("""scrollUnlessHeld\s*\{[^{}]*(?:\{[^{}]*\}[^{}]*)*\}"""), "")
                Regex("""\b(?:scrollToItem|animateScrollToItem|scrollToPage|animateScrollToPage|scrollBy|animateScrollBy|animateScrollTo)\(""").containsMatchIn(body)
            }.map { it.groupValues[1] }.toSet()
        }

        fun endedByAFinger(source: String, helpers: Set<String> = emptySet()): List<String> {
            val code = blankCommentsAndStrings(source)
            val called = if (helpers.isEmpty()) emptySequence() else
                Regex("""(?<!\bfun )(?<!\w)(${helpers.joinToString("|")})\(""").findAll(code)
            return (SCROLL.findAll(code) + called).sortedBy { it.range.first }.filter { scroll ->
                var depth = 0
                var index = scroll.range.first
                while (index > 0) {
                    index--
                    when (code[index]) {
                        '}' -> depth++
                        '{' -> if (depth > 0) depth-- else {
                            val head = code.substring((index - 900).coerceAtLeast(0), index).trimEnd()
                            if (head.endsWith("scrollUnlessHeld") || inAutoScrollStep(head)) return@filter false
                            if (ROOT.containsMatchIn(head)) {
                                var end = index
                                var open = 0
                                while (end < code.length) { when (code[end]) { '{' -> open++; '}' -> open-- }; if (open == 0) break; end++ }
                                val before = code.substring(index, scroll.range.first)
                                return@filter Regex("""\bwhile\b""").containsMatchIn(before) || Regex("""\bcollect\w*\s*$""").containsMatchIn(head) ||
                                    SET_AFTER.containsMatchIn(code.substring(scroll.range.last, end))
                            }
                            if (Regex("""\bfun\b[^{}]*$""").containsMatchIn(head)) return@filter false
                        }
                    }
                }
                false
            }.map { it.groupValues[1] }.toList()
        }
    }
}
