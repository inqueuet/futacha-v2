package com.valoser.futacha.shared.util

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Below Android 12L the held icon change asks, on its own thread, whether the process is started
 * (`ProcessLifecycleOwner`'s state). Reading that state needs no main thread in the lifecycle library this app uses
 * (the getter returns the field; only setting it checks the thread). Checked here so that a library that starts to check
 * the reader's thread is found, instead of the held icon silently never changing (the read is inside a catch that counts
 * a failure as "shown").
 */
@RunWith(RobolectricTestRunner::class)
class ProcessStateOffMainTest {
    @Test fun theProcessStateIsReadOffTheMainThread() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val read = pool.submit<Result<Lifecycle.State>> {
                runCatching { ProcessLifecycleOwner.get().lifecycle.currentState }
            }.get(10, TimeUnit.SECONDS)
            assertTrue(read.isSuccess, "read off the main thread: ${read.exceptionOrNull()}")
        } finally {
            pool.shutdownNow()
        }
    }
}
