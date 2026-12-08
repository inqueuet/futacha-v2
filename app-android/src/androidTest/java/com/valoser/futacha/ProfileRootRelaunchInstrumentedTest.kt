package com.valoser.futacha

import android.app.Activity
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Gemini 12-07 r2 §3-1: B-3 (a) was tested only by reading the source. The new root is started from the Activity in
 * front (API 35 refuses a background start from the Application), it replaces the old task, and a relaunch scheduled
 * before it (the alias path) is dropped, so only one new root comes.
 */
@RunWith(AndroidJUnit4::class)
class ProfileRootRelaunchInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun resumedMains(): List<Activity> {
        var found = emptyList<Activity>()
        instrumentation.runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
        }
        return found
    }

    private fun waitFor(timeoutMillis: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "timed out" }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(50)
        }
    }

    @Test fun theNewRootStartsFromTheFrontActivityAndAScheduledRelaunchIsDropped() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var old: MainActivity? = null
            scenario.onActivity { old = it }
            val app = old!!.application as FutachaApplication
            val created = java.util.concurrent.atomic.AtomicInteger()
            val counter = androidx.test.runner.lifecycle.ActivityLifecycleCallback { activity, stage ->
                if (activity is MainActivity && activity !== old && stage == Stage.CREATED) created.incrementAndGet()
            }
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(counter)
                app.scheduleProfileRootRelaunch(threadDeepLink = null)
                app.relaunchProfileRootFrom(old!!, threadDeepLink = null)
                old!!.finish()
            }
            try {
                waitFor { resumedMains().any { it !== old } }
                val fresh = resumedMains().single { it !== old }
                assertNotSame(old, fresh)
                // The scheduled relaunch waited for the alias to settle; it is dropped, so no second root follows.
                SystemClock.sleep(1_500L + 1_500L) // PROFILE_ALIAS_SETTLE_DELAY_MILLIS (1.5 s) and a margin
                instrumentation.waitForIdleSync()
                assertEquals("one new root", 1, created.get())
                assertTrue(old!!.isFinishing || old!!.isDestroyed)
                instrumentation.runOnMainSync { fresh.finish() }
            } finally {
                instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(counter) }
            }
        }
    }
}
