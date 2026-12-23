package com.valoser.futacha.shared.testing

import java.util.concurrent.atomic.AtomicInteger

/**
 * The failures a test puts in on purpose, counted: a fake that is to fail says [fail] instead of throwing by itself, and
 * the test ends with [assertHappened]. Without the count, a test of "a failed save loses nothing" passes when the save is
 * never reached (the row it starts from changed, a lookup came later than the wait), and tried nothing.
 */
class PlannedFailures(private val what: String) {
    private val happened = AtomicInteger()

    val count: Int get() = happened.get()

    /** Counts one failure and throws [cause]. */
    fun fail(cause: Throwable): Nothing {
        happened.incrementAndGet()
        throw cause
    }

    /** Fails the test when the failure it is about never came. */
    fun assertHappened() {
        if (count == 0) throw AssertionError("the failure this test is about never came: $what")
    }
}
