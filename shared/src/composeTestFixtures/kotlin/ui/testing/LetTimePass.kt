package com.valoser.futacha.shared.testing

import androidx.compose.ui.test.junit4.ComposeTestRule

/**
 * Lets [millis] pass as they do for a person: on the real clock (the network, the store, the players) and on the Compose
 * test's own clock (every `delay`, debounce, animation and `LaunchedEffect` of a screen) together.
 *
 * `Thread.sleep` moves only the first and `waitForIdle` does not move the second past a `delay` that waits, so a check
 * that "nothing happened" after either of them held whether the feature was off or on: the work it should have caught had
 * not been given its time. A check of absence comes after this one, and a structural test
 * (DeviceTestPausesArchitectureTest) keeps bare sleeps out of the device tests that show Compose screens.
 *
 * [each] runs about every 50 ms, for what must hold all the time and not only at the end.
 */
fun ComposeTestRule.letTimePass(millis: Long, each: () -> Unit = {}) {
    require(millis > 0) { "no time to let pass: $millis" }
    val realStart = System.nanoTime()
    val clockStart = mainClock.currentTime
    while (true) {
        val passed = (System.nanoTime() - realStart) / 1_000_000
        // The Compose clock follows the real one, so work that goes from a delay to the network and back to a delay has
        // both of its times.
        val due = clockStart + minOf(passed, millis) - mainClock.currentTime
        if (due > 0) mainClock.advanceTimeBy(due)
        waitForIdle()
        each()
        if (passed >= millis) return
        Thread.sleep(minOf(LOOK_MILLIS, millis - passed))
    }
}

private const val LOOK_MILLIS = 50L
