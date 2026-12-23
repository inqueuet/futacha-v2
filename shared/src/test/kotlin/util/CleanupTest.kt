package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The clean-up runs to its end however the block ends, and its failure never takes the first one's place. */
class CleanupTest {
    @Test fun afterTheValueTheCleanUpRunsAndItsFailureIsTheAnswer() = runBlocking<Unit> {
        var cleaned = false
        assertEquals(1, finallyCleaning({ cleaned = true }) { 1 })
        assertTrue(cleaned)
        val failure = assertFailsWith<IllegalStateException> { finallyCleaning({ error("clean-up") }) { 1 } }
        assertEquals("clean-up", failure.message)
    }

    @Test fun aFailureOfTheBlockStaysTheAnswerWithTheCleanUpsAdded() = runBlocking<Unit> {
        val failure = assertFailsWith<IllegalArgumentException> {
            finallyCleaning({ error("clean-up") }) { throw IllegalArgumentException("first") }
        }
        assertEquals("first", failure.message)
        assertEquals("clean-up", failure.suppressed.single().message)
    }

    @Test fun aCleanUpThatFailsAfterACancelLeavesTheCancel() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        var cleanedUp = false
        val work = async(Dispatchers.Default) {
            finallyCleaning({ delay(50); cleanedUp = true; error("clean-up") }) { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        work.cancel()
        assertFailsWith<CancellationException> { work.await() }
        assertTrue(cleanedUp, "the clean-up ran past its suspension")
    }

    @Test fun aCancelledCleanUpStillRunsToItsEnd() = runBlocking<Unit> {
        var ended = false
        val work = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            finallyCleaning({ delay(50); ended = true }) { awaitCancellation() }
        }
        work.cancel()
        runCatching { work.await() }
        assertTrue(ended, "the clean-up ran past its suspension")
    }

    @Test fun aReturnOutOfTheBlockCleansUp() = runBlocking<Unit> {
        var cleaned = false
        suspend fun early(): Int { finallyCleaning({ cleaned = true }) { return 2 } }
        assertEquals(2, early())
        assertTrue(cleaned)
    }

    @Test fun cleanUpAfterKeepsTheFirstFailure() = runBlocking<Unit> {
        val first = IllegalStateException("first")
        cleanUpAfter(first) { error("clean-up") }
        assertEquals("clean-up", first.suppressed.single().message)
        val same = IllegalStateException("same")
        cleanUpAfter(same) { throw same }
        assertTrue(same.suppressed.isEmpty())
        assertSame(same, same)
    }
}
