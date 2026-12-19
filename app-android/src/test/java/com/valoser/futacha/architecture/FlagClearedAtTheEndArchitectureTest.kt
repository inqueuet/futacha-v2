package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A busy flag set before a `launch` and cleared only in a `finally` inside it stays on for good when the launch is
 * cancelled before it starts (its scope ended first): the block, and its `finally`, never run. The toshiaki settings
 * kept their backup flag for the whole process that way, and twelve other places did the same with flags held by a
 * holder or an Activity.
 *
 * The rule: such a flag is cleared by `launchAlwaysCleaning` (its clean-up runs however the job ends). The one form
 * allowed is a flag in a plain `remember` launched on the same composable's `rememberCoroutineScope()`: the flag and
 * the scope leave together, so nothing is left to see it.
 */
class FlagClearedAtTheEndArchitectureTest {
    private val sources by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    private fun closing(text: String, open: Int): Int {
        val pair = mapOf('(' to ')', '{' to '}', '[' to ']')
        val stack = ArrayDeque<Char>()
        for (i in open until text.length) {
            val c = text[i]
            if (c in pair) stack.addLast(pair.getValue(c))
            else if (stack.isNotEmpty() && c == stack.last()) {
                stack.removeLast()
                if (stack.isEmpty()) return i + 1
            }
        }
        return text.length
    }

    /** "file:flag" for each flag set true before a plain launch that clears it in a `finally`, outside the allowed form. */
    private fun found(name: String, text: String): List<String> =
        Regex("""(?<![\w.])(\w+)(?:\??\.value)?\s*=\s*true\b""").findAll(text).mapNotNull { set ->
            val flag = set.groupValues[1]
            val after = text.substring(set.range.last + 1, minOf(text.length, set.range.last + 600))
            val launch = Regex("""(?:(\w+)\s*\.\s*)?(?<![\w])launch\s*(?:\([^)]*\))?\s*\{""").find(after) ?: return@mapNotNull null
            val between = after.substring(0, launch.range.first)
            if (between.count { it == '}' } > between.count { it == '{' }) return@mapNotNull null
            val open = set.range.last + 1 + launch.range.last
            val body = text.substring(open, closing(text, open))
            val clearedInFinally = Regex("""finally\s*\{[^}]*\b${Regex.escape(flag)}(?:\??\.value)?\s*=\s*false""").containsMatchIn(body)
            if (!clearedInFinally) return@mapNotNull null
            val receiver = launch.groupValues[1]
            val plainRemember = Regex(
                """(?:var|val)\s+${Regex.escape(flag)}\b[^\n]*(?:by|=)\s*(?:androidx\.compose\.runtime\.)?remember\s*(?:\([^)]*\))?\s*\{"""
            ).containsMatchIn(text)
            val composableScope = receiver.isNotEmpty() && Regex(
                """val\s+${Regex.escape(receiver)}\s*=\s*(?:androidx\.compose\.runtime\.)?rememberCoroutineScope\s*\("""
            ).containsMatchIn(text)
            "$name:$flag".takeIf { !(plainRemember && composableScope) }
        }.distinct().toList()

    @Test
    fun noFlagIsClearedOnlyInsideALaunchThatMayNeverStart() {
        val all = sources.flatMap { (name, text) -> found(name, text) }
        assertEquals("flags cleared only inside a launch's finally (use launchAlwaysCleaning)", emptyList<String>(), all)
        assertTrue("the shared part is used", sources.count { (_, text) -> "launchAlwaysCleaning(" in text } >= 10)
    }

    @Test
    fun theRuleFindsTheEarlierForms() {
        fun check(text: String) = found("X.kt", blankCommentsAndStrings(text))
        // A process-wide flag, through a delegated local (the toshiaki backup pickers).
        assertEquals(listOf("X.kt:backupInProgress"), check("""
            var backupInProgress by ToshiakiSettingsWork.backup
            fun go() { backupInProgress = true
                lastingScope.launch { try { work() } finally { backupInProgress = false } } }
        """))
        // A flag handed in, cleared in the launch's finally (the toshiaki settings' safe launcher).
        assertEquals(listOf("X.kt:running"), check("""
            fun launchSafely(running: MutableState<Boolean>?, block: suspend () -> Unit) { running?.value = true
                scope.launch { try { block() } finally { running?.value = false } } }
        """))
        // A holder's flag on a scope handed in.
        assertEquals(listOf("X.kt:busy"), check("""
            class Entry(private val scope: CoroutineScope) { var busy by mutableStateOf(false)
                fun start() { busy = true
                    scope.launch { try { look() } finally { busy = false } } } }
        """))
        // A flag in remember on an Activity's scope.
        assertEquals(listOf("X.kt:checking"), check("""
            var checking by remember { mutableStateOf(false) }
            checking = true
            lifecycleScope.launch { try { read() } finally { checking = false } }
        """))
        // Allowed: plain remember on the composable's own scope; and the shared part.
        assertEquals(emptyList<String>(), check("""
            val scope = rememberCoroutineScope()
            var saving by remember { mutableStateOf(false) }
            saving = true
            scope.launch { try { save() } finally { saving = false } }
            var busy by mutableStateOf(false)
            busy = true
            scope.launchAlwaysCleaning(cleanUp = { busy = false }) { work() }
        """))
    }
}
