package com.valoser.futacha.shared.billing

import kotlin.test.Test
import kotlin.test.assertEquals

class BillingConnectionCloserTest {
    private var ends = 0
    private val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
    private val closer = BillingConnectionCloser(end = { ends++ }, schedule = { delay, action -> scheduled += delay to action })

    @Test fun aCloseWithoutConsumesEndsAtOnce() {
        closer.closeAfterConsumes(inFlight = false)
        assertEquals(1, ends)
        assertEquals(0, scheduled.size)
    }

    // Audit 51: a close with a consume in flight waited for its reply with no limit.
    @Test fun aConsumeReplyThatNeverComesEndsTheConnectionAtTheDeadline() {
        closer.closeAfterConsumes(inFlight = true)
        assertEquals(0, ends)
        assertEquals(SUPPORT_CONSUME_CLOSE_DEADLINE_MILLIS, scheduled.single().first)
        scheduled.single().second()
        assertEquals(1, ends)
    }

    @Test fun theLastReplyEndsItAndTheDeadlineDoesNotEndItAgain() {
        closer.closeAfterConsumes(inFlight = true)
        closer.closeNow()
        scheduled.single().second()
        closer.closeNow()
        assertEquals(1, ends)
    }

    @Test fun aConnectionSetUpAfterTheCloseIsEndedAgain() {
        closer.closeAfterConsumes(inFlight = false)
        closer.endAgain()
        assertEquals(2, ends)
    }
}
