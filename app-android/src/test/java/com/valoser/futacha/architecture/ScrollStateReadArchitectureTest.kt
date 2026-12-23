package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A scroll position that changes every frame (`layoutInfo`, `firstVisibleItemScrollOffset`,
 * `currentPageOffsetFraction`) is not read where a composable composes: read there, every frame of a swipe composes the
 * whole scope again. The media viewer's pages each read the pager's `layoutInfo` to know whether they were shown, so a
 * swipe composed every page (pictures and players) at the frame rate. Read it in `derivedStateOf`, an effect, a draw or
 * layout block, or a lambda handed on (run later, not while composing). Compose's own check sees only the values marked
 * `@FrequentlyChangingValue`, and the pager's `layoutInfo` is not.
 *
 * Where a read runs is decided by the blocks around it, inside out: a block of a capitalized composable composes; the
 * standard library's in-place blocks and `remember` run where they are; an effect, a local function and any other
 * lambda run later.
 */
class ScrollStateReadArchitectureTest {
    @Test fun aFrameByFrameScrollValueIsNotReadWhileComposing() {
        val reads = ProductionCode.files.sumOf { READ.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the scroll reads were found: $reads", reads >= 10)
        val found = ProductionCode.files.flatMap { file -> readsWhileComposing(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("frame-by-frame scroll values read while composing", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            @Composable fun Preview(pagerState: PagerState) {
                HorizontalPager(state = pagerState, key = { it }) { virtualPage ->
                    val isVisible = virtualPage == pagerState.settledPage ||
                        pagerState.layoutInfo.visiblePagesInfo.any { it.index == virtualPage }
                    Box(Modifier.fillMaxSize()) { }
                }
                val atTop = remember(listState) { listState.firstVisibleItemScrollOffset == 0 }
            }
        """.trimIndent()
        assertEquals(listOf("layoutInfo", "firstVisibleItemScrollOffset"), readsWhileComposing(earlier))
        val later = """
            @Composable fun Preview(pagerState: PagerState, listState: LazyListState) {
                HorizontalPager(state = pagerState) { virtualPage ->
                    val isVisible by remember(pagerState, virtualPage) {
                        derivedStateOf { pagerState.layoutInfo.visiblePagesInfo.any { it.index == virtualPage } }
                    }
                }
                SideEffect { listState.requestScrollToItem(0, listState.firstVisibleItemScrollOffset) }
                LaunchedEffect(Unit) { listState.layoutInfo.visibleItemsInfo.size }
                val thumb = rememberIndicator(isScrolling = { listState.isScrollInProgress }) { viewport -> listState.layoutInfo.totalItemsCount }
                fun anchorY(position: Int): Int = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.offset ?: 0
                Box(Modifier.graphicsLayer { translationX = pagerState.currentPageOffsetFraction })
            }
            fun plain(listState: LazyListState) = listState.layoutInfo.totalItemsCount
        """.trimIndent()
        assertEquals(emptyList<String>(), readsWhileComposing(later))
    }

    private companion object {
        val READ = Regex("""\.(layoutInfo|firstVisibleItemScrollOffset|currentPageOffsetFraction)\b""")
        private val IN_PLACE = setOf(
            "remember", "let", "run", "also", "apply", "with", "key", "any", "all", "none", "map", "mapNotNull", "filter",
            "first", "firstOrNull", "count", "forEach", "sumOf", "maxOfOrNull", "minOfOrNull", "takeIf", "takeUnless",
            "fold", "associate", "groupBy", "buildList",
        )
        private val EFFECTS = setOf("SideEffect", "LaunchedEffect", "DisposableEffect")
        private val FUNCTION = Regex("""\bfun\s+[\w.<>, ]*\s*\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)[^{}=;]*$""")
        private val EXPRESSION_FUNCTION = Regex("""\bfun\s+\w+\s*\([^{}]*\)\s*(?::\s*[\w<>?., ]+)?\s*=[^{}]*$""")

        fun readsWhileComposing(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return READ.findAll(code).filter { whileComposing(code, it.range.first) }.map { it.groupValues[1] }.toList()
        }

        private fun whileComposing(code: String, at: Int): Boolean {
            if (EXPRESSION_FUNCTION.containsMatchIn(code.substring((at - 400).coerceAtLeast(0), at))) {
                // An expression-bodied function: a local one runs when it is called, a top one is checked as a function.
                val start = (at - 400).coerceAtLeast(0) + EXPRESSION_FUNCTION.find(code.substring((at - 400).coerceAtLeast(0), at))!!.range.first
                return composable(code, start) && !local(code, start)
            }
            var depth = 0
            var index = at
            while (index > 0) {
                index--
                when (code[index]) {
                    '}' -> depth++
                    '{' -> if (depth > 0) depth-- else {
                        val before = code.substring((index - 3000).coerceAtLeast(0), index)
                        FUNCTION.find(before)?.let { return composable(code, (index - 3000).coerceAtLeast(0) + it.range.first) }
                        val name = ownerOf(code, index)
                        when {
                            name in EFFECTS -> return false
                            name.firstOrNull()?.isUpperCase() == true -> return true
                            name in IN_PLACE -> Unit
                            else -> return false
                        }
                    }
                }
            }
            return false
        }

        private fun composable(code: String, functionAt: Int) = "@Composable" in code.substring((functionAt - 250).coerceAtLeast(0), functionAt)

        /** Whether the function at [functionAt] is declared inside a block that is no class or object body (a local one). */
        private fun local(code: String, functionAt: Int): Boolean {
            var depth = 0
            var index = functionAt
            while (index > 0) {
                index--
                when (code[index]) {
                    '}' -> depth++
                    '{' -> if (depth > 0) depth-- else {
                        return !Regex("""\b(?:class|object|interface)\b[^{}]*$""").containsMatchIn(code.substring((index - 400).coerceAtLeast(0), index))
                    }
                }
            }
            return false
        }

        /** The name of the call whose block opens at [brace] (past its brackets), or empty. */
        private fun ownerOf(code: String, brace: Int): String {
            var at = brace - 1
            while (at >= 0 && code[at].isWhitespace()) at--
            if (at >= 0 && code[at] == ')') {
                var depth = 0
                while (at >= 0) {
                    when (code[at]) { ')' -> depth++; '(' -> { depth--; if (depth == 0) break } }
                    at--
                }
                at--
                while (at >= 0 && code[at].isWhitespace()) at--
            }
            val end = at + 1
            while (at >= 0 && (code[at].isLetterOrDigit() || code[at] == '_')) at--
            return code.substring(at + 1, end)
        }
    }
}
