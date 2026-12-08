package com.valoser.futacha.shared.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLockPasswordSubmitterTest {
    private val legacy =
        "sha256-v1:0123456789abcdef0123456789abcdef:f2cf210a9bf13ca5830ad8a3b2a6790fff9870ab6454e2885e8a02d2cdb34b3d"
    private val pbkdf2 =
        "pbkdf2-v1:100000:0123456789abcdef0123456789abcdef:126078ca03ba9a1bc3c652c8bcdc6c0b551669b2e35d4ce7811549755559d7b9"

    @Test
    fun bothFormatsUnlockWithTheRealVerifier() = runTest {
        val submitter = AppLockPasswordSubmitter()
        val tracker = AppLockAttemptTracker { 0L }
        assertEquals(AppLockSubmitOutcome.Unlocked, submitter.submit("1234", legacy, tracker))
        assertEquals(AppLockSubmitOutcome.Unlocked, submitter.submit("1234", pbkdf2, tracker))
        assertEquals(AppLockSubmitOutcome.Failed(false), submitter.submit("9999", pbkdf2, tracker))
        assertEquals(1, tracker.failedAttempts)
    }

    @Test
    fun aSecondPressWhileCheckingIsNotCounted() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val submitter = AppLockPasswordSubmitter { _, _ -> gate.await() }
        val tracker = AppLockAttemptTracker { 0L }
        val first = async { submitter.submit("wrong", legacy, tracker) }
        yield()
        assertTrue(submitter.isChecking)
        assertEquals(AppLockSubmitOutcome.Ignored, submitter.submit("wrong", legacy, tracker))
        gate.complete(false)
        assertEquals(AppLockSubmitOutcome.Failed(false), first.await())
        assertFalse(submitter.isChecking)
        assertEquals(1, tracker.failedAttempts)
    }

    @Test
    fun failuresStartTheSameCoolDownAsBefore() = runTest {
        val submitter = AppLockPasswordSubmitter { _, _ -> false }
        val tracker = AppLockAttemptTracker { 0L }
        repeat(APP_LOCK_MAX_FAILURES_BEFORE_WAIT - 1) {
            assertEquals(AppLockSubmitOutcome.Failed(false), submitter.submit("x", legacy, tracker))
        }
        assertEquals(AppLockSubmitOutcome.Failed(true), submitter.submit("x", legacy, tracker))
        assertEquals(AppLockSubmitOutcome.LockedOut, submitter.submit("1234", legacy, tracker))
    }
}
