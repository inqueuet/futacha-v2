package com.valoser.futacha

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Phase 11 audit: the watch alert was sent from the sync manager's scope and the background run returned without
// waiting; a process frozen right after never sent it, while its matches were already recorded as notified.
class WatchAlertSendWaitTest {
    @Test fun theRunWaitsForASendThatEndsInTime() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var sent = false
        val job = scope.launch { delay(150); sent = true }
        awaitJobsBounded(listOf(job), timeoutMillis = 5_000)
        assertTrue(sent)
        scope.cancel()
    }

    @Test fun aSendThatDoesNotEndIsNotWaitedForBeyondTheLimit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val never = CompletableDeferred<Unit>()
        val job = scope.launch { never.await() }
        val started = System.nanoTime()
        awaitJobsBounded(listOf(job), timeoutMillis = 200)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
        // Left running, not cancelled: the manager's scope still owns it.
        assertFalse(job.isCancelled)
        scope.cancel()
    }

    @Test fun nothingToWaitForReturnsAtOnce() = runBlocking {
        awaitJobsBounded(emptyList(), timeoutMillis = 60_000)
    }

    @Test fun theWorkerWaitsForTheSendsItStarted() {
        val worker = java.io.File("src/main/java/com/valoser/futacha/HistoryRefreshWorker.kt").readText()
        assertTrue(worker.contains("watchSyncManager.sendWatchAlert(newMatches) { !notifier.hidesDetails() }?.also(watchAlertSends::add)"))
        assertTrue(worker.contains("awaitJobsBounded(watchAlertSends.toList(), WATCH_ALERT_SEND_WAIT_MILLIS)"))
    }
}
