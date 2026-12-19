package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A `pointerInput` gesture keeps running across compositions: its block is restarted only when one of its keys
 * changes. A local function or a function-typed parameter it calls is the one of the composition that started it, with
 * the values that composition captured (a viewer page composed before it was swiped to saved the page that was current
 * then; a pull kept its first trigger distance after the density changed).
 *
 * So inside a `pointerInput` block, a local function or a function-typed parameter is called only through a
 * `rememberUpdatedState` holder, or when it is one of the block's keys. A holder of a local function holds a lambda
 * that calls it, never a reference to it (LocalFunctionReferenceArchitectureTest: the reference keeps the first
 * composition's values). A parameter named `latest…` is a holder the
 * caller passes (a modifier factory cannot remember one of its own).
 *
 * The same holds for values: a value the composition computed (a width in px from the density and a setting, a pass
 * chosen from a flag) is the one of the composition that started the block. The ftutter tab strip kept its first width
 * after only the tab width setting changed, and dragged tabs by the old width. So a block reads, of the values its
 * function declared before it, only its keys and what is remembered (`remember…`, whose own keys are among the block's).
 */
class GestureCallbackArchitectureTest {
    @Test fun aGestureCallsOnlyTheNewestFunctions() {
        val stale = ProductionCode.files.filter { "pointerInput(" in it.text }.flatMap { file ->
            staleCalls(file.text).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("call these through rememberUpdatedState: $stale", emptyList<String>(), stale)
    }

    @Test fun theRuleFindsTheEarlierViewerLongPress() {
        val earlier = """
            @Composable
            fun Viewer(onClose: () -> Unit) {
                val current = posts.getOrNull(pagerState.currentPage)
                fun longPress() { save(current) }
                Box(Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { longPress() }) })
                Box(Modifier.pointerInput(Unit) { awaitEachGesture { onClose() } })
            }
        """.trimIndent()
        assertEquals(listOf("5 longPress", "6 onClose"), staleCalls(earlier))
        val fixed = """
            @Composable
            fun Viewer(onClose: () -> Unit, latestSettle: (Float) -> Unit) {
                fun longPress(url: String) { save(url) }
                val latestLongPress by rememberUpdatedState { url: String -> longPress(url) }
                val latestOnClose by rememberUpdatedState(onClose)
                Box(Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { latestLongPress(url) }) })
                Box(Modifier.pointerInput(onClose) { awaitEachGesture { onClose(); latestSettle(0f) } })
                Box(Modifier.pointerInput(Unit) { fun change(block: () -> Unit) { block() }; change { } })
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), staleCalls(fixed))
    }

    @Test fun aGestureReadsOnlyItsKeysAndRememberedValues() {
        val stale = ProductionCode.files.filter { "pointerInput(" in it.text }.flatMap { file ->
            staleValues(file.text).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("make these keys of the block: $stale", emptyList<String>(), stale)
    }

    @Test fun theRuleFindsTheEarlierTabStripWidth() {
        val earlier = """
            @Composable
            fun Strip(tab: Tab, settings: Settings, post: Post) {
                val widthPx = with(LocalDensity.current) { settings.tabWidth.dp.toPx() }
                val message = remember(post.messageHtml) { post.messageHtml.plain() }
                Box(Modifier.pointerInput(tab.url) { detectDragGestures { drag(widthPx, message) } })
            }
        """.trimIndent()
        assertEquals(listOf("5 message", "5 widthPx"), staleValues(earlier))
        val fixed = """
            @Composable
            fun Strip(tab: Tab, settings: Settings, post: Post) {
                val widthPx = with(LocalDensity.current) { settings.tabWidth.dp.toPx() }
                val message = remember(post.messageHtml) { post.messageHtml.plain() }
                val scope = rememberCoroutineScope()
                val moved = remember { FloatArray(1) }
                val tracker = remember(tab) { VelocityTracker() }
                val latestTap = rememberUpdatedState(onTap)
                Box(Modifier.pointerInput(tab, widthPx, message) {
                    val local = 1
                    detectDragGestures { drag(widthPx, message, local, moved, tracker); scope.launch { latestTap.value() } }
                })
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), staleValues(fixed))
    }

    /** "line name" for each value [text]'s gesture blocks read though the composition may have changed it. */
    private fun staleValues(text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        val functionStart = Regex("""^(?:[\w@]+[ 	]+)*fun[ 	]""", RegexOption.MULTILINE)
        val value = Regex("""\bval\s+(\w+)\s*(?::[^=\n]+)?=\s*([^\n]*)""")
        return Regex("""pointerInput\(([^)]*)\)\s*\{""").findAll(code).flatMap { start ->
            val keys = Regex("""\w+""").findAll(start.groupValues[1]).map { it.value }.toSet()
            val open = start.range.last
            val body = code.substring(open, close(code, open))
            val before = code.substring(0, start.range.first)
            val scope = before.substring(functionStart.findAll(before).lastOrNull()?.range?.first ?: 0)
            val inner = (
                Regex("""\b(?:val|var|fun)\s+(\w+)""").findAll(body) +
                    Regex("""[{(,]\s*(\w+)\s*(?:,\s*\w+\s*)*->""").findAll(body)
                ).map { it.groupValues[1] }.toSet()
            val line = code.substring(0, start.range.first).count { it == '\n' } + 1
            value.findAll(scope).filter { declared ->
                val name = declared.groupValues[1]
                name !in keys && name !in inner && !remembered(declared.groupValues[2], keys) &&
                    Regex("""(?<![\w.])$name\b""").containsMatchIn(body)
            }.map { "$line ${it.groupValues[1]}" }.distinct().sorted()
        }.toList()
    }

    /** A remembered value is the same object for the block's life: `remember…`, its own keys (if any) among [keys]. */
    private fun remembered(initializer: String, keys: Set<String>): Boolean {
        val call = Regex("""^(?:[\w.]+\.)?(remember\w*)\s*(\(([^)]*)\))?""").find(initializer.trim()) ?: return false
        if (call.groupValues[1] != "remember" || call.groups[3] == null) return true
        return Regex("""\w+""").findAll(call.groupValues[3]).all { it.value in keys }
    }

    /** "line name" for each stale call in [text]. */
    private fun staleCalls(text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        val functionParameters = Regex("""\b(\w+)\s*:\s*(?:suspend\s*)?\([^()]*\)\s*->""").findAll(code).map { it.groupValues[1] }
        val localFunctions = Regex("""^[ \t]+fun\s+(\w+)\(""", RegexOption.MULTILINE).findAll(code).map { it.groupValues[1] }
        val holders = Regex("""\bval\s+(\w+)\s+by\s+(?:androidx\.compose\.runtime\.)?rememberUpdatedState\b""").findAll(code)
            .map { it.groupValues[1] }.toSet()
        val callable = (functionParameters + localFunctions).filter { it !in holders && !it.startsWith("latest") }.toSet()
        return Regex("""pointerInput\(([^)]*)\)\s*\{""").findAll(code).flatMap { start ->
            val keys = Regex("""\w+""").findAll(start.groupValues[1]).map { it.value }.toSet()
            val open = start.range.last
            val body = code.substring(open, close(code, open))
            // Names the block declares itself (its own values, functions, lambda and function parameters).
            val inner = (
                Regex("""\b(?:val|var|fun)\s+(\w+)""").findAll(body) +
                    Regex("""[{(,]\s*(\w+)\s*(?:,\s*\w+\s*)*->""").findAll(body) +
                    Regex("""[(,]\s*(\w+)\s*:""").findAll(body)
                ).map { it.groupValues[1] }.toSet()
            val line = code.substring(0, start.range.first).count { it == '\n' } + 1
            callable.filter { it !in keys && it !in inner && Regex("""(?<![\w.])$it\(""").containsMatchIn(body) }
                .sorted().map { "$line $it" }
        }.toList()
    }

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return code.length
    }
}
