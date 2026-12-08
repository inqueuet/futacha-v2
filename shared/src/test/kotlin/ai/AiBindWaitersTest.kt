package com.valoser.futacha.shared.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** CON-04: the `:ai` bind state of AndroidAiRemoteServiceSession. */
class AiBindWaitersTest {
    @Test fun aFailedBindAnswersTheCurrentWaiterNotTheOneThatStartedIt() {
        val waiters = AiBindWaiters<String>()
        val answers = mutableListOf<String>()
        val first: (String?) -> Unit = { answers += "first:$it" }
        val second: (String?) -> Unit = { answers += "second:$it" }
        assertTrue(waiters.await(first))
        // The first request was cancelled; the second takes over the bind still in flight.
        waiters.withdraw(first)
        assertFalse(waiters.await(second))
        waiters.bindFailed()
        assertEquals(listOf("second:null"), answers)
        assertFalse(waiters.isBinding)
        assertFalse(waiters.hasWaiter)
    }

    @Test fun aCancelledRequestNoLongerHoldsTheWorkerBound() {
        val waiters = AiBindWaiters<String>()
        val answers = mutableListOf<String>()
        val request: (String?) -> Unit = { answers += "request:$it" }
        assertTrue(waiters.await(request))
        waiters.withdraw(request)
        assertFalse(waiters.hasWaiter, "a cancelled request kept the idle unbind away")
        // The bind finishes late: nobody takes it, so the session schedules the idle unbind.
        assertFalse(waiters.connected("remote"))
        assertTrue(answers.isEmpty())
    }

    // P12-09: an abort (thread left: cancelActiveRequests) resumes the request normally, so it ends in finish(), not in
    // invokeOnCancellation. finish() withdraws too; withdrawing after an answer changes nothing.
    @Test fun anAbortedRequestWithItsBindPendingLetsTheLateConnectionBeReleased() {
        val source = java.io.File(
            generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "settings.gradle.kts").exists() },
            "shared/src/main/kotlin/ai/OnDeviceAiService.android.kt"
        ).readText()
        val finish = source.substringAfter("fun finish(bundle: Bundle?) {").substringBefore("continuation.resume(bundle)")
        assertTrue("waitingForBind?.let(bindWaiters::withdraw)" in finish, "finish() must withdraw the request's bind waiter")

        val waiters = AiBindWaiters<String>()
        val answers = mutableListOf<String>()
        val aborted: (String?) -> Unit = { answers += "aborted:$it" }
        assertTrue(waiters.await(aborted))
        waiters.withdraw(aborted) // finish() of the abort
        assertFalse(waiters.hasWaiter, "the idle unbind may run")
        assertFalse(waiters.connected("remote"), "nobody takes the late connection: the session schedules the idle unbind")
        assertTrue(answers.isEmpty())
        // A request answered normally: its waiter was taken already, and a later request's is kept.
        val answered: (String?) -> Unit = { answers += "answered:$it" }
        val later: (String?) -> Unit = { answers += "later:$it" }
        waiters.await(answered)
        assertTrue(waiters.connected("remote"))
        waiters.await(later)
        waiters.withdraw(answered)
        assertTrue(waiters.hasWaiter)
        assertEquals(listOf("answered:remote"), answers)
    }

    @Test fun withdrawingAnEarlierRequestKeepsTheLaterWaiter() {
        val waiters = AiBindWaiters<String>()
        val answers = mutableListOf<String>()
        val first: (String?) -> Unit = { answers += "first:$it" }
        val second: (String?) -> Unit = { answers += "second:$it" }
        waiters.await(first)
        waiters.await(second)
        waiters.withdraw(first)
        assertTrue(waiters.hasWaiter)
        assertTrue(waiters.connected("remote"))
        assertEquals(listOf("second:remote"), answers)
    }

    @Test fun aLostConnectionAnswersTheWaiterOnce() {
        val waiters = AiBindWaiters<String>()
        val answers = mutableListOf<String>()
        waiters.await { answers += "request:$it" }
        waiters.lost()
        waiters.lost()
        assertEquals(listOf("request:null"), answers)
        assertFalse(waiters.isBinding)
        assertTrue(waiters.await { }, "a new request starts a new bind")
    }
}
