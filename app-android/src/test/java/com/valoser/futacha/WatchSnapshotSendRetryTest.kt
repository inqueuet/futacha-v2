package com.valoser.futacha

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Audit 09: a failed automatic snapshot write was dropped until the next history change or watch request.
@OptIn(ExperimentalCoroutinesApi::class)
class WatchSnapshotSendRetryTest {
    @Test fun aFailedWriteIsTriedAgainUntilItIsWritten() = runTest {
        var calls = 0
        val sent = retryLatestWatchSend(5, { 1_000L shl it.toInt() }) { ++calls >= 3 }
        assertTrue(sent)
        assertEquals(3, calls)
        assertEquals(1_000L + 2_000L, currentTime)
    }

    @Test fun itGivesUpAfterTheLastAttempt() = runTest {
        var calls = 0
        assertFalse(retryLatestWatchSend(5, { 1_000L }) { calls++; false })
        assertEquals(5, calls)
    }

    @Test fun aNewerInputCancelsTheRetries() = runTest {
        var calls = 0
        val job = launch { retryLatestWatchSend(5, { 10_000L }) { calls++; false } }
        advanceTimeBy(5_000L)
        job.cancel()
        advanceTimeBy(60_000L)
        assertEquals(1, calls)
    }

    @Test fun theAutomaticSyncRetriesTheLatestSnapshotOnly() {
        val source = listOf("src/main/java/com/valoser/futacha/WatchSyncManager.kt", "app-android/src/main/java/com/valoser/futacha/WatchSyncManager.kt")
            .map(::File).first { it.isFile }.readText()
        assertTrue(source.contains(".collectLatest { inputs ->"))
        assertTrue(source.contains("retryLatestWatchSend(WATCH_SNAPSHOT_SEND_MAX_ATTEMPTS, ::watchSnapshotRetryDelayMillis) {"))
        assertTrue(source.contains("return sentDataItem"))
    }
}
