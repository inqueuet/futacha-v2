package com.valoser.futacha.shared.state

import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The stored settings' reads while the disk fails: a collection that showed a value keeps going and gets the value
 * saved after the failure; a one-shot read never gets a value from before it.
 */
class StoredReadRetryTest {
    /** Stored text the reads see; null while reads fail. Each read (each retry) counts. */
    private class Disk(initial: String?) {
        val now = MutableStateFlow(initial)
        var reads = 0
        val data: Flow<String> = flow {
            reads++
            emitAll(now.map { it ?: throw IOException("unreadable") })
        }
    }

    private val budget = 5L

    @Test fun aCollectionThatShowedAValueOutlastsALongFailureAndGetsTheNextSave() = runTest {
        val disk = Disk("A")
        val seen = mutableListOf<String>()
        var told = 0
        val job = launch { disk.data.retryingStoredReads(budget) { told++ }.collect { seen += it } }
        runCurrent()
        disk.now.value = null
        advanceTimeBy(120_000)
        assertTrue(job.isActive, "the collection ended while reads failed")
        assertTrue(disk.reads > budget + 1, "it stopped trying after ${disk.reads} reads")
        disk.now.value = "B"
        advanceTimeBy(5_000)
        assertEquals(listOf("A", "B"), seen)
        assertEquals(1, told)
        // A second run of failures is told again, and also outlasted.
        disk.now.value = null
        advanceTimeBy(60_000)
        disk.now.value = "C"
        advanceTimeBy(5_000)
        assertEquals(listOf("A", "B", "C"), seen)
        assertEquals(2, told)
        job.cancel()
    }

    @Test fun aOneShotReadDuringAFailureNeverGetsAValueFromBeforeIt() = runTest {
        val disk = Disk("A")
        val shown = launch { disk.data.retryingStoredReads(budget) {}.collect {} }
        runCurrent()
        disk.now.value = null
        val read = async { disk.data.retryingStoredReads(budget) {}.first() }
        advanceTimeBy(1_000)
        assertFalse(read.isCompleted, "a one-shot read was answered while reads failed")
        disk.now.value = "B"
        advanceTimeBy(5_000)
        assertEquals("B", read.await())

        disk.now.value = null
        val failing = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { disk.data.retryingStoredReads(budget) {}.first() }
        }
        advanceTimeBy(120_000)
        assertTrue(failing.await().exceptionOrNull() is IOException)
        shown.cancel()
    }

    @Test fun aFirstReadThatKeepsFailingTriesTheBudgetThenFails() = runTest {
        val disk = Disk(null)
        var told = 0
        assertFailsWith<IOException> { disk.data.retryingStoredReads(budget) { told++ }.first() }
        assertEquals(budget.toInt() + 1, disk.reads)
        assertEquals(1, told)

        val recovering = Disk(null)
        val read = async { recovering.data.retryingStoredReads(budget) {}.first() }
        advanceTimeBy(1_000)
        recovering.now.value = "A"
        advanceTimeBy(5_000)
        assertEquals("A", read.await())
    }

    @Test fun otherFailuresAreNotTriedAgain() = runTest {
        var reads = 0
        val broken = flow<String> { reads++; throw IllegalStateException("broken") }
        assertFailsWith<IllegalStateException> { broken.retryingStoredReads(budget) {}.first() }
        assertEquals(1, reads)
    }

    @Test fun aCancelDuringTheWaitEndsTheReads() = runTest {
        val disk = Disk(null)
        val job = launch { disk.data.retryingStoredReads(budget) {}.collect {} }
        advanceTimeBy(300)
        val readsAtCancel = disk.reads
        job.cancel()
        advanceTimeBy(60_000)
        assertEquals(readsAtCancel, disk.reads)
        assertTrue(job.isCancelled)
    }

    @Test fun theWaitGrowsToFourSeconds() {
        assertEquals(listOf(250L, 500L, 1_000L, 2_000L, 4_000L, 4_000L, 4_000L), (1L..7L).map(::storedReadBackoffMillis))
    }
}
