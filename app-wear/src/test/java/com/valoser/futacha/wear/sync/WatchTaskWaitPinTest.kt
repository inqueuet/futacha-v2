package com.valoser.futacha.wear.sync

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException

/**
 * Phase 14 stage 1, design 3-5 (audit round 2, item 4): the watch's waits on Play services, before 11-S2 replaces them.
 * Both block, so they are called off the main thread here as in the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchTaskWaitPinTest {
    private fun <T> offMain(work: () -> T): T {
        val pool = Executors.newSingleThreadExecutor()
        try {
            return pool.submit<T> { work() }.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun theLimitsStayTheSame() {
        assertEquals(3_000L, DATA_LAYER_LOAD_TIMEOUT_MILLIS)
        assertEquals(10_000L, LEGACY_DATA_ITEM_DELETE_TIMEOUT_MILLIS)
    }

    /** The start-up read: a reply in time is returned; no reply throws at the limit (the caller then reads nothing). */
    @Test
    fun theStartUpReadThrowsAtTheLimit() {
        assertEquals("items", offMain { kotlinx.coroutines.runBlocking { awaitDataLayerRead(TaskCompletionSource<String>().apply { setResult("items") }.task) } })
        val started = System.nanoTime()
        val thrown = runCatching { offMain { kotlinx.coroutines.runBlocking { awaitDataLayerRead(TaskCompletionSource<String>().task, timeoutMillis = 200L) } } }.exceptionOrNull()
        assertTrue("$thrown", thrown is TimeoutException)
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 200L)
        val failed = runCatching {
            offMain { kotlinx.coroutines.runBlocking { awaitDataLayerRead(TaskCompletionSource<String>().apply { setException(IllegalStateException("no Play services")) }.task) } }
        }.exceptionOrNull()
        assertTrue("$failed", failed is ExecutionException)
    }

    /** The old items: every path deleted → done; a timeout or failure stops there, the later paths are not tried. */
    @Test
    fun theOldItemsCleanupStopsAtTheFirstPathThatDoesNotEnd() {
        val tried = mutableListOf<String>()
        fun done(path: String): Task<Int> { tried += path; return TaskCompletionSource<Int>().apply { setResult(1) }.task }
        assertTrue(offMain { deleteLegacyDataItems(::done) })
        assertEquals(LEGACY_WATCH_DATA_ITEM_PATHS, tried)

        tried.clear()
        assertFalse(offMain { deleteLegacyDataItems({ path -> tried += path; TaskCompletionSource<Int>().task }, timeoutMillis = 200L) })
        assertEquals(LEGACY_WATCH_DATA_ITEM_PATHS.take(1), tried)

        tried.clear()
        val failing: (String) -> Task<Int> = { path ->
            tried += path
            TaskCompletionSource<Int>().apply { setException(IllegalStateException("no Play services")) }.task
        }
        assertFalse(offMain { deleteLegacyDataItems(failing) })
        assertEquals(LEGACY_WATCH_DATA_ITEM_PATHS.take(1), tried)
    }
}
