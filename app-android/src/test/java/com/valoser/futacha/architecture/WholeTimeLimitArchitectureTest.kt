package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A time limit on work moved to another thread goes through `withinTimeFromTheCall` (CLAUDE.md, writing and reviewing 4):
 * - a limit opened right inside a `withContext(<dispatcher>)` starts only once a thread of that dispatcher takes the work
 *   (WorkManager's registration with a 100 ms limit behind 500 ms of other work ended after 516 ms as stored);
 * - a limit opened right around one runs on the caller's clock, which under a test's virtual clock jumped to the deadline
 *   while the real work ran: every response read of the tests calling through it ended at once as timed out, and a
 *   `withTimeout` there turned a slow read into a cancel of the caller's own work.
 * A switch to `NonCancellable` is no switch of thread, and one to `Dispatchers.Main` keeps the caller's clock; neither is
 * looked at. The part takes the time left inside the switch, so it is in neither shape.
 */
class WholeTimeLimitArchitectureTest {
    private val notASwitch = """(?!\s*(?:kotlinx\.coroutines\.)?(?:NonCancellable|Dispatchers\.Main)\b)"""
    private val limitInsideSwitch = Regex("""withContext\($notASwitch[^)]*\)\s*\{\s*(?:kotlinx\.coroutines\.)?withTimeout(?:OrNull)?\(""")
    private val limitAroundSwitch = Regex("""withTimeout(?:OrNull)?\([^{]*\)\s*\{\s*(?:kotlinx\.coroutines\.)?withContext\($notASwitch""")

    private fun limited(code: String) = blankCommentsAndStrings(code).let { limitInsideSwitch.containsMatchIn(it) || limitAroundSwitch.containsMatchIn(it) }

    @Test fun everyTimeLimitOnAnotherThreadGoesThroughThePart() {
        val found = ProductionCode.files.filter { limited(it.text) }.map { it.nameWithExtension }
        assertEquals("time limits on another thread outside withinTimeFromTheCall", emptyList<String>(), found)
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        assert(limited("return withContext(AppDispatchers.io) {\n  // a note\n  withTimeoutOrNull(t) { read() }\n}"))
        assert(limited("x = withContext(dispatcher) { withTimeout(5) { a() } }"))
        assert(limited("kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {\n kotlinx.coroutines.withTimeoutOrNull(1) { } }"))
        assert(limited("withTimeoutOrNull(t) {\n withContext(AppDispatchers.io) { read() }\n}"))
        assert(limited("val b = withTimeout(T) {\n    withContext(Dispatchers.IO) { get() } }"))
        assert(!limited("withTimeout(5_000) {\n withContext(Dispatchers.Main.immediate) { start() } }"))
        assert(!limited("withContext(NonCancellable) { withTimeoutOrNull(1_000) { flush() } }"))
        assert(!limited("withContext(kotlinx.coroutines.NonCancellable) {\n withTimeout(5) { } }"))
        assert(!limited("withinTimeFromTheCall(AppDispatchers.io, t) { read() }"))
    }
}
