package com.valoser.futacha.shared.ui.image

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SampleWhileStartedTest {
    // Audit 66: in the background the sampler woke every 30 seconds to ask whether the app was on screen again.
    @Test fun inTheBackgroundNothingRunsUntilTheAppIsStartedAgain() = runTest {
        val started = MutableStateFlow(true)
        var samples = 0
        val job = launch { sampleWhileStarted(started) { samples++ } }
        runCurrent()
        assertEquals(1, samples)
        advanceTimeBy(5_001)
        assertEquals(2, samples)

        started.value = false
        advanceTimeBy(60L * 60L * 1_000L)
        assertEquals(2, samples, "nothing is sampled while the app is not on screen")

        started.value = true
        runCurrent()
        assertEquals(3, samples)
        job.cancel()
    }
}
