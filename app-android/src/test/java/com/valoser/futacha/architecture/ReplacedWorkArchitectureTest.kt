package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a screen makes of the whole history (up to 20,000 rows) is made again at every change of it, and a cancel stops
 * only a loop that asks. ふたったー風's table by address never asked: the replaced one ran on beside the new one, and both
 * were seen running as the memory ran out. So a screen makes such a thing only through `replaceableWork` or
 * `rememberOffMain`, and takes the check they give; the functions over the history take it without a default, so one left
 * out does not compile.
 */
class ReplacedWorkArchitectureTest {
    @Test fun workOverTheHistoryGivesWayOnceReplaced() {
        val breaking = ProductionCode.files.flatMap { file ->
            breaches(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("work over the history that never asks whether it was replaced", emptyList<String>(), breaking)
        assertTrue("no use of the shared part was found: the rule looks at nothing",
            ProductionCode.files.count { "replaceableWork {" in it.text } >= 4)
    }

    @Test fun theRuleFindsTheEarlierForms() {
        assertEquals(1, breaches("val a by produceState(x, history) { value = withContext(AppDispatchers.parsing) { drawerView(history) } }").size)
        assertEquals(1, breaches("val a by produceState(x, m) { value = kotlinx.coroutines.withContext(com.a.AppDispatchers.parsing) { titleKeys(historyByUrl) } }").size)
        assertEquals(1, breaches("LaunchedEffect(h) { shown = withContext(Dispatchers.Default) { index(histories) } }").size)
        assertEquals(1, breaches("val a = rememberOffMain(memo, listOf(h), null) { _, _ -> rows(history) }").size)
        assertEquals(1, breaches("value = replaceableWork { _ -> rows(history) }").size)
        assertEquals(1, breaches("value = replaceableWork { rows(history) }").size)
        assertEquals(1, breaches("fun rows(history: List<ThreadHistoryEntry>, ensureActive: () -> Unit = {}): Int = 0").size)
        assertEquals(emptyList<String>(), breaches("value = replaceableWork { ensureActive -> rows(history, ensureActive) }"))
        assertEquals(emptyList<String>(), breaches("val a = rememberOffMain(memo, k, null) { _, ensureActive -> rows(history, ensureActive) }"))
        assertEquals(emptyList<String>(), breaches("LaunchedEffect(h) { shown = withContext(AppDispatchers.parsing) { index(posts) } }"))
    }

    private fun breaches(code: String): List<String> {
        val found = mutableListOf<String>()
        EFFECT.findAll(code).forEach { effect ->
            val open = blockAfterArguments(code, effect.range.last) ?: return@forEach
            val body = code.substring(open, closing(code, open))
            OFF_MAIN.findAll(body).forEach { off ->
                val block = body.substring(off.range.last, closing(body, off.range.last))
                if (HISTORY.containsMatchIn(block) && "ensureActive" !in block) found += "withContext over the history: ${line(block)}"
            }
        }
        MEMO.findAll(code).forEach { memo ->
            val open = blockAfterArguments(code, memo.range.last) ?: return@forEach
            if (!Regex("""\{\s*\w+,\s*(?!_\b)\w+\s*->""").matchesAt(code, open) && !code.startsWith("{ (", open)) found += "rememberOffMain: ${line(code.substring(open))}"
        }
        SHARED.findAll(code).forEach { shared ->
            val name = Regex("""\{\s*(\w+)\s*->""").matchAt(code, shared.range.last)?.groupValues?.get(1)
            val body = code.substring(shared.range.last, closing(code, shared.range.last))
            if (name == null || name == "_" || Regex("""\b$name\b""").findAll(body).count() < 2) found += "replaceableWork: ${line(body)}"
        }
        WITH_DEFAULT.findAll(code).filter { "List<ThreadHistoryEntry>" in it.value || "ClassicHistoryEntry>" in it.value }
            .forEach { found += "a check with a default: ${line(it.value)}" }
        return found
    }

    private fun line(text: String) = text.replace(Regex("""\s+"""), " ").take(100)

    /** The `{` of the block that follows the arguments whose `(` is at [from]. */
    private fun blockAfterArguments(code: String, from: Int): Int? {
        val end = closing(code, from)
        var at = end
        while (at < code.length && code[at].isWhitespace()) at++
        return at.takeIf { it < code.length && code[it] == '{' }
    }

    /** One past the bracket that closes the one at [open]. */
    private fun closing(code: String, open: Int): Int {
        var depth = 0
        for (at in open until code.length) when (code[at]) {
            '(', '{', '[' -> depth++
            ')', '}', ']' -> if (--depth == 0) return at + 1
        }
        return code.length
    }

    private companion object {
        val EFFECT = Regex("""\b(?:produceState|LaunchedEffect)\b(?:<[^(]*>)?\(""")
        val OFF_MAIN = Regex("""withContext\([\w.]*Dispatchers\.\w+\)\s*\{""")
        val MEMO = Regex("""(?<!fun <K, T> )\brememberOffMain\(""")
        val SHARED = Regex("""(?<!fun <T> )\breplaceableWork\s*\{""")
        val HISTORY = Regex("""\bhistor(?:y|ies)\b(?!\.)|\bhistoryBy\w+|\b\w*Histor(?:y|ies)\b(?![.(])|\bdrawerEntries\b""")
        val WITH_DEFAULT = Regex("""\bfun\s[^)]*?ensureActive: \(\) -> Unit = \{""")
    }
}
