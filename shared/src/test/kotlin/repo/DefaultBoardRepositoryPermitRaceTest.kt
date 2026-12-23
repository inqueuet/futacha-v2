package com.valoser.futacha.shared.repo

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DefaultBoardRepositoryPermitRaceTest {
    @Test
    fun permitIsReleasedWhenAcquireTimeoutFiresAfterAcquireReturned() = runBlocking {
        val real = Semaphore(2)
        // acquire() takes the permit and then keeps the thread busy past the timeout,
        // so the timeout fires after the permit was obtained but before the block returns.
        val racing = object : Semaphore by real {
            override suspend fun acquire() {
                delay(1)
                real.acquire()
                Thread.sleep(200)
            }
        }

        val result = withContext(Dispatchers.Default) {
            runDefaultBoardRepositoryHelperWithPermit(
                semaphoreTimeoutMillis = 50L,
                fetchTimeoutMillis = 1_000L,
                semaphore = racing
            ) { "fetched" }
        }

        assertTrue(result.unfinished)
        assertEquals(2, real.availablePermits)
    }

    /**
     * A caller already cancelled takes the free permit without suspending, and the wait's answer is then dropped for the
     * cancel: the permit must still come back (it was lost for the life of the repository).
     */
    @Test
    fun aCallerAlreadyCancelledGivesThePermitBack() = runBlocking {
        val semaphore = Semaphore(2)
        var fetched = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().job.cancel()
            runCatching {
                runDefaultBoardRepositoryHelperWithPermit(semaphoreTimeoutMillis = 1_000L, fetchTimeoutMillis = 1_000L, semaphore = semaphore) {
                    fetched++
                    "fetched"
                }
            }
        }
        job.join()
        assertEquals(2, semaphore.availablePermits)
        assertEquals(0, fetched)
    }
}
