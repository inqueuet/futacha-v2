package com.valoser.futacha

/**
 * One time limit for waits made one after another: each wait gets what is left, so the limits do not add up (a
 * mode switch waited for the background refresh and then for the watch sync, each with its own 5 s).
 */
internal class WaitDeadline(totalMillis: Long, private val nowMillis: () -> Long = ::monotonicMillis) {
    private val end = nowMillis() + totalMillis.coerceAtLeast(0L)

    /** What is left, never below 0. */
    fun remainingMillis(): Long = (end - nowMillis()).coerceAtLeast(0L)
}

/**
 * Runs [steps] in order within [totalMillis] together. Each step is given the time left (it still asks its work to
 * stop when nothing is left, and waits at most that long) and says whether its work stopped. The names of the steps
 * whose work had not stopped come back, for the log.
 */
internal suspend fun quiesceWithin(
    totalMillis: Long,
    steps: List<Pair<String, suspend (remainingMillis: Long) -> Boolean>>,
    nowMillis: () -> Long = ::monotonicMillis,
): List<String> {
    val deadline = WaitDeadline(totalMillis, nowMillis)
    return steps.mapNotNull { (name, step) -> name.takeUnless { step(deadline.remainingMillis()) } }
}

private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000
