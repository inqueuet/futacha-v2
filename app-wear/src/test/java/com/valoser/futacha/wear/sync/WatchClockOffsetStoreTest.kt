package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchClockReading
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

/**
 * The learned phone clock offset with its clocks: a record from before the time since boot was kept is not trusted, a
 * new one is trusted again after the process restarts, and a clock set right or wrong, or a reboot, makes it relearned.
 */
@RunWith(RobolectricTestRunner::class)
class WatchClockOffsetStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sent = WatchClockReading(wallMillis = 1_700_000_000_000L, elapsedMillis = 90_000_000L, bootCount = 3)
    private val fiveMinutes = 5 * 60_000L

    private fun <T> offMain(block: () -> T): T = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { block() }
    private fun later(elapsed: Long, jump: Long = 0L, boot: Int? = 3) =
        WatchClockReading(sent.wallMillis + elapsed + jump, sent.elapsedMillis + elapsed, boot)

    @Before @After fun clear() {
        context.getSharedPreferences("futacha_watch_clock", Context.MODE_PRIVATE).edit().clear().commit()
        WatchClockOffsetStore.forgetForTest()
    }

    private fun learn() = offMain {
        // The phone's clock is 5 minutes ahead of the watch's, by a quick round trip.
        WatchClockOffsetStore.recordSample(context, sent.wallMillis - 1_000L, sent.wallMillis - 500L + fiveMinutes, received = sent)
    }

    @Test fun aNewSampleIsTrustedAlsoAfterTheProcessRestarts() {
        org.junit.Assert.assertTrue(learn())
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
        WatchClockOffsetStore.forgetForTest()
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
        assertEquals(later(60_000L).wallMillis + fiveMinutes, offMain { WatchClockOffsetStore.phoneNowMillis(context, later(60_000L)) })
    }

    @Test fun theWatchClockSetRightAfterTheSampleIsNotCorrectedTwice() {
        learn()
        val setRight = later(60_000L, jump = fiveMinutes)
        assertNull(offMain { WatchClockOffsetStore.offsetMillisOrNull(context, setRight) })
        assertEquals(setRight.wallMillis, offMain { WatchClockOffsetStore.phoneNowMillis(context, setRight) })
        assertEquals(setRight.wallMillis, WatchClockOffsetStore.phoneNowMillisKnown(setRight))
        WatchClockOffsetStore.forgetForTest()
        assertNull(offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L, jump = -fiveMinutes)) })
    }

    @Test fun aRebootMakesItRelearned() {
        learn()
        WatchClockOffsetStore.forgetForTest()
        assertNull(offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L, boot = 4)) })
    }

    @Test fun aRecordFromBeforeTheTimeSinceBootWasKeptIsNotTrustedUntilTheNextSample() {
        // The earlier form: the offset and the wall time of the sample only.
        context.getSharedPreferences("futacha_watch_clock", Context.MODE_PRIVATE).edit()
            .putLong("offset_millis", fiveMinutes).putLong("learned_at_watch_millis", sent.wallMillis).commit()
        assertNull(offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
        learn()
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
    }

    /**
     * Answers come back in any order within the round-trip limit. A sample answering an earlier request than the kept
     * one's does not replace it, also after the process restarts; before, the last answer to arrive won and an old one put
     * an old offset back. Once the kept one is no longer trusted (the watch clock was set), any usable sample is taken.
     */
    @Test fun anAnswerToAnEarlierRequestDoesNotPutAnOldOffsetBack() {
        val newerReceived = later(2_000L)
        // The answer to the later request (sent 1 s before it arrived) comes first: the phone is 5 minutes ahead.
        org.junit.Assert.assertTrue(offMain {
            WatchClockOffsetStore.recordSample(context, newerReceived.wallMillis - 1_000L, newerReceived.wallMillis - 500L + fiveMinutes, received = newerReceived)
        })
        // Then the answer to an earlier request (sent 1.5 s before it arrived), from when the phone was 7 minutes ahead.
        val olderReceived = later(2_100L)
        org.junit.Assert.assertFalse(offMain {
            WatchClockOffsetStore.recordSample(context, newerReceived.wallMillis - 1_500L, olderReceived.wallMillis - 750L + 7 * 60_000L, received = olderReceived)
        })
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
        WatchClockOffsetStore.forgetForTest()
        org.junit.Assert.assertFalse(offMain {
            WatchClockOffsetStore.recordSample(context, newerReceived.wallMillis - 1_500L, olderReceived.wallMillis - 750L + 7 * 60_000L, received = olderReceived)
        })
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })

        // The watch clock was set back an hour: the kept sample is not trusted, and an answer is taken whatever its time.
        val setBack = later(3_000L, jump = -3_600_000L)
        org.junit.Assert.assertTrue(offMain {
            WatchClockOffsetStore.recordSample(context, setBack.wallMillis - 1_000L, setBack.wallMillis - 500L + 7 * 60_000L, received = setBack)
        })
        assertEquals((7 * 60_000L) as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(4_000L, jump = -3_600_000L)) })
    }

    /**
     * A sample received before the kept one (on the same boot) but handled after it: the kept one is newer news and stays,
     * in this process and after a restart. Before, the kept one looked untrusted against the earlier reading (the time
     * since boot going back), and the older sample replaced it without the request-order check.
     */
    @Test fun aSampleReceivedEarlierButHandledLaterDoesNotReplaceTheKeptOne() {
        val keptReceived = later(2_000L)
        val earlierReceived = later(1_990L)
        org.junit.Assert.assertTrue(offMain {
            WatchClockOffsetStore.recordSample(context, keptReceived.wallMillis - 1_000L, keptReceived.wallMillis - 500L + fiveMinutes, received = keptReceived)
        })
        // Answers an earlier request, from when the phone was 7 minutes ahead.
        org.junit.Assert.assertFalse(offMain {
            WatchClockOffsetStore.recordSample(context, earlierReceived.wallMillis - 1_500L, earlierReceived.wallMillis - 750L + 7 * 60_000L, received = earlierReceived)
        })
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
        WatchClockOffsetStore.forgetForTest()
        org.junit.Assert.assertFalse(offMain {
            WatchClockOffsetStore.recordSample(context, earlierReceived.wallMillis - 1_500L, earlierReceived.wallMillis - 750L + 7 * 60_000L, received = earlierReceived)
        })
        assertEquals(fiveMinutes as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(60_000L)) })
        // After a reboot the time since boot starts again: a sample is taken (the kept one is not trusted there).
        val rebooted = WatchClockReading(keptReceived.wallMillis + 60_000L, 1_000L, 4)
        org.junit.Assert.assertTrue(offMain {
            WatchClockOffsetStore.recordSample(context, rebooted.wallMillis - 1_000L, rebooted.wallMillis - 500L + 7 * 60_000L, received = rebooted)
        })
    }

    /**
     * The order two writers can cross in: the first chose its sample, then the second took a newer one and wrote it, then
     * the first wrote. The first looks again after its write and puts the newer one back, so the file ends with it.
     */
    @Test fun aWriterWhoseTurnIsPassedWritesTheNewerSampleAgain() {
        val received = later(5_000L)
        val olderSentAt = received.wallMillis - 2_000L
        val newerSentAt = received.wallMillis - 1_000L
        var crossed = false
        WatchClockOffsetStore.beforeWriteForTest = {
            if (!crossed) {
                crossed = true
                org.junit.Assert.assertTrue(WatchClockOffsetStore.recordSample(context, newerSentAt, newerSentAt + 400L + fiveMinutes, received = received))
            }
        }
        try {
            // From when the phone was 7 minutes ahead, so the two samples give different offsets.
            offMain { WatchClockOffsetStore.recordSample(context, olderSentAt, olderSentAt + 1_000L + 7 * 60_000L, received = received) }
        } finally {
            WatchClockOffsetStore.beforeWriteForTest = null
        }
        org.junit.Assert.assertTrue(crossed)
        WatchClockOffsetStore.forgetForTest()
        // The newer request's round trip is 1,000 ms: offset = (sent + 400 + 5 min) - (sent + 500).
        assertEquals((fiveMinutes - 100L) as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(6_000L)) })
    }

    /** Answers taken on several threads at once: the kept sample and the file end as the one for the latest request. */
    @Test fun answersTakenAtOnceKeepTheLatestRequestInMemoryAndOnDisk() {
        val received = later(5_000L)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val start = java.util.concurrent.CountDownLatch(1)
            val sentAts = (1..40).map { received.wallMillis - 1_000L - it * 10L }.shuffled(java.util.Random(7))
            val done = sentAts.map { sentAt ->
                pool.submit {
                    start.await()
                    WatchClockOffsetStore.recordSample(context, sentAt, sentAt + 400L + fiveMinutes, received = received)
                }
            }
            start.countDown()
            done.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        // The latest request was sent 1,010 ms before the answers arrived; its offset is the one kept, also from the file.
        // Its round trip is 1,010 ms: offset = (sent + 400 + 5 min) - (sent + 505).
        val expected = fiveMinutes - 105L
        assertEquals(expected as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(6_000L)) })
        WatchClockOffsetStore.forgetForTest()
        assertEquals(expected as Long?, offMain { WatchClockOffsetStore.offsetMillisOrNull(context, later(6_000L)) })
    }
}
