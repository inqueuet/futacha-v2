package com.valoser.futacha

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Phase 14 stage 1, design 3-5 (audit round 2, item 4): the phone's waits on Play services, before 11-S2 replaces them
 * with `await()` and `withTimeout`. For each: the limit, and what a reply that never comes, comes late or fails gives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WatchTaskWaitPinTest {
    @Test
    fun theLimitsStayTheSame() {
        assertEquals(10_000L, WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
        assertEquals(3_000L, WATCH_CAPABILITY_LOOKUP_TIMEOUT_MILLIS)
    }

    /** A send whose reply never comes gives null at the limit, and a reply after that is dropped. */
    @Test
    fun aSendWithoutAReplyGivesNullAtTheLimit() = runTest {
        val source = TaskCompletionSource<String>()
        val waiting = async { source.task.awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) }
        advanceTimeBy(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS - 1)
        assertTrue("still waiting just before the limit", waiting.isActive)
        advanceTimeBy(2)
        assertNull(waiting.await())
        // The reply after the limit reaches no one (and does not throw on the main thread).
        source.setResult("late")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aReplyInTimeIsReturnedAndAFailureGivesNull() = runTest {
        val ok = TaskCompletionSource<String>()
        val waiting = async { ok.task.awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) }
        testScheduler.runCurrent()
        ok.setResult("sent")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("sent", waiting.await())

        val failing = TaskCompletionSource<String>()
        val failed = async { failing.task.awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) }
        testScheduler.runCurrent()
        failing.setException(IllegalStateException("no watch"))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(failed.await())
    }

    /** A zero or negative limit still waits 1 ms instead of failing at once. */
    @Test
    fun aLimitBelowOneMillisecondWaitsOne() = runTest {
        val source = TaskCompletionSource<String>()
        val waiting = async { source.task.awaitOrNull(0L) }
        testScheduler.runCurrent()
        assertTrue(waiting.isActive)
        advanceTimeBy(2)
        assertNull(waiting.await())
    }

    /** The capability lookup: no reply → null at the limit ("unknown", so the watch is served); a failure → null. */
    @Test
    fun theCapabilityLookupGivesNullWhenItDoesNotAnswer() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val silent = TaskCompletionSource<CapabilityInfo>()
            val started = System.nanoTime()
            val result = pool.submit<Set<String>?> { v2WatchNodeIdsWithin(silent.task, timeoutMillis = 200L) }.get()
            val tookMillis = (System.nanoTime() - started) / 1_000_000
            assertNull(result)
            assertTrue("waited $tookMillis ms", tookMillis >= 200L)

            val failing = TaskCompletionSource<CapabilityInfo>().apply { setException(IllegalStateException("no Play services")) }
            assertNull(pool.submit<Set<String>?> { v2WatchNodeIdsWithin(failing.task) }.get())

            val answered = TaskCompletionSource<CapabilityInfo>().apply { setResult(capability("watch-a", "watch-b")) }
            assertEquals(setOf("watch-a", "watch-b"), pool.submit<Set<String>?> { v2WatchNodeIdsWithin(answered.task) }.get())
        } finally {
            pool.shutdownNow()
        }
    }

    private fun capability(vararg ids: String) = object : CapabilityInfo {
        override fun getName() = "futacha_watch_v2"
        override fun getNodes(): Set<Node> = ids.map { id ->
            object : Node {
                override fun getId() = id
                override fun getDisplayName() = id
                override fun isNearby() = true
            }
        }.toSet()
    }
}
