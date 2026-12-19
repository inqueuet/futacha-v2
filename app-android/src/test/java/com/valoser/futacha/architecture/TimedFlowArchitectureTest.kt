package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A flow that filters what it gives by a clock (a function returning a `Flow` that takes a `() -> Long` clock) gives its
 * value again when time alone changes it: its body waits for that moment (`delay`). Before, the watch's list applied its
 * 7-day retention only when its rows changed, and with nothing else changing a result stayed past its 7 days.
 */
class TimedFlowArchitectureTest {
    private val files by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    @Test fun aFlowFilteredByAClockWaitsForTheNextChangeOfTime() {
        val timed = files.flatMap { (name, code) -> timedFlows(code).map { (fn, waits) -> Triple(name, fn, waits) } }
        assertTrue("the watch's list is one", timed.any { it.second == "observeShown" })
        val notWaiting = timed.filterNot { it.third }.map { "${it.first}: ${it.second}" }
        assertEquals("flows filtered by a clock that never give their value again as time passes", emptyList<String>(), notWaiting)
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        val waits = "    fun observeShown(now: () -> Long): Flow<List<R>> = rows.transformLatest {\n emit(x)\n delay(1)\n }\n\n    fun other() = 1\n"
        val once = "    fun observeShown(now: () -> Long): kotlinx.coroutines.flow.Flow<List<R>> = rows.map { it.filter { now() > 0 } }\n\n    fun other() { delay(1) }\n"
        assertEquals(listOf("observeShown" to true), timedFlows(waits))
        assertEquals(listOf("observeShown" to false), timedFlows(once))
        assertEquals(emptyList<Pair<String, Boolean>>(), timedFlows("    fun f(now: () -> Long): Int = 1\n"))
    }

    /** Each function returning a Flow with a `() -> Long` parameter, and whether its body calls `delay(`. */
    private fun timedFlows(code: String): List<Pair<String, Boolean>> =
        Regex("""(?m)^(\s*)(?:[a-z]+\s+)*fun\s+(\w+)\(([^()]|\(\))*:\s*\(\)\s*->\s*Long([^()]|\(\))*\)\s*:\s*(?:kotlinx\.coroutines\.flow\.)?Flow<""")
            .findAll(code).map { match ->
                val indent = match.groupValues[1].removePrefix("\n")
                val rest = code.substring(match.range.last)
                // The body ends at the next declaration at the same indentation (or the end of its class).
                val end = Regex("""\n\n$indent(?=\S)|\n${indent.dropLast(4).ifEmpty { "" }}}""").find(rest)?.range?.first ?: rest.length
                match.groupValues[2] to ("delay(" in rest.substring(0, end))
            }.toList()
}
