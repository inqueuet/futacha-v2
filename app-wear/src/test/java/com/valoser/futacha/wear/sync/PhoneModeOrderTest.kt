package com.valoser.futacha.wear.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether the phone serves the watch follows what the phone said last, whatever order the messages arrive in. */
class PhoneModeOrderTest {
    private sealed class Said(val phoneMillis: Long, val unsupported: Boolean) {
        abstract fun deliver(order: PhoneModeOrder, watchNow: Long)
        class Snapshot(at: Long) : Said(at, false) {
            override fun deliver(order: PhoneModeOrder, watchNow: Long) { val _ = order.snapshot(phoneMillis, watchNow) }
            override fun toString() = "snapshot@$phoneMillis"
        }
        class Status(at: Long, private val supported: Boolean, private val answers: Long) : Said(at, !supported) {
            override fun deliver(order: PhoneModeOrder, watchNow: Long) { val _ = order.status(supported, phoneMillis, answers, watchNow) }
            override fun toString() = "status(supported=$supported)@$phoneMillis"
        }
    }

    /**
     * Two snapshots, a "not served" between them, a "served" after, and the first snapshot sent again, in every order and
     * every choice of them: the answer is what the latest of them (by the phone's time) said. Requests are answered
     * without a watch time here (an older phone), so only the phone's time orders them.
     */
    @Test fun theLatestSaidWinsInEveryOrder() {
        val all = listOf(Said.Snapshot(100), Said.Status(200, supported = false, answers = 0), Said.Snapshot(300),
            Said.Status(400, supported = true, answers = 0), Said.Snapshot(100))
        var cases = 0
        for (count in 1..all.size) for (chosen in all.indices.toList().orders(count)) {
            val order = PhoneModeOrder()
            chosen.forEachIndexed { step, i -> all[i].deliver(order, watchNow = 1_000L + step) }
            val latest = chosen.map { all[it] }.maxBy { it.phoneMillis }
            assertEquals(chosen.map { all[it] }.toString(), latest.unsupported, order.unsupported)
            cases++
        }
        assertEquals(325, cases)
    }

    @Test fun theSameSnapshotSentAgainDoesNotClearANewerNotServed() {
        val order = PhoneModeOrder()
        assertTrue(order.snapshot(100, watchNowMillis = 1))
        assertTrue(order.status(supported = false, phoneNowMillis = 200, answersRequestSentAtWatchMillis = 0, watchNowMillis = 2))
        assertFalse(order.snapshot(100, watchNowMillis = 3))
        assertTrue(order.unsupported)
    }

    @Test fun anAnswerToARequestSentAfterTheDecisionIsNewerAcrossAPhoneClockChange() {
        val order = PhoneModeOrder()
        assertTrue(order.status(supported = false, phoneNowMillis = 10_000, answersRequestSentAtWatchMillis = 0, watchNowMillis = 50))
        // The phone's clock was set back; the watch asked again at 60 (after it applied the decision at 50).
        assertTrue(order.status(supported = true, phoneNowMillis = 2_000, answersRequestSentAtWatchMillis = 60, watchNowMillis = 70))
        assertFalse(order.unsupported)
        // A late answer to the request from before the decision (sent at 40) is older on both clocks.
        assertFalse(order.status(supported = false, phoneNowMillis = 1_500, answersRequestSentAtWatchMillis = 40, watchNowMillis = 80))
        assertFalse(order.unsupported)
    }

    @Test fun aWatchClockSetBackStillTakesALaterPhoneTime() {
        val order = PhoneModeOrder()
        assertTrue(order.status(supported = false, phoneNowMillis = 100, answersRequestSentAtWatchMillis = 5_000, watchNowMillis = 5_000))
        // The watch clock went back: its request time is earlier, but the phone's time is later.
        assertTrue(order.status(supported = true, phoneNowMillis = 200, answersRequestSentAtWatchMillis = 10, watchNowMillis = 20))
        assertFalse(order.unsupported)
    }

    @Test fun equalIsNotNewer() {
        val order = PhoneModeOrder()
        assertTrue(order.status(supported = false, phoneNowMillis = 100, answersRequestSentAtWatchMillis = 0, watchNowMillis = 1))
        assertFalse(order.snapshot(100, watchNowMillis = 2))
        assertFalse(order.status(supported = true, phoneNowMillis = 100, answersRequestSentAtWatchMillis = 0, watchNowMillis = 3))
        assertTrue(order.unsupported)
    }

    /** Every ordered choice of [count] of the items. */
    private fun List<Int>.orders(count: Int): List<List<Int>> =
        if (count == 0) listOf(emptyList()) else flatMap { first -> (this - first).orders(count - 1).map { listOf(first) + it } }
}
