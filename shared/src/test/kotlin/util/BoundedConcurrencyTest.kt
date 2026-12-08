package com.valoser.futacha.shared.util

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class BoundedConcurrencyTest {
    @Test
    fun keepsInputOrderAndNeverRunsMoreThanTheLimit() = runBlocking {
        val running = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val result = (0 until 12).toList().mapOrderedBounded(3) { index, item ->
            peak.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
            delay((12 - index) * 5L)
            running.decrementAndGet()
            item * 2
        }
        assertEquals((0 until 12).map { it * 2 }, result)
        assertEquals(3, peak.get())
    }

    @Test
    fun folderSaveRunsOneAtATimeUntilTheFirstSuccess() = runBlocking {
        val running = AtomicInteger(0)
        val peakBeforeSuccess = AtomicInteger(0)
        val result = (0 until 8).toList().mapFolderSaveBounded(4, succeeded = { it >= 0 }) { index, _ ->
            val now = running.incrementAndGet()
            if (index <= 2) peakBeforeSuccess.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            delay(10)
            running.decrementAndGet()
            if (index < 2) -1 else index
        }
        assertEquals(listOf(-1, -1) + (2 until 8).toList(), result)
        assertEquals(1, peakBeforeSuccess.get())
    }
}
