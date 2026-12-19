package com.valoser.futacha.shared.util

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.ui.picker.readImageDataFromUri
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * OutsideDocuments keeps each of its promises: the caller is never held by the other app (its query, its open, its read),
 * a late answer is released, cancelling stops the provider and closes what was opened, nothing runs on the caller's
 * thread, failures come through as they are, and the waiting form waits for the work to end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutsideDocumentsTest {
    /**
     * A picked image whose provider never answers, at each stage: the read ends within its limit, by the real elapsed
     * time of the whole read. The queries and the open ran on the waiting coroutine, which its timeout could not stop.
     */
    @Test fun aPickedImageReadEndsWithinItsLimitWhereverTheOtherAppStops() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Robolectric.setupContentProvider(StuckProvider::class.java, StuckProvider.AUTHORITY)
        val caller = Executors.newSingleThreadExecutor()
        try {
            for (stage in listOf("query", "open", "read")) {
                StuckProvider.stuckAt = stage
                StuckProvider.release = CountDownLatch(1)
                val started = System.nanoTime()
                val read = caller.submit<Any?> {
                    runBlocking { readImageDataFromUri(context, Uri.parse("content://${StuckProvider.AUTHORITY}/a.jpg"), timeoutMillis = 300) }
                }
                try {
                    assertNull(read.get(5, TimeUnit.SECONDS), "stuck at the $stage: nothing read")
                    val tookMillis = (System.nanoTime() - started) / 1_000_000
                    assertTrue(tookMillis < 3_000, "stuck at the $stage: the read ended after $tookMillis ms")
                } finally {
                    StuckProvider.release.countDown()
                }
            }
        } finally {
            StuckProvider.release.countDown()
            caller.shutdownNow()
        }
    }

    /**
     * A provider that never tells a type frees the caller at the limit (null, as "no type told"), on the clock; its
     * worker keeps its place until the provider answers, then gives it back.
     */
    @Test fun aTypeNotToldEndsWithinItsLimitAndItsPlaceComesBack() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Robolectric.setupContentProvider(StuckProvider::class.java, StuckProvider.AUTHORITY)
        StuckProvider.stuckAt = "type"
        StuckProvider.release = CountDownLatch(1)
        val before = outsideCallsInFlight()
        try {
            val began = System.nanoTime()
            // The outer limit only keeps the test from hanging when the inner one is missing: that shows as too long.
            val type = runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(3_000) {
                    outsideType(context.contentResolver, Uri.parse("content://${StuckProvider.AUTHORITY}/a.jpg"), waitMillis = 300)
                }
            }
            val tookMillis = (System.nanoTime() - began) / 1_000_000
            assertNull(type)
            assertTrue(tookMillis in 300..1_500, "took $tookMillis ms")
            assertEquals(before + 1, outsideCallsInFlight(), "the stuck worker holds its place")
        } finally {
            StuckProvider.release.countDown()
        }
        val until = System.nanoTime() + 5_000_000_000
        while (outsideCallsInFlight() != before && System.nanoTime() < until) Thread.sleep(10)
        assertEquals(before, outsideCallsInFlight())
        StuckProvider.stuckAt = "query"
        assertEquals("image/jpeg", runBlocking { outsideType(context.contentResolver, Uri.parse("content://${StuckProvider.AUTHORITY}/a.jpg")) })
    }

    @Test fun aLateAnswerIsReleasedNotLost() = runBlocking {
        val answer = CountDownLatch(1)
        val released = CopyOnWriteArrayList<String>()
        val got = withTimeoutOrNull(100) {
            outsideCall(release = { released += it }) {
                // Not interruptible: the other app answers when it answers.
                while (!answer.await(10, TimeUnit.MILLISECONDS)) Thread.onSpinWait()
                "late"
            }
        }
        assertNull(got)
        answer.countDown()
        repeat(200) { if (released.isEmpty()) delay(10) }
        assertEquals(listOf("late"), released.toList())
    }

    @Test fun cancellingTellsTheProviderToStopClosesWhatWasOpenedAndEndsTheWorker() = runBlocking {
        val signalled = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val got = withTimeoutOrNull(100) {
            outsideCall {
                try {
                    signal.setOnCancelListener { signalled.countDown() }
                    closeOnCancel(Closeable { closed.countDown() })
                    runInterruptible { CountDownLatch(1).await() }
                } finally {
                    ended.countDown()
                }
            }
        }
        assertNull(got)
        assertTrue(signalled.await(2, TimeUnit.SECONDS), "the provider was told to stop")
        assertTrue(closed.await(2, TimeUnit.SECONDS), "what was opened was closed")
        assertTrue(ended.await(2, TimeUnit.SECONDS), "the worker ended")
    }

    @Test fun nothingRunsOnTheCallersThread() {
        val caller = Executors.newSingleThreadExecutor { Thread(it, "caller-thread") }
        try {
            val worker = runBlocking(caller.asCoroutineDispatcher()) { outsideCall { currentThreadName() } }.getOrThrow()
            // Thread names carry the coroutine's name in debug runs ("caller-thread @coroutine#1").
            assertTrue(!worker.startsWith("caller-thread"), "the work ran on $worker")
            val waited = runBlocking(caller.asCoroutineDispatcher()) { outsideWork { currentThreadName() } }.getOrThrow()
            // The waiting form runs where its caller is (the pickers call it on the IO dispatcher).
            assertTrue(waited.startsWith("caller-thread"), "the waiting form ran on $waited")
        } finally {
            caller.shutdownNow()
        }
    }

    @Test fun aFailureComesThroughAsItIs() = runBlocking<Unit> {
        // As a failed Result, never thrown: each caller says what it means there.
        val failure = assertIs<java.io.IOException>(outsideCall<Unit> { throw java.io.IOException("provider failed") }.exceptionOrNull())
        assertEquals("provider failed", failure.message)
        assertIs<java.io.IOException>(outsideWork<Unit> { throw java.io.IOException("provider failed") }.exceptionOrNull())
    }

    /** The waiting form returns from a cancel only once its work has ended (an import is one at a time). */
    @Test fun theWaitingFormEndsItsWorkBeforeTheCallerGoesOn() = runBlocking {
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val workEnded = java.util.concurrent.atomic.AtomicBoolean(false)
        val job = launch(AppDispatchers.io, start = CoroutineStart.DEFAULT) {
            outsideWork {
                closeOnCancel(Closeable { closed.set(true) })
                try {
                    // A read that only closing ends (not interruptible), as a pipe from another app on Android.
                    while (!closed.get()) Thread.onSpinWait()
                    Thread.sleep(50)
                } finally {
                    workEnded.set(true)
                }
            }
        }
        delay(100)
        job.cancelAndJoin()
        assertTrue(closed.get(), "closing ended the read")
        assertTrue(workEnded.get(), "the work had ended when the caller went on")
    }

    /**
     * Every way a call ends (an answer, a failure, a cancel) in both forms, with a provider whose close takes 400 ms:
     * the caller's thread is free again at once, and what was opened is closed once, never on the caller's thread. A
     * cancel used to close on the caller's thread (the main thread froze for as long as the close took).
     */
    @Test fun noWayOfEndingWaitsForASlowCloseOnTheCallersThread() {
        val caller = Executors.newSingleThreadExecutor { Thread(it, "caller-thread") }
        val callerDispatcher = caller.asCoroutineDispatcher()
        try {
            for (form in listOf("call", "work")) for (end in listOf("answer", "failure", "cancel")) {
                val closes = CopyOnWriteArrayList<String>()
                val closed = CountDownLatch(1)
                val slowClose = Closeable {
                    closes += currentThreadName()
                    Thread.sleep(400)
                    closed.countDown()
                }
                val work: suspend OutsideCall.() -> String = {
                    closeOnCancel(slowClose)
                    when (end) {
                        "answer" -> "done"
                        "failure" -> throw java.io.IOException("provider failed")
                        // A read only a close ends (a pipe from another app). The waiting form runs on its caller's
                        // thread, so there it waits without holding it.
                        else -> if (form == "call") {
                            while (closes.isEmpty()) Thread.onSpinWait()
                            "late"
                        } else kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            while (closes.isEmpty()) delay(5)
                            "late"
                        }
                    }
                }
                val job = kotlinx.coroutines.CoroutineScope(callerDispatcher).launch {
                    val _ = runCatching { if (form == "call") outsideCall(work = work) else outsideWork(work) }
                }
                if (end == "cancel") {
                    Thread.sleep(100)
                    job.cancel()
                }
                // How long until the caller's thread runs something else.
                val asked = System.nanoTime()
                caller.submit {}.get(5, TimeUnit.SECONDS)
                val heldMillis = (System.nanoTime() - asked) / 1_000_000
                runBlocking { withTimeoutOrNull(5_000) { job.join() } }
                assertTrue(heldMillis < 200, "$form/$end held the caller's thread for $heldMillis ms")
                if (end == "cancel") {
                    assertTrue(closed.await(5, TimeUnit.SECONDS), "$form/$end: what was opened was closed")
                    Thread.sleep(50)
                    assertEquals(1, closes.size, "$form/$end closed once: $closes")
                    assertTrue(closes.none { it.startsWith("caller-thread") }, "$form/$end closed on ${closes.first()}")
                }
            }
        } finally {
            caller.shutdownNow()
        }
        awaitNothingInFlight()
    }

    /**
     * A stuck app that ignores every stop holds at most [MAX_OUTSIDE_CALLS_IN_FLIGHT] calls: the next fails at once
     * instead of adding another thread, and once the app answers the places come back.
     */
    @Test fun callsAStuckAppHoldsAreCappedAndComeBack() = runBlocking<Unit> {
        awaitNothingInFlight()
        val answer = CountDownLatch(1)
        repeat(MAX_OUTSIDE_CALLS_IN_FLIGHT) {
            assertNull(withTimeoutOrNull(20) { outsideCall { awaitIgnoringInterrupts(answer) } })
        }
        assertEquals(MAX_OUTSIDE_CALLS_IN_FLIGHT, outsideCallsInFlight())
        val started = System.nanoTime()
        assertIs<OutsideAppNotAnsweringException>(outsideCall { "never runs" }.exceptionOrNull())
        assertIs<OutsideAppNotAnsweringException>(outsideWork { "never runs" }.exceptionOrNull())
        // Through a picker: the refusal is "could not read" (null), which every picker tells; it used to be thrown
        // past the picker and crashed the app.
        assertNull(readImageDataFromUri(ApplicationProvider.getApplicationContext(), Uri.parse("content://stuck/1"), 1_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 100, "refused at once")
        answer.countDown()
        awaitNothingInFlight()
        assertEquals("answered", outsideCall { "answered" }.getOrThrow())
    }

    /**
     * Exactly 0, and no place given back twice: waiting only while the count was above 0 took a count below 0 (places
     * given back twice) for "nothing in flight".
     */
    private fun awaitNothingInFlight() {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (outsideCallsInFlight() != 0 && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(0, outsideCallsInFlight(), "every call gave its place back, once")
        assertEquals(0, outsideOverReleaseCount(), "no call was released past its holders")
    }

    /** Every order of the work's end and the caller's cancel on one call: the place is given back exactly once. */
    @Test fun aCallIsSettledOnceWhateverTheOrderOfItsEndAndItsCancel() {
        val orders = listOf(
            listOf("end", "cancel"), listOf("cancel", "end"), listOf("end", "cancel", "cancel"),
            listOf("cancel", "cancel", "end"),
        )
        for (order in orders) {
            val settled = java.util.concurrent.atomic.AtomicInteger()
            val over = outsideOverReleaseCount()
            val call = OutsideCall { val _ = settled.incrementAndGet() }
            for (event in order) if (event == "end") call.release() else call.cancel()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (settled.get() == 0 && System.nanoTime() < deadline) Thread.sleep(5)
            Thread.sleep(50)
            assertEquals(1, settled.get(), "$order: settled once")
            assertEquals(over, outsideOverReleaseCount(), "$order: no release past the holders")
        }
    }

    /**
     * The answer and the caller's cancel race (a cancel just after the worker answered is the order that gave a place
     * back twice), and callers cancelled before their worker started (its body, and a finally in it, never runs): the
     * count is exactly 0 after, the cap still refuses the 17th, and the threads stay within their own limit.
     */
    @Test fun answersRacingCancelsAndCancelsBeforeTheWorkerStartsLeaveTheCountWhole() = runBlocking<Unit> {
        awaitNothingInFlight()
        val callers = Executors.newFixedThreadPool(8).asCoroutineDispatcher()
        try {
            val calls = (1..400).map { i ->
                launch(callers) {
                    if (i % 4 == 0) {
                        // Cancelled before the call: the worker is cancelled before any thread takes it.
                        coroutineContext[kotlinx.coroutines.Job]!!.cancel()
                    }
                    val _ = outsideCall { if (i % 2 == 0) "answer" else { Thread.yield(); "late" } }
                }
            }
            // Cancel each at a different moment around its answer.
            calls.forEachIndexed { i, job -> if (i % 3 == 0) job.cancel() }
            calls.forEach { it.join() }
            assertTrue(outsideThreadsAlive() <= MAX_OUTSIDE_THREADS, "threads within their own limit")
        } finally {
            callers.close()
        }
        awaitNothingInFlight()
        val answer = CountDownLatch(1)
        repeat(MAX_OUTSIDE_CALLS_IN_FLIGHT) {
            assertNull(withTimeoutOrNull(20) { outsideCall { awaitIgnoringInterrupts(answer) } })
        }
        assertIs<OutsideAppNotAnsweringException>(outsideCall { "17th" }.exceptionOrNull(), "the cap still holds")
        answer.countDown()
        awaitNothingInFlight()
    }
}

/**
 * Waits for [latch] as a call into another app waits: an interrupt does not end it (a binder call cannot be
 * interrupted). A wait that an interrupt ended let a picker whose timeout only interrupted its thread pass.
 */
private fun awaitIgnoringInterrupts(latch: CountDownLatch) {
    var interrupted = false
    while (true) {
        try {
            latch.await()
            break
        } catch (_: InterruptedException) {
            interrupted = true
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
}

/** A provider that stops answering at [stuckAt] ("query", "open", "read" or "type") until [release]. */
class StuckProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "test.stuck.documents"
        @Volatile var stuckAt = "query"
        @Volatile var release = CountDownLatch(0)
    }

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        if (stuckAt == "query") awaitIgnoringInterrupts(release)
        val columns = projection ?: arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME)
        return MatrixCursor(columns).apply {
            addRow(columns.map<String, Any> { if (it == OpenableColumns.SIZE) 4L else "a.jpg" }.toTypedArray())
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (stuckAt == "open") awaitIgnoringInterrupts(release)
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        if (stuckAt != "read") {
            ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(byteArrayOf(-1, -40, -1, -32)) }
        } else {
            // Nothing is written until the test lets go: the read waits on the pipe.
            Thread {
                awaitIgnoringInterrupts(release)
                runCatching { writeEnd.close() }
            }.start()
        }
        return readEnd
    }

    override fun getType(uri: Uri): String {
        if (stuckAt == "type") awaitIgnoringInterrupts(release)
        return "image/jpeg"
    }
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
