package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SuspendResultSupportTest {
    @Test
    fun cancellationIsRethrown() {
        runBlocking {
            assertFailsWith<CancellationException> {
                runSuspendCatchingPreservingCancellation<Unit> {
                    throw CancellationException("cancel")
                }
            }
        }
    }

    @Test
    fun ordinaryFailureIsReturned() {
        runBlocking {
            val result = runSuspendCatchingPreservingCancellation<Unit> {
                error("failure")
            }
            assertTrue(result.isFailure)
            assertEquals("failure", result.exceptionOrNull()?.message)
        }
    }

    @Test
    fun fatalErrorIsRethrown() {
        runBlocking {
            assertFailsWith<AssertionError> {
                runSuspendCatchingPreservingCancellation<Unit> {
                    throw AssertionError("fatal")
                }
            }
        }
    }

    @Test
    fun localTimeoutIsReturnedAsFailure() {
        runBlocking {
            val result = runSuspendCatchingPreservingCancellation<Unit> {
                withTimeout(1) { delay(100) }
            }
            assertTrue(result.exceptionOrNull() is kotlinx.coroutines.TimeoutCancellationException)
        }
    }

    @Test
    fun aCancelledJobAwaitedIsAFailureNotTheCallersCancel() {
        runBlocking {
            val job = kotlinx.coroutines.CompletableDeferred<Int>().apply { cancel() }
            assertTrue(job.awaitResult().exceptionOrNull() is CancellationException)
            // Inside NonCancellable (a clean-up) too.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { assertTrue(job.awaitResult().isFailure) }
            assertEquals(3, kotlinx.coroutines.CompletableDeferred(3).awaitResult().getOrNull())
            assertTrue(kotlinx.coroutines.CompletableDeferred<Int>().apply { completeExceptionally(IllegalStateException("x")) }
                .awaitResult().exceptionOrNull() is IllegalStateException)
        }
    }

    @Test
    fun theCallersOwnCancelGoesOnWhileItAwaits() {
        runBlocking {
            val never = kotlinx.coroutines.CompletableDeferred<Int>()
            var answered = false
            val caller = launch { val _ = never.awaitResult(); answered = true }
            kotlinx.coroutines.yield()
            caller.cancel()
            caller.join()
            assertTrue(caller.isCancelled && !answered)
        }
    }
}
