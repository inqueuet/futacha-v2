package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An effect of a screen that repeats on a delay (a clock, a rotating status, following a video) runs only while the
 * screen is shown: a composition stays while the app is in the background, and the OpenAI usage screens woke the app
 * every second there. An effect whose block loops with a `delay` is keyed by whether the screen is shown or in the
 * foreground, or waits for it in the loop (`awaitShown`); the parts are in `WhileShown.kt`. A wait for a deadline that
 * must pass in the background too is named in the table with its reason.
 *
 * The main check is the Lint rule `ScreenLoopWhileStopped` (lint-rules), which reads the Kotlin syntax. This one reads the
 * text as a second check: it saw neither `if (!shown && enabled) return`, `if (enabled) awaitShown()`, a loop without
 * braces nor `delay (1)` before, and now takes a wait only as a statement of its own, a guard only without `&&`. The
 * Lint rule's exceptions (`@Suppress`) are the table's, and the rule stays registered.
 */
class WhileShownArchitectureTest {
    @Test fun noScreenLoopRunsWhileTheScreenIsStopped() {
        val breaking = ProductionCode.files.flatMap { file ->
            breaches(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" }
        }.filterNot { it in ALLOWED.keys }
        assertEquals("screen loops not stopped with the screen", emptyList<String>(), breaking)
        val found = ProductionCode.files.flatMap { file -> breaches(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" } }
        ALLOWED.keys.forEach { assertEquals("the table names a loop that is still there: $it", true, it in found) }
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            LaunchedEffect(Unit) { while (true) { delay(1_000); now = Clock.System.now().toEpochMilliseconds() } }
            LaunchedEffect(store) {
                store.load()
                while (true) { delay(1_000); now = Clock.System.now().toEpochMilliseconds() }
            }
            LaunchedEffect(Unit) { while (isActive) { delay(1_200L); statusIndex = (statusIndex + 1) % 3 } }
        """
        assertEquals(3, breaches(earlier).size)
    }

    /** An effect whose arguments hold a call (`getId()`, `now()`) was not looked at at all. */
    @Test fun theCheckReadsArgumentsThatHoldCalls() {
        val earlier = """
            LaunchedEffect(getId()) { while (true) { delay(1_000); tick() } }
            val value by produceState(now(), period) { while (true) { delay(period); value = now() } }
            val a by produceState(initialValue = Status(isAvailable = false), key1 = service(), key2 = refresh) {
                value = check()
                while (refresh) { delay(60_000); value = check() }
            }
            LaunchedEffect<Unit>(listOf(a, b)) { while (isActive) { delay(10) } }
        """
        assertEquals(4, breaches(earlier).size)
    }

    /**
     * A key named for being shown passed by its name: a key restarts the effect when it changes, it does not stop the
     * loop. The block must leave while the screen is not shown (an early return on that key), or the loop wait for it.
     */
    @Test fun aKeyNamedShownStopsNothingWithoutItsGuard() {
        val earlier = """
            LaunchedEffect(store, foreground) { while (isActive) { delay(1_000); refresh() } }
            LaunchedEffect(isShown) { if (!other) return@LaunchedEffect; while (true) { delay(5) } }
            LaunchedEffect(store) { if (!foreground) return@LaunchedEffect; while (true) { delay(5) } }
        """
        assertEquals(3, breaches(earlier).size)
        val now = """
            val value by produceState(now(), shown, periodMillis) { if (!shown) return@produceState; while (true) { delay(periodMillis) } }
            LaunchedEffect(store, activeRepository, foreground, refreshEnabled) {
                if (!foreground || !refreshEnabled || activeRepository == null) return@LaunchedEffect
                while (isActive) { delay(1) }
            }
            LaunchedEffect(player, editing) { while (isActive) { screenShown.awaitShown(); delay(33) } }
            LaunchedEffect(store) { store.load() }
            val f by produceState(initialValue = cached, key1 = key()) { if (keyword) delay(300); value = compute { while (more) step() } }
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    /** The forms that a looser text check let through: a guard with &&, a conditional wait, no braces, a spaced delay. */
    @Test fun theCheckFindsTheFormsThatLookedStopped() {
        val earlier = """
            LaunchedEffect(shown, enabled) { if (!shown && enabled) return@LaunchedEffect; while (true) { delay(1) } }
            LaunchedEffect(enabled) { while (true) { if (enabled) shown.awaitShown(); delay(1) } }
            LaunchedEffect(Unit) { while (true) delay(1) }
            LaunchedEffect(Unit) { while (true) { delay (1) } }
            LaunchedEffect(Unit) { do { delay(1) } while (true) }
            LaunchedEffect(Unit) { for (i in 0 until 9) { delay(1) } }
        """
        assertEquals(6, breaches(earlier).size)
        val now = """
            LaunchedEffect(shown, enabled) { if (!shown || !enabled) return@LaunchedEffect; while (true) { delay(1) } }
            LaunchedEffect(enabled) { while (true) {
                shown.awaitShown()
                if (enabled) delay(1)
            } }
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    /** Each exception of the Lint rule is a row of the table, each row still has its exception, and the rule is registered. */
    @Test fun theLintRulesExceptionsAreTheTables() {
        val suppressed = ProductionCode.files.filter { "@Suppress(\"ScreenLoopWhileStopped\")" in it.text }.map { it.nameWithExtension }.toSet()
        assertEquals(ALLOWED.keys.map { it.substringBefore(":") }.toSet(), suppressed)
        val registry = java.io.File(java.io.File("..").canonicalFile, "lint-rules/src/main/kotlin/com/valoser/futacha/lint/FutachaIssueRegistry.kt").readText()
        assertEquals(true, "ScreenLoopWhileStoppedDetector.ISSUE" in registry)
    }

    private fun breaches(code: String): List<String> =
        EFFECT.findAll(code).mapNotNull { effect ->
            val argsOpen = effect.range.last
            val argsClose = closing(code, argsOpen, '(', ')')
            val bodyOpen = Regex("""\G\s*\{""").find(code, argsClose + 1)?.range?.last ?: return@mapNotNull null
            val body = code.substring(bodyOpen, closing(code, bodyOpen, '{', '}') + 1)
            val keys = code.substring(argsOpen + 1, argsClose)
            val loops = loopsWithDelay(body)
            if (loops.isEmpty() || loops.all { AWAIT_STATEMENT.containsMatchIn(it) } || leavesWhenNotShown(body, keys)) null
            else "${effect.groupValues[1]}(${keys.replace(Regex("""\s+"""), " ").trim()})"
        }.toList()

    /**
     * The block of each `while`, `for` and `do` loop in [body] that waits with `delay` inside it; a loop without braces
     * is its one statement, to the end of the line or the next `;` or `}`.
     */
    private fun loopsWithDelay(body: String): List<String> {
        fun blockOrStatement(after: Int): String {
            val open = Regex("""\G\s*\{""").find(body, after)?.range?.last
            if (open != null) return body.substring(open, closing(body, open, '{', '}') + 1)
            val end = body.indexOfAny(charArrayOf('\n', ';', '}'), after).takeIf { it >= 0 } ?: body.length
            return body.substring(after, end)
        }
        val headed = LOOP.findAll(body).map { loop -> blockOrStatement(closing(body, loop.range.last, '(', ')') + 1) }
        val doLoops = DO_LOOP.findAll(body).map { loop -> blockOrStatement(loop.range.last + 1) }
        return (headed + doLoops).filter { DELAY.containsMatchIn(it) }.toList()
    }

    /** An early return when a key named for being shown is false: the effect restarts on the key and leaves at once. */
    private fun leavesWhenNotShown(body: String, keys: String): Boolean =
        GUARD.findAll(body).any { guard ->
            val name = guard.groupValues[1]
            Regex("""(?<![A-Za-z0-9_.])${Regex.escape(name)}(?![A-Za-z0-9_])""").containsMatchIn(keys)
        }

    private fun closing(code: String, open: Int, opening: Char, closingChar: Char): Int {
        var depth = 0
        for (at in open until code.length) {
            when (code[at]) {
                opening -> depth++
                closingChar -> { depth--; if (depth == 0) return at }
            }
        }
        return code.length - 1
    }

    private companion object {
        /** An effect and its argument list's opening parenthesis (type arguments allowed). */
        val EFFECT = Regex("""\b(LaunchedEffect|produceState)\s*(?:<[^>{}()]*>)?\s*\(""")
        val LOOP = Regex("""\b(?:while|for)\s*\(""")
        val DO_LOOP = Regex("""\bdo\b""")
        val DELAY = Regex("""\bdelay\s*\(""")

        /** `awaitShown()` (on a receiver or not) as a statement of its own: after `{`, `;` or a line break, not an `if`. */
        val AWAIT_STATEMENT = Regex("""(?:^|[{;\n])\s*(?:[\w.]+\.)?awaitShown\(\)""")

        /** `if (!shown …) … return@` with a name for being shown or in the foreground. */
        val GUARD = Regex("""\bif\s*\(\s*!\s*(\w*(?i:shown|foreground)\w*)\b(?:(?!&&)[^\n])*?\)\s*(?:\{[^}]*?)?return@""")

        /** Loops that wait for a deadline, not a repeating show. */
        val ALLOWED = mapOf(
            // A closed tab's undo notice ends at its own deadline, also when the app is in the background: the batch and
            // its attachment are discarded then. It wakes at most once a second, only until the deadline (a few seconds).
            "ToshiakiApp.kt: LaunchedEffect(state.pendingClose?.id)" to "deadline",
            // Restoring a thread's position tries three times 16 ms apart, then ends.
            "ThreadScreenEffectSupport.kt: LaunchedEffect(threadId, restoreState, displayedPostsLayout, isProvisionalContent)" to "three tries",
            // Reading a kept attachment tries three times, under a second apart, then says it could not be read.
            "KeptAttachment.kt: LaunchedEffect(sessions)" to "three tries",
        )
    }
}
