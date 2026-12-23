package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HeldOnFailureTest {
    /** Two reads fail in a row: nothing is given for them (no empty list), it is told once, and the later answer comes. */
    @Test fun aFailedReadKeepsWhatIsShownIsToldOnceAndIsReadAgain() = runTest {
        var reads = 0
        var told = 0
        val seen = flow {
            when (reads++) {
                0 -> { emit(listOf(1)); error("the store cannot be read") }
                1 -> error("still not")
                else -> emit(listOf(1, 2))
            }
        }.heldOnFailure { told++ }.take(2).toList()
        assertEquals(listOf(listOf(1), listOf(1, 2)), seen)
        assertEquals(1, told)
        assertEquals(2 * HELD_READ_RETRY_MILLIS, testScheduler.currentTime)
    }

    @Test fun aCancelIsNotAFailure() = runTest {
        var told = 0
        assertFailsWith<CancellationException> {
            flow<Int> { throw CancellationException("left") }.heldOnFailure { told++ }.toList()
        }
        assertEquals(0, told)
    }
}
