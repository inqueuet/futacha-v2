package com.valoser.futacha.shared.ui.testing

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.testing.PlannedFailures
import com.valoser.futacha.shared.testing.letTimePass
import com.valoser.futacha.shared.ui.WithTestLastingWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A check that nothing happened is worth something only when what might have happened had its time. */
@RunWith(RobolectricTestRunner::class)
class LetTimePassTest {
    @get:Rule val compose = createComposeRule()
    private val done = AtomicInteger()

    private fun showWork(work: suspend () -> Unit) = compose.setContent {
        WithTestLastingWork { LaunchedEffect(Unit) { work(); done.incrementAndGet() } }
    }

    /** What the device tests did before their checks of absence: work behind a delay has not started after it. */
    @Test fun aSleepAndAnIdleWaitDoNotReachWorkBehindADelay() {
        showWork { delay(300) }
        Thread.sleep(600)
        compose.waitForIdle()
        assertEquals(0, done.get(), "a bare sleep would do, and letTimePass is not needed")
    }

    @Test fun workBehindADelayIsReached() {
        showWork { delay(300) }
        compose.letTimePass(600)
        assertEquals(1, done.get())
    }

    /** A delay, then real work off the screen's thread, then a delay again: an auto-save's shape. */
    @Test fun workThatGoesFromOneClockToTheOtherAndBackIsReached() {
        showWork {
            delay(200)
            withContext(Dispatchers.IO) { Thread.sleep(200) }
            delay(200)
        }
        compose.letTimePass(1_500)
        assertEquals(1, done.get())
    }

    /** No more than was asked passes: a check in the middle of a wait stays in the middle. */
    @Test fun noMoreThanWhatWasAskedPasses() {
        showWork { delay(2_000) }
        val before = compose.mainClock.currentTime
        compose.letTimePass(500)
        assertEquals(0, done.get())
        assertTrue(compose.mainClock.currentTime - before in 500L..700L, "${compose.mainClock.currentTime - before} ms passed")
    }

    @Test fun whatMustHoldAllTheTimeIsLookedAtAllTheTime() {
        var looks = 0
        compose.setContent { WithTestLastingWork {} }
        compose.letTimePass(500) { looks++ }
        assertTrue(looks >= 5, "looked $looks times")
    }

    @Test fun aPlannedFailureThatNeverCameFailsTheTest() {
        val failures = PlannedFailures("the save fails")
        assertFailsWith<AssertionError> { failures.assertHappened() }
        assertEquals("full", assertFailsWith<IOException> { failures.fail(IOException("full")) }.message)
        failures.assertHappened()
        assertEquals(1, failures.count)
    }
}
