package com.valoser.futacha.shared.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every way the launched work ends gives its waiters an answer; none is kept waiting. */
class LaunchAnsweringTest {
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test fun itsValueIsTheAnswer() = runBlocking<Unit> {
        val answer = CompletableDeferred<Int>()
        val _ = scope().launchAnswering(answer) { 7 }
        assertEquals(7, withTimeout(5_000) { answer.await() })
    }

    @Test fun itsFailureIsTheAnswerAndStaysOutOfTheScope() = runBlocking<Unit> {
        val answer = CompletableDeferred<Int>()
        val scope = scope()
        val _ = scope.launchAnswering(answer) { error("broken") }
        val failure = assertFailsWith<IllegalStateException> { withTimeout(5_000) { answer.await() } }
        assertEquals("broken", failure.message)
        assertTrue(scope.coroutineContext[Job]!!.isActive, "the scope goes on")
    }

    @Test fun aCancelBeforeItBeganIsToldAsNotGiven() = runBlocking<Unit> {
        val answer = CompletableDeferred<Int>()
        val scope = scope()
        val work = scope.launchAnswering(answer, start = CoroutineStart.LAZY) { 7 }
        work.cancel()
        assertFailsWith<AnswerNotGivenException> { withTimeout(5_000) { answer.await() } }
    }

    @Test fun aCancelWhileItRunsIsToldAsNotGiven() = runBlocking<Unit> {
        val answer = CompletableDeferred<Int>()
        val scope = scope()
        val running = CompletableDeferred<Unit>()
        val _ = scope.launchAnswering(answer) { running.complete(Unit); awaitCancellation() }
        running.await()
        scope.cancel()
        assertFailsWith<AnswerNotGivenException> { withTimeout(5_000) { answer.await() } }
    }

    @Test fun anAnswerGivenFirstIsKept() = runBlocking<Unit> {
        val answer = CompletableDeferred<Int>()
        answer.complete(1)
        val work = scope().launchAnswering(answer) { 2 }
        work.join()
        assertEquals(1, answer.await())
    }

    @Test fun allEndedEndsOnceEveryJobHasHoweverEachEnded() = runBlocking<Unit> {
        val a = Job()
        val b = Job()
        val ended = allEnded(listOf(a, b))
        a.complete()
        assertTrue(ended.isActive)
        b.cancel()
        withTimeout(5_000) { ended.join() }
        assertIs<Job>(ended)
        assertTrue(ended.isCompleted && !ended.isCancelled)
        assertTrue(allEnded(emptyList()).isCompleted)
    }
}
