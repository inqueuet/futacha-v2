package com.valoser.futacha.shared.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ThreadSavePlatformProtectionTest {
    @Test
    fun secondUserSaveIsRejectedAndTheGateReopensAfterCompletion() = runBlocking {
        coroutineScope {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            // Kotlin/Native runBlocking does not pump a separately dispatched
            // child until the main test thread yields. Start immediately so the
            // gate is definitely held before this test awaits the signal.
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                runExclusiveUserThreadSave {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    "first-complete"
                }
            }

            firstStarted.await()
            var ranSecond = false
            // A refusal is an answer of its own, not a failure a caller must remember to catch.
            assertEquals(ProtectedThreadSave.AnotherSaveRunning, runExclusiveUserThreadSave { ranSecond = true; "should-not-run" })
            assertEquals(false, ranSecond)
            assertEquals("別の保存を実行中です", ProtectedThreadSave.AnotherSaveRunning.message)

            releaseFirst.complete(Unit)
            assertEquals(ProtectedThreadSave.Ran("first-complete"), first.await())
            assertEquals(
                ProtectedThreadSave.Ran("third-complete"),
                runExclusiveUserThreadSave { "third-complete" }
            )
        }
    }
}
