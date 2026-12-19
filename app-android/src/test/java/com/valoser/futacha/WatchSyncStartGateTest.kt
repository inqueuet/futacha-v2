package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A start of the watch sync against a stop at every point of it: before the ask, between the ask and the check, during
 * the check, just before the collectors start, and after. Only a start no stop came after starts them, and a start
 * asked after a stop is never held back by the voided start's check.
 */
class WatchSyncStartGateTest {
    private enum class Step { Ask, BeginCheck, Start, EndCheck }

    @Test fun aStopAtAnyPointOfAStartKeepsTheCollectorsStopped() {
        val steps = Step.entries
        (0..steps.size).forEach { stopAt ->
            val gate = WatchSyncStartGate()
            var running = false
            var asked = -1L
            var started: Boolean? = null
            steps.forEachIndexed { index, step ->
                if (index == stopAt) gate.stop { running = false }
                when (step) {
                    Step.Ask -> asked = gate.ask()
                    Step.BeginCheck -> assertTrue("stop at $stopAt: the first check gets its place", gate.beginCheck(asked))
                    Step.Start -> started = gate.startIfAsked(asked) { running = true }
                    Step.EndCheck -> gate.endCheck(asked)
                }
            }
            if (stopAt == steps.size) gate.stop { running = false }
            val stopCameAfterTheAsk = stopAt in 1..steps.size
            assertEquals("stop at $stopAt: started", !stopCameAfterTheAsk || stopAt > Step.Start.ordinal, started)
            assertFalse("stop at $stopAt: nothing runs after the stop", running && stopCameAfterTheAsk)
            assertEquals("stop at $stopAt: runs only with no stop at all", stopAt == 0 && !stopCameAfterTheAsk, running)
        }
    }

    @Test fun aStartAskedAfterAStopRunsItsOwnCheckAndTheOldCheckDoesNotFreeIt() {
        val gate = WatchSyncStartGate()
        val first = gate.ask()
        assertTrue(gate.beginCheck(first))
        assertFalse("a second start waits on the check in flight", gate.beginCheck(gate.ask()))
        gate.stop {}
        val second = gate.ask()
        assertTrue("the start after the stop gets the place", gate.beginCheck(second))
        gate.endCheck(first)
        assertFalse("the old check's end did not free the new one's place", gate.beginCheck(gate.ask()))
        assertFalse("the voided start does not start", gate.startIfAsked(first) { error("started") })
        var running = false
        assertTrue(gate.startIfAsked(second) { running = true })
        assertTrue(running)
        gate.endCheck(second)
        assertTrue("free again", gate.beginCheck(gate.ask()))
    }

    @Test fun theStopAndTheStartRunUnderTheSameLock() {
        val gate = WatchSyncStartGate()
        gate.stop { assertTrue(Thread.holdsLock(gate.lock)) }
        assertTrue(gate.startIfAsked(gate.ask()) { assertTrue(Thread.holdsLock(gate.lock)) })
    }

    @Test fun theManagerStartsOnlyThroughTheGate() {
        val source = listOf("app-android", "../app-android").map { java.io.File("$it/src/main/java/com/valoser/futacha/WatchSyncManager.kt") }
            .first { it.isFile }.readText()
        val start = source.substringAfter("private fun startCollectors(").substringBefore("\n    }\n")
        assertTrue("collectors start inside startIfAsked", "starts.startIfAsked(asked)" in start)
        assertTrue("the stop goes through the gate", Regex("""fun stop\(\) \{[\s\S]*?starts\.stop \{""").containsMatchIn(source))
        assertFalse("no flag of its own for the check", "isStartCheckInFlight" in source)
    }
}
