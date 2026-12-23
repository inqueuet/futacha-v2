package com.valoser.futacha.shared.ai

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A binding of the on-device AI worker that can never connect is unbound at once, and the request asking is answered
 * at once: a bind Android refused, and a null binding. Only the messenger was forgotten before, so the connection stayed
 * bound (the :ai process held) and the next request reused it.
 */
@RunWith(RobolectricTestRunner::class)
class OnDeviceAiBindingTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val worker = ComponentName(app, "com.valoser.futacha.shared.ai.AndroidAiWorkerService")

    @Test fun aRefusedBindIsUnbound() {
        shadowOf(app).declareComponentUnbindable(worker)
        val availability = availabilityWhileTheMainLooperRuns()
        assertFalse(availability.isAvailable)
        assertEquals(1, shadowOf(app).unboundServiceConnections.size)
    }

    @Test fun aNullBindingIsUnbound() {
        shadowOf(app).setComponentNameAndServiceForBindService(worker, null)
        val availability = availabilityWhileTheMainLooperRuns()
        assertFalse(availability.isAvailable)
        assertEquals(1, shadowOf(app).unboundServiceConnections.size)
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun availabilityWhileTheMainLooperRuns(): AiAvailability {
        val asked = GlobalScope.async(Dispatchers.Default) { createOnDeviceAiService(app).getAvailability() }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!asked.isCompleted || shadowOf(app).unboundServiceConnections.isEmpty()) {
            check(System.nanoTime() < deadline) { "the request was not answered, or the connection not unbound" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { asked.await() }
    }
}
