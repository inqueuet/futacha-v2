package com.valoser.futacha.shared.util

/**
 * Sleeps [millis] on this thread unless [stopped] says to stop: it looks at [stopped] at least every
 * [SLEEP_CHECK_MILLIS], so a stop is seen within that time. True when the whole time passed, false when it stopped.
 * Throws [InterruptedException] as [Thread.sleep] does. The only place a production thread sleeps for a time it was
 * given: a plain `Thread.sleep` does not notice an OkHttp cancel (it does not interrupt the thread), and a retry pause
 * of up to 61 s held a cancelled call's thread for all of it.
 */
fun sleepUnlessStopped(millis: Long, stopped: () -> Boolean): Boolean {
    if (millis <= 0L) return !stopped()
    val end = System.nanoTime() + millis * 1_000_000L
    while (true) {
        if (stopped()) return false
        val leftNanos = end - System.nanoTime()
        if (leftNanos <= 0L) return true
        Thread.sleep(minOf((leftNanos + 999_999L) / 1_000_000L, SLEEP_CHECK_MILLIS))
    }
}

/** How often [sleepUnlessStopped] looks whether to stop. */
const val SLEEP_CHECK_MILLIS = 50L
