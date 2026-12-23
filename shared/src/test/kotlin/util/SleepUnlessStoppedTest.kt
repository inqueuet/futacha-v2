package com.valoser.futacha.shared.util

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SleepUnlessStoppedTest {
    @Test fun theWholeTimePassesUnlessStopped() {
        val started = System.nanoTime()
        assertTrue(sleepUnlessStopped(120L) { false })
        assertTrue((System.nanoTime() - started) / 1_000_000L >= 120L)
    }

    @Test fun aStopIsSeenWithinTheCheckTime() {
        val stop = AtomicBoolean(false)
        Thread { Thread.sleep(100); stop.set(true) }.start()
        val started = System.nanoTime()
        assertFalse(sleepUnlessStopped(61_000L) { stop.get() })
        val took = (System.nanoTime() - started) / 1_000_000L
        assertTrue(took < 100L + SLEEP_CHECK_MILLIS + 200L, "stopped after $took ms")
    }

    @Test fun aStopBeforeItStartsDoesNotSleep() {
        assertFalse(sleepUnlessStopped(61_000L) { true })
        assertFalse(sleepUnlessStopped(0L) { true })
        assertEquals(true, sleepUnlessStopped(0L) { false })
    }
}
