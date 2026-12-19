package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Every ending (success, failure, cancel) against every clean-up step failing: the ending never changes. */
class CleanUpKeepingEndingTest {
    @Test fun noFailingStepChangesTheEndingAndEveryStepIsTried() {
        val endings = listOf<() -> Throwable?>({ null }, { IOException("the work failed") }, { CancellationException("cancelled") })
        val faults = listOf(emptySet(), setOf(0), setOf(1), setOf(0, 1))
        var cases = 0
        for (makeEnding in endings) for (failing in faults) {
            val ending = makeEnding()
            val tried = mutableListOf<Int>()
            val lost = mutableListOf<Throwable>()
            val steps = Array(2) { i -> { tried += i; if (i in failing) throw IOException("step $i failed") } }
            cleanUpKeepingEnding(ending, { lost += it }, *steps)
            val label = "ending=$ending failing=$failing"
            assertEquals(listOf(0, 1), tried, label)
            if (ending == null) {
                assertEquals(failing.map { "step $it failed" }, lost.map { it.message }, label)
            } else {
                assertEquals(failing.map { "step $it failed" }, ending.suppressed.map { it.message }, label)
                assertTrue(lost.isEmpty(), label)
            }
            cases++
        }
        assertEquals(12, cases)
    }

    @Test fun theEndingItselfThrownByAStepIsNotAddedToItself() {
        val ending = IOException("shared")
        cleanUpKeepingEnding(ending, {}, { throw ending })
        assertTrue(ending.suppressed.isEmpty())
        val other = IOException("first")
        cleanUpKeepingEnding(other, {}, { throw IOException("second") })
        assertSame(other, other)
        assertEquals(listOf("second"), other.suppressed.map { it.message })
    }
}
