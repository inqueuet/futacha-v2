package com.valoser.futacha

import android.os.Looper
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.TaskCompletionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Phase 14 stage 4 (11-S2): where kotlinx-coroutines-play-services' await differs from the hand-written wait, the
 * old answers are kept (WatchTaskWaitPinTest pins the rest). A task cancelled by Play services gives null, not a
 * cancellation of the caller; the caller's own cancellation still ends the wait.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WatchTaskAwaitTest {
    @Test
    fun aTaskCancelledByPlayServicesGivesNull() = runTest {
        val token = CancellationTokenSource()
        val source = TaskCompletionSource<String>(token.token)
        val waiting = async { source.task.awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) }
        testScheduler.runCurrent()
        token.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(waiting.await())
    }

    @Test
    fun theCallersCancellationEndsTheWait() = runTest {
        val source = TaskCompletionSource<String>()
        val waiting = async { source.task.awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS) }
        testScheduler.runCurrent()
        waiting.cancel()
        testScheduler.runCurrent()
        assertTrue(waiting.isCancelled)
        assertTrue(runCatching { waiting.await() }.exceptionOrNull() is CancellationException)
    }
}
