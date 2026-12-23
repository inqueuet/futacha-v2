package com.valoser.futacha

import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import com.valoser.futacha.shared.util.WorkQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HistoryRefreshRunGateTest {
    private val gate = BackgroundRunGate<String>()

    private suspend fun run(key: String, release: CompletableDeferred<Unit>? = null, result: String = "ok", runs: MutableList<String>) =
        gate.runExclusive(
            maxWaitMillis = 5_000L,
            wanted = { key },
            doneWork = { key.takeIf { _ -> it == "ok" } }
        ) {
            runs += key
            release?.await()
            result
        }.text()

    private fun GateAnswer<String>.text() = when (this) {
        is GateAnswer.Ran -> value
        GateAnswer.CoveredByAnother -> "covered"
        GateAnswer.GaveUp -> "gave up"
    }

    @Test
    fun overlappingRunOfTheSameGenerationIsSkippedAfterTheFirstFinishes() = runBlocking {
        val runs = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val periodic = async { run("futacha:3", release, runs = runs) }
        yield()
        val oneTime = async { run("futacha:3", runs = runs) }
        yield()
        assertEquals(listOf("futacha:3"), runs)

        release.complete(Unit)

        assertEquals("ok", periodic.await())
        assertEquals("covered", oneTime.await())
        assertEquals(listOf("futacha:3"), runs)
    }

    @Test
    fun waitingRunOfANewGenerationRunsAfterTheOldOne() = runBlocking {
        val runs = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val old = async { run("futacha:3", release, runs = runs) }
        yield()
        val new = async { run("futacha:5", runs = runs) }
        yield()
        release.complete(Unit)

        assertEquals("ok", old.await())
        assertEquals("ok", new.await())
        assertEquals(listOf("futacha:3", "futacha:5"), runs)
    }

    @Test
    fun failedRunDoesNotCoverTheWaitingRun() = runBlocking {
        val runs = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val failed = async { run("futacha:3", release, result = "retry", runs = runs) }
        yield()
        val next = async { run("futacha:3", runs = runs) }
        yield()
        release.complete(Unit)

        assertEquals("retry", failed.await())
        assertEquals("ok", next.await())
        assertEquals(2, runs.size)
    }

    /** A feature turned on while a run works: its work was read before, so it covers no run that wants the feature. */
    @Test
    fun aRunCoversOnlyTheWorkItReadAtItsStart() = runBlocking {
        val settings = java.util.concurrent.atomic.AtomicReference("history")
        val release = CompletableDeferred<Unit>()
        val ran = mutableListOf<String>()
        suspend fun once(wait: CompletableDeferred<Unit>?) = gate.runExclusive(5_000L, { settings.get() }, { it }) {
            val work = settings.get()
            ran += work
            wait?.await()
            work
        }
        val first = async { once(release) }
        yield()
        settings.set("history+watch")
        val second = async { once(null) }
        yield()
        release.complete(Unit)
        val _ = first.await()
        assertEquals("history+watch", second.await().text())
        assertEquals(listOf("history", "history+watch"), ran)
    }

    /** Settings that cannot be read: the run runs (and says so itself), it is not taken for covered. */
    @Test
    fun aRunWhoseWorkIsNotKnownIsNotCovered() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val runs = mutableListOf<String>()
        val first = async { run("futacha:3", release, runs = runs) }
        yield()
        val second = async { gate.runExclusive(5_000L, { null }, { null }) { "ran" } }
        yield()
        release.complete(Unit)
        assertEquals("ok", first.await())
        assertEquals("ran", second.await().text())
    }

    @Test
    fun laterRunAfterAFinishedRunIsNotSkipped() = runBlocking {
        val runs = mutableListOf<String>()
        assertEquals("ok", run("futacha:3", runs = runs))
        assertEquals("ok", run("futacha:3", runs = runs))
        assertEquals(2, runs.size)
    }

    @Test
    fun aWaitThatGaveUpIsNotACoveredRunAndDoesNotLoseTheGate() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val runs = mutableListOf<String>()
        val holder = async { run("futacha:3", release, runs = runs) }
        yield()
        val timedOut = gate.runExclusive(
            maxWaitMillis = 50L,
            wanted = { "futacha:3" },
            doneWork = { "futacha:3" }
        ) { "ran" }
        assertEquals("the same work, and nobody did it", GateAnswer.GaveUp, timedOut)
        release.complete(Unit)
        holder.await()
        assertEquals("ok", run("futacha:5", runs = runs))
    }

    @Test
    fun ledgerIsReadAndWrittenInOneStepSoAMatchIsDeliveredOnce() = runBlocking {
        val notified = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val deliveries = AtomicInteger()
        val queue = WorkQueue("deliveries", maxRequests = 16)
        val start = CompletableDeferred<Unit>()
        val runs = List(8) {
            async(Dispatchers.Default) {
                start.await()
                deliverNewMatchesOnce(
                    queue = queue,
                    matches = listOf("thread-1"),
                    filterNew = { matches -> matches.filterNot { it in notified } },
                    markDelivered = { notified += it },
                    deliver = {
                        deliveries.incrementAndGet()
                        delay(20)
                        true
                    }
                )
            }
        }
        start.complete(Unit)
        assertTrue(runs.awaitAll().all { it.isSuccess })
        assertEquals(1, deliveries.get())
    }

    /** No lock is held while the step works: a step on another thread sees no lock of this one held. */
    @Test
    fun theStepRunsOffTheCallersThreadWithNoLockHeld() = runBlocking {
        val queue = WorkQueue("deliveries", maxRequests = 4)
        val caller = Thread.currentThread()
        var threads = emptyList<Thread>()
        val answer = deliverNewMatchesOnce(queue, listOf("a"), { it }, {}) { threads = threads + Thread.currentThread(); true }
        assertTrue(answer.isSuccess)
        assertTrue("the step ran on the caller's thread", threads.none { it == caller })
    }

    /** A match whose delivery failed (no id kept, nothing posted) or whose step failed stays new for the next run. */
    @Test
    fun undeliveredMatchesStayNewForTheNextRun() = runBlocking {
        val notified = mutableSetOf<String>()
        var deliveries = 0
        val queue = WorkQueue("deliveries", maxRequests = 4)
        repeat(2) {
            val _ = deliverNewMatchesOnce( // a delivery that posted nothing: the step itself succeeds
                queue = queue,
                matches = listOf("thread-1"),
                filterNew = { matches -> matches.filterNot { it in notified } },
                markDelivered = { notified += it },
                deliver = { deliveries += 1; false }
            )
        }
        val failed = deliverNewMatchesOnce(queue, listOf("thread-1"), { it }, { notified += it }) { error("the ledger could not be read") }
        assertTrue(failed.isFailure)
        assertEquals(2, deliveries)
        assertEquals(emptySet<String>(), notified)
    }

    @Test
    fun runThatSkippedABusyStepDoesNotCoverTheWaitingRun() = runBlocking {
        val runs = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val coverage = BackgroundRunCoverage()
        // A manual history refresh held the refresher: the worker skipped only that step (H4-4).
        val busy = async {
            gate.runExclusive(
                maxWaitMillis = 5_000L,
                wanted = { "futacha:3" },
                doneWork = { "futacha:3".takeIf { coverage.isComplete } }
            ) {
                runs += "busy"
                release.await()
                coverage.runSkippingIfBusy(isBusy = { it is IllegalStateException }) {
                    throw IllegalStateException("History refresh is already running")
                }
                runs += "later steps"
                "ok"
            }
        }
        yield()
        val waiting = async { run("futacha:3", runs = runs) }
        yield()
        release.complete(Unit)

        assertEquals("ok", busy.await().text())
        assertEquals("ok", waiting.await())
        assertEquals(listOf("busy", "later steps", "futacha:3"), runs)
    }

    @Test
    fun runSkippingIfBusyRethrowsOtherFailures() = runBlocking {
        val coverage = BackgroundRunCoverage()
        val thrown = runCatching {
            coverage.runSkippingIfBusy(isBusy = { it is IllegalStateException }) {
                throw java.io.IOException("network")
            }
        }.exceptionOrNull()

        assertTrue(thrown is java.io.IOException)
        assertTrue(coverage.isComplete)
        assertEquals("done", coverage.runSkippingIfBusy(isBusy = { true }) { "done" })
    }

    @Test
    fun workWaitsForTheSwitchThatEnqueuedItToClearItsJournal() = runBlocking {
        val journalGeneration = java.util.concurrent.atomic.AtomicReference<Long?>(7L)
        val clearer = async(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.delay(100L)
            journalGeneration.set(null)
        }

        // Before M4-3 the work saw the journal and finished without refreshing.
        assertTrue(awaitModeSwitchJournalCleared(7L, { journalGeneration.get() }, maxWaitMillis = 5_000L, pollMillis = 10L))
        clearer.await()
    }

    @Test
    fun workGivesUpWaitingOnlyForItsOwnStuckJournal() = runBlocking {
        assertEquals(false, awaitModeSwitchJournalCleared(7L, { 7L }, maxWaitMillis = 50L, pollMillis = 10L))
        // Another generation's journal is left to the work's own generation check.
        assertTrue(awaitModeSwitchJournalCleared(7L, { 9L }, maxWaitMillis = 50L, pollMillis = 10L))
        assertTrue(awaitModeSwitchJournalCleared(7L, { null }, maxWaitMillis = 50L, pollMillis = 10L))
        assertTrue(awaitModeSwitchJournalCleared(-1L, { -1L }, maxWaitMillis = 50L, pollMillis = 10L))
    }
}
