package com.valoser.futacha.wear.sync

import com.google.android.gms.common.api.Releasable
import com.google.android.gms.tasks.TaskCompletionSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeoutException

/**
 * Phase 14 stage 4 (11-S2, condition 2): a Data Layer result that is not handed over is released. After the limit, or
 * with the caller cancelled as it comes, a late DataItemBuffer no longer stays open; one handed over is the caller's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchDataLayerReadReleaseTest {
    private class Buffer : Releasable {
        @Volatile var released = false
        override fun release() { released = true }
    }

    @Test
    fun aResultAfterTheLimitIsReleased() = runBlocking {
        val source = TaskCompletionSource<Buffer>()
        val thrown = runCatching { awaitDataLayerRead(source.task, timeoutMillis = 50L) }.exceptionOrNull()
        assertTrue("$thrown", thrown is TimeoutException)
        val late = Buffer()
        source.setResult(late)
        assertTrue(late.released)
    }

    @Test
    fun aResultWhileTheCallerIsCancelledIsReleased() = runBlocking {
        val source = TaskCompletionSource<Buffer>()
        val started = CompletableDeferred<Unit>()
        val reading = async(Dispatchers.Default) { started.complete(Unit); awaitDataLayerRead(source.task, timeoutMillis = 10_000L) }
        started.await(); yield()
        reading.cancel()
        val buffer = Buffer()
        source.setResult(buffer)
        runCatching { reading.await() }
        assertTrue(buffer.released)
    }

    @Test
    fun aResultHandedOverIsLeftToTheCaller() = runBlocking {
        val buffer = Buffer()
        val got = awaitDataLayerRead(TaskCompletionSource<Buffer>().apply { setResult(buffer) }.task)
        assertTrue(got === buffer)
        assertFalse(buffer.released)
    }
}
