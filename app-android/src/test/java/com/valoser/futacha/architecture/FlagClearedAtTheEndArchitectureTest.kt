package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A busy flag set before a `launch` and cleared only in a `finally` inside it stays on for good when the launch is
 * cancelled before it starts (its scope ended first): the block, and its `finally`, never run. One cleared at the end of
 * the block with no `finally` stays on after a failure or a cancel raised inside the work, also while the screen that
 * holds it lives (twelve screens' send, import, check and delete buttons stayed disabled that way). The toshiaki settings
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

    /**
     * "file:flag" for each busy mark a plain `launch` clears, outside the allowed form. A mark is set (to true, to a text,
     * or through a call such as `setBusy(key, true)`) before the launch or at the top of its body, and cleared (to false
     * or null) in it: in a `finally`, which never runs when the launch is cancelled before it starts, or at the end of the
     * body with no `finally` at all, which a failure or a cancel raised inside the work skips. A clear inside a branch
     * (`onSuccess { x = null }`) is the work's result, not a mark, and does not count.
     */
    private fun found(name: String, text: String): List<String> =
        Regex("""(?:(\w+|\))\s*\.\s*)?(?<![\w])launch\s*(?:\([^)]*\))?\s*\{""").findAll(text).flatMap { launch ->
            val open = launch.range.last
            val body = text.substring(open, closing(text, open))
            val before = text.substring(maxOf(0, launch.range.first - 600), launch.range.first)
            fun depthAt(i: Int) = body.substring(0, i).let { it.count { c -> c == '{' } - it.count { c -> c == '}' } }
            val finallyRanges = Regex("""finally\s*\{""").findAll(body).map { it.range.last until closing(body, it.range.last) }.toList()
            val clears = Regex("""(?<![\w.])(\w+)(?:\??\.value)?\s*=\s*(false|null)\b|(?<!\w)(set\w+)\((?:[^()]*,\s*)?false\)""").findAll(body)
            clears.mapNotNull { clear ->
                val byCall = clear.groupValues[3].isNotEmpty()
                val flag = if (byCall) clear.groupValues[3] else clear.groupValues[1]
                val inFinally = finallyRanges.firstOrNull { clear.range.first in it }
                // A mark is cleared at the top of the body, or anywhere in a finally there (a finally's clear under a check,
                // `if (generation == mine) busy = false`, is still the mark's clear: the refresh flag hid there).
                val atTop = if (inFinally != null) true else depthAt(clear.range.first) == 1
                if (!atTop) return@mapNotNull null
                val set = when {
                    byCall -> Regex("""(?<!\w)${Regex.escape(flag)}\((?:[^()]*,\s*)?true\)""")
                    clear.groupValues[2] == "false" -> Regex("""(?<![\w.])${Regex.escape(flag)}(?:\??\.value)?\s*=\s*true\b""")
                    else -> Regex("""(?<![\w.])${Regex.escape(flag)}(?:\??\.value)?\s*=(?!=)\s*+(?!null\b)\S""")
                }
                val setBefore = set.findAll(before).lastOrNull()?.let { m ->
                    val between = before.substring(m.range.last)
                    between.count { it == '}' } <= between.count { it == '{' }
                } == true
                val setInBody = set.findAll(body.substring(0, clear.range.first)).any { depthAt(it.range.first) == 1 }
                // The launched job itself is the mark, set just after: `launch(start = LAZY) { … }.also { job = it; it.start() }`.
                val after = text.substring(minOf(text.length, open + body.length)).take(200)
                val setAfter = Regex("""^\s*\.also\s*\{[^}]*(?<![\w.])${Regex.escape(flag)}\s*=\s*it\b""").containsMatchIn(after)
                if (!setBefore && !setInBody && !setAfter) return@mapNotNull null
                val receiver = launch.groupValues[1]
                val plainRemember = Regex(
                    """(?:var|val)\s+${Regex.escape(flag)}\b[^\n]*(?:by|=)\s*(?:androidx\.compose\.runtime\.)?remember\s*(?:\([^)]*\))?\s*\{"""
                ).containsMatchIn(text)
                val composableScope = receiver.isNotEmpty() && Regex(
                    """val\s+${Regex.escape(receiver)}\s*=\s*(?:androidx\.compose\.runtime\.)?rememberCoroutineScope\s*\("""
                ).containsMatchIn(text)
                // Only a `finally` on the screen's own scope is allowed: a cancel before the start comes only when the
                // scope ends, and the flag ends with it. A clear at the end is skipped also while the screen lives (a
                // cancel raised inside the work, as a timeout).
                // A mark set at the top of the body and cleared in its finally is safe too: a cancel before the start
                // skips both.
                "$name:$flag".takeIf {
                    !(inFinally != null && !byCall && plainRemember && composableScope) && !(inFinally != null && setInBody && !setBefore)
                }
            }
        }.distinct().toList()

    /** "file:value" → why the value the rule sees is the work's result, not a mark that guards it. */
    private val results = mapOf(
        "MainActivity.kt:waitingShare" to "kept on purpose when the work is cut off: the share is read again once the screen is made again",
        "AimogeSettingsDialog.kt:editingKey" to "the key editor closes after a save that went through; a failed save keeps it open",
        "WearViewModel.kt:_statusMessage" to "a shown message taken down after a while; a newer message replaces it, nothing waits on it",
    )

    @Test
    fun noFlagIsClearedOnlyInsideALaunchThatMayNeverStart() {
        val all = sources.flatMap { (name, text) -> found(name, text) }
        assertEquals("flags not cleared however the launch ends (use launchAlwaysCleaning)", emptyList<String>(), all - results.keys)
        // Each line of the table is still found: a renamed or removed one would silently stop meaning anything.
        assertEquals(emptyList<String>(), (results.keys - all.toSet()).toList())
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
        // Cleared at the end with no finally, on a scope handed in (a failure or a cancel skips it).
        assertEquals(listOf("X.kt:busy"), check("""
            class Entry(private val scope: CoroutineScope) { var busy by mutableStateOf(false)
                fun start() { busy = true
                    scope.launch { look(); busy = false } } }
        """))
        // A flag set through a call, held by the app's tasks (the futaber thread's remote actions).
        assertEquals(listOf("X.kt:setRemoteBusy"), check("""
            setRemoteBusy(sentFrom, true)
            (appTasks?.scope ?: scope).launch { val result = perform(); setRemoteBusy(sentFrom, false); deliver(result) }
        """))
        // Cleared at the end on the screen's own scope: a cancel raised inside the work skips it (the toshiaki del dialog).
        assertEquals(listOf("X.kt:deleting"), check("""
            val scope = rememberCoroutineScope()
            var deleting by remember { mutableStateOf(false) }
            deleting = true
            scope.launch { runSuspendCatchingPreservingCancellation { send() }; deleting = false }
        """))
        // A text mark set inside the launch and cleared at its end (the futaber MHT import).
        assertEquals(listOf("X.kt:mhtBusy"), check("""
            val scope = rememberCoroutineScope()
            var mhtBusy by remember { mutableStateOf<String?>(null) }
            scope.launch { mhtBusy = "取り込んでいます"; library.import(bytes).onSuccess { notice = null }; mhtBusy = null }
        """))
        // A flag set through a one-argument setter of a holder, cleared under a check in the finally (the thread's manual
        // refresh: a refresh cancelled before its job ran left pull-to-refresh busy until the screen closed).
        assertEquals(listOf("X.kt:setIsRefreshing"), check("""
            stateBindings.setIsRefreshing(true)
            val nextJob = coroutineScope.launch(start = CoroutineStart.LAZY) {
                try { load() } finally { if (stateBindings.currentGeneration() == mine) { stateBindings.setIsRefreshing(false) } }
            }
        """))
        // The launched job is the mark, set just after the launch (the ftutter HTML save: a cancel before the start left the
        // progress dialog for good).
        assertEquals(listOf("X.kt:job"), check("""
            var job by remember { mutableStateOf<Job?>(null) }
            lastingWork.launch(start = LAZY) { try { save() } finally { job = null } }.also { job = it; it.start() }
        """))
        // Allowed: a mark set at the top of the launch and cleared in its finally (a cancel before the start skips both).
        assertEquals(emptyList<String>(), check("""
            class Holder(private val scope: CoroutineScope) { var busy by mutableStateOf<String?>(null)
                fun open() { scope.launch { busy = "開いています"; try { work() } finally { busy = null } } } }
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
