package com.valoser.futacha.shared.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** A screen's repeating work runs while the screen is shown and stands still while it is stopped (virtual time). */
@RunWith(RobolectricTestRunner::class)
class WhileShownTest {
    @get:Rule val compose = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun theTicksStandStillWhileTheScreenIsStopped() {
        compose.mainClock.autoAdvance = false
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        var ticks = -1
        var reads = 0
        var nowShown = 0L
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ticks = rememberTicksWhileShown(1_000)
                nowShown = rememberNowWhileShown(1_000) { reads++; reads * 1_000L }
                BasicText("$ticks $nowShown")
            }
        }}
        compose.mainClock.advanceTimeBy(3_500)
        compose.waitForIdle()
        assertEquals(3, ticks)
        val readsShown = reads
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        assertEquals(3, ticks, "stopped: no tick")
        assertEquals(readsShown, reads, "stopped: the clock is not read")
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(readsShown + 1, reads, "shown again: read at once")
        compose.mainClock.advanceTimeBy(2_100)
        compose.waitForIdle()
        assertEquals(5, ticks)
    }

    /** A loop that waits with [awaitShown] does no step while stopped (STARTED, stopped, started again). */
    @Test fun aLoopThatAwaitsTheScreenDoesNoStepWhileStopped() {
        compose.mainClock.autoAdvance = false
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        var steps = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val shown = rememberScreenShown()
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    while (true) {
                        kotlinx.coroutines.delay(1_000)
                        shown.awaitShown()
                        steps++
                    }
                }
            }
        }}
        compose.mainClock.advanceTimeBy(3_500)
        compose.waitForIdle()
        assertEquals(3, steps)
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        val stoppedSteps = steps
        assertEquals(true, stoppedSteps <= 4, "stopped: at most the step already under way ($stoppedSteps)")
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        assertEquals(stoppedSteps, steps, "stopped: no step")
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeBy(2_100)
        compose.waitForIdle()
        assertEquals(true, steps >= stoppedSteps + 2, "shown again: the steps go on ($steps)")
    }
}
