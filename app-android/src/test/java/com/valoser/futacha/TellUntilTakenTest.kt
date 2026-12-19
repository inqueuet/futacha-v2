package com.valoser.futacha

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The watches are told the titles are hidden until they take it: tried again after each pause, given up after the last;
 * a failure that throws counts as not taken; nothing more once the lock is taken off.
 */
class TellUntilTakenTest {
    @Test fun everyNumberOfRefusalsAndTheLockTakenOff() = runBlocking {
        for (refusals in 0..4) for (offAfter in listOf(null, 0, 1)) {
            var tries = 0
            val taken = tellUntilTaken(stillHidden = { offAfter == null || tries <= offAfter }, pauses = listOf(0L, 0L, 0L)) {
                tries++
                if (tries == refusals) throw IllegalStateException("not reached") // the last refusal throws
                tries > refusals
            }
            val label = "refusals=$refusals off after=$offAfter"
            val expectedTries = when {
                offAfter != null -> minOf(refusals + 1, offAfter + 1, 4)
                else -> minOf(refusals + 1, 4)
            }
            assertEquals(label, expectedTries, tries)
            assertEquals(label, offAfter != null || refusals < 4, taken)
        }
    }
}
