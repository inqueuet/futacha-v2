package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.classic.runCompatAutoScroll
import com.valoser.futacha.shared.util.scrollUnlessHeld
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListScrollsTest {
    @Test
    fun aRefusedScrollLetsTheWorkGoOnAndTheWorksOwnCancelDoesNot() = runBlocking {
        assertTrue(scrollUnlessHeld { })
        assertFalse(scrollUnlessHeld { throw CancellationException("a finger has the list") })
        var wentOn = false
        val work = launch {
            scrollUnlessHeld { awaitCancellation() }
            wentOn = true
        }
        kotlinx.coroutines.yield()
        work.cancel()
        work.join()
        assertFalse(wentOn)
    }

    @Test
    fun anAutoScrollGoesOnAfterAFingerRefusedItsSteps() = runBlocking {
        var steps = 0
        runCompatAutoScroll(
            isAutoScrolling = { steps < 5 }, awaitForeground = {}, canScrollForward = { true }, isDead = { false }, stepDelayMillis = 1,
            scrollStep = { if (++steps < 4) throw CancellationException("a finger has the list") },
            reload = {}, stopDead = {},
        )
        assertEquals(5, steps)
    }
}
