package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Gemini 12-07 M-03: on 再試行, an older session's late FAILED or the older request's late answer overwrote the new one.
class AiInstallSessionTrackerTest {
    private val tracker = AiInstallSessionTracker<String>()

    @Test fun anOlderSessionsLateFailureBeforeTheAnswerIsNotFollowed() {
        val first = tracker.newRequest()
        assertEquals(AiInstallSessionTracker.Answer.Started<String>(null), tracker.started(first, 1))
        val retry = tracker.newRequest()
        assertFalse(tracker.accepts(sessionId = 1, isFinal = true, news = "old FAILED"))
        assertEquals(AiInstallSessionTracker.Answer.Started<String>(null), tracker.started(retry, 2))
        assertFalse(tracker.accepts(1, isFinal = true, news = "old CANCELED"))
        assertTrue(tracker.accepts(2, isFinal = true, news = "new FAILED"))
    }

    @Test fun theNewSessionsOwnFailureBeforeTheAnswerIsFollowedOnceTheAnswerNamesIt() {
        val request = tracker.newRequest()
        assertFalse(tracker.accepts(5, isFinal = true, news = "FAILED 5"))
        assertEquals(AiInstallSessionTracker.Answer.Started("FAILED 5"), tracker.started(request, 5))
    }

    // Gemini 12-07 r2 R2-M10: progress before the answer was shown whatever session it was of; an older session's
    // REQUIRES_USER_CONFIRMATION opened its confirmation. It is held and shown once the answer names its session.
    @Test fun progressBeforeTheAnswerIsShownOnceTheAnswerNamesItsSession() {
        val request = tracker.newRequest()
        assertFalse(tracker.accepts(6, isFinal = false, news = "old REQUIRES_USER_CONFIRMATION"))
        assertFalse(tracker.accepts(7, isFinal = false, news = "DOWNLOADING"))
        assertEquals(AiInstallSessionTracker.Answer.Started("DOWNLOADING"), tracker.started(request, 7))
        assertFalse(tracker.accepts(6, isFinal = false, news = "old REQUIRES_USER_CONFIRMATION"))
        assertTrue(tracker.accepts(7, isFinal = false, news = "INSTALLING"))
    }

    // Gemini 12-07 r2 R2-M10: after a failed request every session's news was followed.
    @Test fun afterAFailedRequestNoSessionsNewsIsFollowedUntilTheNext() {
        val first = tracker.newRequest()
        tracker.started(first, 1)
        val retry = tracker.newRequest()
        assertTrue(tracker.failed(retry))
        assertFalse(tracker.accepts(1, isFinal = true, news = "old FAILED"))
        val again = tracker.newRequest()
        tracker.started(again, 3)
        assertTrue(tracker.accepts(3, isFinal = false, news = "DOWNLOADING"))
    }

    @Test fun anOlderRequestsLateAnswerChangesNothing() {
        val first = tracker.newRequest()
        val second = tracker.newRequest()
        assertEquals(AiInstallSessionTracker.Answer.Stale, tracker.started(first, 1))
        assertFalse(tracker.failed(first))
        assertTrue(tracker.failed(second))
    }

    @Test fun withoutARequestEverySessionsNewsIsFollowed() {
        // A deferred install's news.
        assertTrue(tracker.accepts(3, isFinal = true, news = "deferred"))
    }

    // Audit 2026-12-08 G33: after Play's answer 0 (the module is installed already, nothing to fetch) every session's
    // news was followed, so an older session's late progress turned the state back to "fetching"; no session belongs
    // to that request.
    @Test fun afterTheAnswerZeroNoOlderSessionsNewsIsFollowed() {
        val request = tracker.newRequest()
        tracker.started(request, 0)
        assertFalse(tracker.accepts(4, isFinal = false, news = "DOWNLOADING"))
        assertFalse(tracker.accepts(4, isFinal = true, news = "FAILED"))
        // The next request follows its own session again.
        val next = tracker.newRequest()
        tracker.started(next, 6)
        assertTrue(tracker.accepts(6, isFinal = false, news = "DOWNLOADING"))
    }

    /** A session that failed, was canceled or installed shows no later news of its own (a late DOWNLOADING), in any order. */
    @Test fun anEndedSessionsLateProgressIsNeverFollowed() {
        for (end in listOf("FAILED", "CANCELED", "INSTALLED")) {
            val tracker = AiInstallSessionTracker<String>()
            val generation = tracker.newRequest()
            tracker.started(generation, 8)
            assertTrue(tracker.accepts(8, isFinal = false, news = "DOWNLOADING 10"))
            assertTrue(tracker.accepts(8, isFinal = true, news = end))
            assertFalse(end, tracker.accepts(8, isFinal = false, news = "DOWNLOADING 50"))
            // A new request's own session shows progress again.
            tracker.started(tracker.newRequest(), 9)
            assertTrue(tracker.accepts(9, isFinal = false, news = "DOWNLOADING"))
            assertFalse(tracker.accepts(8, isFinal = false, news = "DOWNLOADING 60"))
        }
    }

    /** A final news held before the answer, then followed with it, ends its session too. */
    @Test fun aHeldFinalNewsFollowedWithTheAnswerEndsItsSession() {
        val tracker = AiInstallSessionTracker<String>()
        val generation = tracker.newRequest()
        assertFalse(tracker.accepts(5, isFinal = true, news = "FAILED 5"))
        assertEquals("FAILED 5", (tracker.started(generation, 5) as AiInstallSessionTracker.Answer.Started).heldNews)
        assertFalse(tracker.accepts(5, isFinal = false, news = "DOWNLOADING 5"))
    }

    /** Without a request (a deferred install), a session's end is final as well. */
    @Test fun aDeferredSessionsEndIsFinalToo() {
        val tracker = AiInstallSessionTracker<String>()
        assertTrue(tracker.accepts(3, isFinal = true, news = "CANCELED"))
        assertFalse(tracker.accepts(3, isFinal = false, news = "DOWNLOADING"))
    }
}
