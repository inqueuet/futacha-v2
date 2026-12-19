package com.valoser.futacha

import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.network.MainThreadSafeResponseCloseInterceptor
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * A run of the archive reports sends a batch only while the switch is still as it was when the run began, read right
 * before each send (CLAUDE.md, asynchronous 3). Before, the run read the switch once at its start, and the switch's off
 * cancelled the run through WorkManager only: a cancel refused, unconfirmed or landing after the next send let the run
 * send what was claimed.
 */
@RunWith(RobolectricTestRunner::class)
class ArchiveReportSwitchSendTest {
    private val context = RuntimeEnvironment.getApplication()
    private val databaseName = "archive_report_switch_send_${System.nanoTime()}.db"
    private val server = MockWebServer()
    private val requests = AtomicInteger()
    private val client = createArchiveReportOkHttpClient().newBuilder()
        .apply { interceptors().remove(MainThreadSafeResponseCloseInterceptor) }
        .build()
    private lateinit var store: AndroidCompatibilityStore

    @After fun cleanUp() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        server.close()
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        context.deleteDatabase(databaseName)
    }

    /** [onRequest] runs as each request arrives, before its answer (accepted). */
    private fun start(onRequest: () -> Unit = {}): ArchiveReportSender {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                onRequest()
                return MockResponse.Builder().code(202)
                    .addHeader("Content-Type", "application/json")
                    .body("{\"accepted\":true,\"received\":1,\"retry_after_seconds\":0}")
                    .build()
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return ArchiveReportSender(
            OkHttpFutachaHttp(client),
            endpoint = server.url("/api/v1/viewed-threads").toString(),
            allowTestEndpoint = true
        )
    }

    /** [count] threads noted with the switch on, all due now (two batches for more than 20). */
    private suspend fun noted(count: Int) {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        store.initialize()
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
        val ticket = checkNotNull(store.archiveReportTicket())
        val past = System.currentTimeMillis() - 60_000L
        (1..count).forEach { number ->
            assertTrue(store.enqueueArchiveReport("https://may.2chan.net/b/res/$number.htm", past, ticket).inserted)
        }
    }

    @Test fun aRunBegunBeforeTheSwitchWentOffSendsNothing() = runBlocking {
        noted(3)
        val sender = start()
        val ticket = checkNotNull(store.archiveReportTicket())
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF")
        // The switch was off before the run claimed: nothing is claimed, nothing sent.
        assertFalse(ArchiveReportBatches(store, sender, ticket).sendDue(8))
        assertEquals(0, requests.get())
        assertEquals(3, store.archiveReportOutboxStats().pendingOrRetry)
    }

    @Test fun offAndOnBeforeTheRunSendsNothingOfIt() = runBlocking {
        noted(3)
        val sender = start()
        val ticket = checkNotNull(store.archiveReportTicket())
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF")
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
        assertFalse(ArchiveReportBatches(store, sender, ticket).sendDue(8))
        assertEquals(0, requests.get())
        assertEquals(3, store.archiveReportOutboxStats().pendingOrRetry)
    }

    /** The switch went off and on again between the claim of a batch and its send. */
    @Test fun offAndOnBetweenTheClaimAndTheSendSendsNothingOfTheRun() = runBlocking {
        noted(3)
        val sender = start()
        val ticket = checkNotNull(store.archiveReportTicket())
        val turnedAfterTheClaim = object : ClassicStore by store {
            override suspend fun claimArchiveReportBatch(nowEpochMillis: Long, newRequestId: String) =
                store.claimArchiveReportBatch(nowEpochMillis, newRequestId).also {
                    store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF")
                    store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
                }
        }
        assertFalse(ArchiveReportBatches(turnedAfterTheClaim, sender, ticket).sendDue(8))
        assertEquals(0, requests.get())
        // The claimed batch went back unsent, no attempt counted, and is the first of the next run.
        assertEquals(3, store.archiveReportOutboxStats().pendingOrRetry)
        val again = checkNotNull(store.claimArchiveReportBatch(System.currentTimeMillis(), "12345678-next"))
        assertEquals(0, again.attemptCount)
        assertEquals(3, again.payload.urls.size)
    }

    @Test fun theSwitchTurnedOffDuringASendStopsTheRunBeforeTheNextBatch() = runBlocking {
        noted(25)
        val sender = start(onRequest = {
            runBlocking { store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF") }
        })
        val ticket = checkNotNull(store.archiveReportTicket())
        // The first batch (20) was on its way when the switch went off; the second (5) is not sent.
        assertFalse(ArchiveReportBatches(store, sender, ticket).sendDue(8))
        assertEquals(1, requests.get())
        assertEquals(5, store.archiveReportOutboxStats().pendingOrRetry)
        // Nothing is left sending: with the switch on again, the five are claimed at once.
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON")
        assertEquals(5, checkNotNull(store.claimArchiveReportBatch(System.currentTimeMillis(), "12345678-rest")).payload.urls.size)
    }

    /**
     * The switch's follow-ups run in order and each acts on the switch as stored when it runs: an on whose start is slow
     * to be stored, then an off, end with the runs cancelled. Before, each change ran in a launch of its own, and the off's
     * cancel could be stored before the on's start, which then stayed with the switch off.
     */
    @Test fun anOnThenAnOffEndWithTheRunsCancelled() = runBlocking {
        noted(0)
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val startAsked = kotlinx.coroutines.CompletableDeferred<Unit>()
        val startMayEnd = kotlinx.coroutines.CompletableDeferred<Unit>()
        val work = object : BackgroundWork {
            override suspend fun enqueueUnique(
                name: String,
                policy: androidx.work.ExistingWorkPolicy,
                request: androidx.work.OneTimeWorkRequest
            ): WorkRequestOutcome {
                startAsked.complete(Unit)
                startMayEnd.await()
                calls += "start"
                return WorkRequestOutcome.Stored
            }
            override suspend fun enqueueUniquePeriodic(
                name: String,
                policy: androidx.work.ExistingPeriodicWorkPolicy,
                request: androidx.work.PeriodicWorkRequest
            ) = error("not used")
            override suspend fun cancelUnique(names: List<String>, timeoutMillis: Long) = error("not used")
            override suspend fun cancelByTag(tag: String): WorkRequestOutcome {
                calls += "cancel"
                return WorkRequestOutcome.Stored
            }
            override suspend fun isRunning(name: String) = WorkRunning.NotRunning
        }
        val on = launch(kotlinx.coroutines.Dispatchers.IO) { val _ = ArchiveReportWorker.followSwitch(work, store) }
        startAsked.await()
        store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF")
        val off = launch(kotlinx.coroutines.Dispatchers.IO) { val _ = ArchiveReportWorker.followSwitch(work, store) }
        // The off waits behind the on; let a launch of its own run ahead meanwhile, as before.
        kotlinx.coroutines.delay(300)
        startMayEnd.complete(Unit)
        on.join()
        off.join()
        assertEquals(listOf("start", "cancel"), calls.toList())
    }
}
