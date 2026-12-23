package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An effect ends, and starts again, as one of its keys changes. One that sets its own key and then waits (a scroll, a
 * read, a delay) is ended in that wait: the pictures' list asked to be moved to the picture last seen, took the request
 * away first, and stayed where it was. What the effect waits for comes first, its key last.
 */
class EffectEndsItselfArchitectureTest {
    private val waits = Regex(
        """\b(?:delay|scrollToItem|animateScroll\w*|scrollTo|withContext|await|join|showSnackbar|withFrameNanos|scrollUnlessHeld|collect|animateTo|snapTo|moveDrawerUnlessHeld)\b""" +
            """|\.first\s*[{(]|\bdrawerState\.(?:open|close)\b""",
    )

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == '(' || code[i] == '{') depth++
            else if (code[i] == ')' || code[i] == '}') { depth--; if (depth == 0) return i }
        }
        return code.length
    }

    /** Where the block (or the arguments) around [at] opens. */
    private fun around(code: String, at: Int): Int {
        var depth = 0
        for (i in at - 1 downTo 0) {
            if (code[i] == ')' || code[i] == '}') depth++
            else if (code[i] == '(' || code[i] == '{') { if (depth == 0) return i; depth-- }
        }
        return 0
    }

    private fun effects(code: String) = Regex("""\bLaunchedEffect\s*\(""").findAll(code).mapNotNull { call ->
        val end = close(code, call.range.last)
        val open = code.indexOf('{', end).takeIf { it >= 0 && code.substring(end + 1, it).isBlank() } ?: return@mapNotNull null
        code.substring(call.range.last + 1, end) to code.substring(open, close(code, open) + 1)
    }.toList()

    private fun endsItself(code: String): List<String> = effects(code).flatMap { (keys, body) ->
        Regex("""(?<![\w.])[a-z]\w*""").findAll(keys).map { it.value }.toSet().filter { key ->
            Regex("""(?<![\w.])(?<!val )(?<!var )$key(?:\.value)?\s*=(?!=)""").findAll(body).any { waitsAfter(body, it.range) }
        } + // Telling its owner the command is done: the owner takes it, the effect's key, away at once.
            Regex("""\bon\w*(?:Consumed|Handled)(?=\()""").findAll(body).filter { waitsAfter(body, it.range) }.map { it.value }.distinct()
    }

    /** Whether the effect [body] still waits after what stands at [set]. */
    private fun waitsAfter(body: String, set: IntRange): Boolean {
        val block = around(body, set.first)
        if (body[block] != '{') return false // a named argument
        // To the end of the effect, unless it is left in the same block.
        val here = body.substring(set.last, close(body, block))
        val left = Regex("""\breturn@LaunchedEffect\b""").find(here)?.range?.first
        return waits.containsMatchIn(if (left == null) here + body.substring(otherWays(body, close(body, block))) else here.take(left))
    }

    /** Past the `else` branches of the block that closes at [end]: they do not run after it. */
    private fun otherWays(code: String, end: Int): Int {
        var at = minOf(end + 1, code.length)
        while (true) {
            val other = Regex("""\s*else\b[^{\n]*\{""").matchAt(code, at) ?: return at
            at = minOf(close(code, other.range.last) + 1, code.length)
        }
    }

    @Test fun anEffectDoesNotSetItsOwnKeyBeforeItWaits() {
        val codes = ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
        assertTrue("the effects were found", codes.sumOf { effects(it.second).size } >= 200)
        val found = codes.associate { (name, code) -> name to endsItself(code) }.filterValues { it.isNotEmpty() }
        assertEquals("the wait ends as the key changes", KNOWN, found)
        assertEquals(listOf("target"), endsItself("LaunchedEffect(state, target) { val at = target; target = null; state.scrollToItem(at) }"))
        assertEquals(listOf("onCommandConsumed"), endsItself("LaunchedEffect(Key(args.command)) { args.onCommandConsumed(command); when (command.action) { Open -> { drawerState.open() } } }"))
        assertEquals(emptyList<String>(), endsItself("LaunchedEffect(command) { when (command.action) { Open -> { drawerState.open() } }; args.onCommandConsumed(command) }"))
        assertEquals(emptyList<String>(), endsItself("LaunchedEffect(state, target) { state.scrollToItem(target); target = null }"))
        assertEquals(emptyList<String>(), endsItself("LaunchedEffect(asked) { if (!asked) { asked = false; return@LaunchedEffect }; delay(1) }"))
        assertEquals("the other branch", emptyList<String>(), endsItself("LaunchedEffect(at) { if (q) { at = 0 } else if (m) { state.scrollToItem(1) } }"))
        assertEquals("after both", listOf("at"), endsItself("LaunchedEffect(at) { if (q) { at = 0 } else if (m) { a() }; state.scrollToItem(1) }"))
        assertEquals(emptyList<String>(), endsItself("LaunchedEffect(id) { load(id = id); delay(1) }"))
    }

    private companion object {
        /** [KeptAttachment] waits only for work that goes on without the effect, and starts it before the key changes. */
        val KNOWN = mapOf("KeptAttachment.kt" to listOf("notRead"))
    }
}
