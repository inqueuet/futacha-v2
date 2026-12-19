package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The settings screens' busy flags (one per process, shared by every settings screen) are cleared however the work
 * ends: before, a work cancelled before it started (its screen's scope ended first) left the flag on, and the backup
 * and clear buttons stayed disabled until the process ended.
 */
class ToshiakiSettingsWorkFlagTest {
    private fun run(endBeforeStart: Boolean, fail: Boolean, cancelWhileRunning: Boolean): Pair<Boolean, Int> {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val flag = mutableStateOf(false)
        val failures = mutableListOf<Throwable>()
        val hold = CompletableDeferred<Unit>()
        var worked = 0
        val job = launchMarkedWork(scope, flag, onFailure = { failures += it }) {
            worked++
            if (cancelWhileRunning) hold.await()
            if (fail) error("broke")
        }
        assertTrue(flag.value, "on from the call")
        if (endBeforeStart) scope.cancel()
        dispatcher.scheduler.runCurrent()
        if (cancelWhileRunning) job.cancel()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(if (fail && !endBeforeStart && !cancelWhileRunning) 1 else 0, failures.size)
        return flag.value to worked
    }

    @Test fun theFlagIsClearedHoweverTheWorkEnds() {
        for (endBeforeStart in listOf(false, true)) for (fail in listOf(false, true)) for (cancelWhileRunning in listOf(false, true)) {
            val (flag, worked) = run(endBeforeStart, fail, cancelWhileRunning)
            val what = "endBeforeStart=$endBeforeStart fail=$fail cancelWhileRunning=$cancelWhileRunning"
            assertFalse(flag, what)
            assertEquals(if (endBeforeStart) 0 else 1, worked, what)
        }
    }
}
