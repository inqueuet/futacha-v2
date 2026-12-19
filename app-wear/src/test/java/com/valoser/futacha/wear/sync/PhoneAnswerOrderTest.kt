package com.valoser.futacha.wear.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watch's own send order decides between answers to requests it sent, whatever either clock says; the clocks decide
 * only when that order is not known.
 */
class PhoneAnswerOrderTest {
    /** Served for the later request (the phone's clock set back to 500), then a late "not served" for the earlier one at 9,000. */
    @Test fun aLateAnswerToAnEarlierRequestLosesAfterThePhoneClockWentBack() {
        val order = PhoneModeOrder()
        val earlier = order.requestSent(1_000)
        val later = order.requestSent(2_000)
        assertTrue(order.status(supported = true, phoneNowMillis = 500, answersRequestSentAtWatchMillis = later, watchNowMillis = 2_100))
        assertFalse(order.status(supported = false, phoneNowMillis = 9_000, answersRequestSentAtWatchMillis = earlier, watchNowMillis = 2_200))
        assertFalse(order.unsupported)
    }

    /** The watch's clock set back between the two requests: still the later sent wins, in both orders of arrival. */
    @Test fun theSendOrderHoldsAcrossAWatchClockSetBack() {
        for (laterFirst in listOf(true, false)) {
            val order = PhoneModeOrder()
            val earlier = order.requestSent(5_000)
            val later = order.requestSent(10) // the watch clock went back
            val answers = listOf(
                { order.status(supported = false, phoneNowMillis = 300, answersRequestSentAtWatchMillis = earlier, watchNowMillis = 20) },
                { order.status(supported = true, phoneNowMillis = 200, answersRequestSentAtWatchMillis = later, watchNowMillis = 30) },
            )
            if (laterFirst) answers.reversed().forEach { it() } else answers.forEach { it() }
            assertFalse("laterFirst=$laterFirst", order.unsupported)
        }
    }

    @Test fun twoRequestsInTheSameMillisecondGetTheirOwnStamps() {
        val order = PhoneModeOrder()
        val first = order.requestSent(1_000)
        val second = order.requestSent(1_000)
        assertNotEquals(first, second)
        assertTrue(order.status(supported = false, phoneNowMillis = 100, answersRequestSentAtWatchMillis = second, watchNowMillis = 1_001))
        assertFalse(order.status(supported = true, phoneNowMillis = 900, answersRequestSentAtWatchMillis = first, watchNowMillis = 1_002))
        assertTrue(order.unsupported)
    }

    /** The same request answered twice: equal is not newer. */
    @Test fun theSameRequestAnsweredAgainIsNotNewer() {
        val order = PhoneModeOrder()
        val request = order.requestSent(1_000)
        assertTrue(order.status(supported = false, phoneNowMillis = 100, answersRequestSentAtWatchMillis = request, watchNowMillis = 1_001))
        assertFalse(order.status(supported = true, phoneNowMillis = 900, answersRequestSentAtWatchMillis = request, watchNowMillis = 1_002))
        assertTrue(order.unsupported)
    }

    /** An older phone answers no request (0), and a request from before this process is not known: the clocks decide. */
    @Test fun withoutAKnownOrderTheClocksDecide() {
        val order = PhoneModeOrder()
        val request = order.requestSent(1_000)
        assertTrue(order.status(supported = true, phoneNowMillis = 500, answersRequestSentAtWatchMillis = request, watchNowMillis = 1_100))
        assertTrue(order.status(supported = false, phoneNowMillis = 600, answersRequestSentAtWatchMillis = 0, watchNowMillis = 1_200))
        assertTrue(order.unsupported)
        assertTrue(order.status(supported = true, phoneNowMillis = 700, answersRequestSentAtWatchMillis = 777, watchNowMillis = 1_300))
        assertFalse(order.unsupported)
    }
}
