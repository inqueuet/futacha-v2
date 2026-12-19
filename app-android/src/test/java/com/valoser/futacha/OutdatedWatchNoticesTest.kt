package com.valoser.futacha

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A dismissed outdated watch stays dismissed whatever a report read before it (the dismissed list is one memory under the
 * monitor that holds the waiting list), and the disk ends with the latest list whichever write runs first.
 */
class OutdatedWatchNoticesTest {
    private val writes = mutableListOf<Runnable>()
    private val queued = Executor { writes += it }

    @Test fun aReportThatReadTheDiskBeforeADismissDoesNotBringTheWatchBack() {
        val notices = OutdatedWatchNotices(queued)
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        // A report whose read of the disk stalls (the memory knows nothing yet), seeing no watch dismissed.
        val stalled = Thread {
            notices.report("watch-1") {
                reading.countDown()
                assertTrue(goOn.await(5, TimeUnit.SECONDS))
                emptyList()
            }
        }.apply { start() }
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        // Meanwhile the same watch is reported again, shown, and dismissed.
        notices.report("watch-1") { emptyList() }
        assertEquals("watch-1", notices.observe().value)
        notices.dismiss("watch-1", readDismissed = { emptyList() }) { }
        assertNull(notices.observe().value)
        goOn.countDown()
        stalled.join(5_000)
        assertNull("the stalled report put the dismissed watch back", notices.observe().value)
    }

    @Test fun theDiskEndsWithTheLatestListWhicheverWriteRunsFirst() {
        val notices = OutdatedWatchNotices(queued)
        notices.report("a") { listOf("old") }
        notices.report("b") { error("read once only") }
        notices.dismiss("a", readDismissed = { error("read once only") }) { written += it }
        notices.dismiss("b", readDismissed = { error("read once only") }) { written += it }
        writes.reversed().forEach(Runnable::run)
        assertEquals(listOf("old", "a", "b"), written.last())
        assertTrue(written.all { it == listOf("old", "a", "b") })
    }

    @Test fun aDismissOfAWatchNotShownChangesNothingAndWritesNothing() {
        val notices = OutdatedWatchNotices(queued)
        notices.report("a") { emptyList() }
        notices.dismiss("b", readDismissed = { emptyList() }) { written += it }
        assertEquals("a", notices.observe().value)
        assertTrue(writes.isEmpty())
        // A watch dismissed before (on the disk) is not shown.
        val fresh = OutdatedWatchNotices(queued)
        fresh.report("x") { listOf("x") }
        assertNull(fresh.observe().value)
    }

    private val written = mutableListOf<List<String>>()
}
