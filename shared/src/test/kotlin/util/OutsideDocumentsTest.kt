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

    /**
     * How long a call waits, on the clock: an app that gives nothing ends it at the silent limit (at every stage of a
     * call), one that keeps giving is waited for past it, and never past the total. A read of an MHT file or a saved
     * page waited for ever, and nothing on the screen said so.
     */
    @Test fun aSilentAppEndsTheCallAndOneThatKeepsGivingDoesNot() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Robolectric.setupContentProvider(StuckProvider::class.java, StuckProvider.AUTHORITY)
        val uri = Uri.parse("content://${StuckProvider.AUTHORITY}/a.jpg")
        fun timed(wait: OutsideWait, work: suspend OutsideCall.() -> Any?): Pair<Result<Any?>, Long> {
            val began = System.nanoTime()
            // The outer limit only keeps the test from hanging when the inner one is missing.
            val result = runBlocking { withTimeoutOrNull(5_000) { outsideCall(wait, work = work) } } ?: Result.failure(AssertionError("no limit"))
            return result to (System.nanoTime() - began) / 1_000_000
        }
        val silent = OutsideWait.Within(silentMillis = 300, totalMillis = 60_000)
        for (stage in listOf("query", "open", "read")) {
            StuckProvider.stuckAt = stage
            StuckProvider.release = CountDownLatch(1)
            try {
                val (result, took) = timed(silent) {
                    runInterruptible {
                        query(context.contentResolver, uri, null) { it.count }
                        read(context.contentResolver, uri) { it.readBytes() }
                    }
                }
                assertIs<OutsideAppSilentException>(result.exceptionOrNull(), "stuck at the $stage")
                assertTrue(took in 250..2_000, "stuck at the $stage: ended after $took ms")
            } finally {
                StuckProvider.release.countDown()
            }
        }
        awaitNothingInFlight()
        StuckProvider.stuckAt = "nowhere"
        // Ten answers 100 ms apart: longer than the silent limit in all, and never silent for that long.
        val (slow, _) = timed(silent) { repeat(10) { Thread.sleep(100); answered() }; "whole" }
        assertEquals("whole", slow.getOrThrow())
        val (endless, took) = timed(OutsideWait.Within(silentMillis = 300, totalMillis = 600)) { runInterruptible { while (true) { Thread.sleep(50); answered() } } }
        assertIs<OutsideAppSilentException>(endless.exceptionOrNull())
        assertTrue(took in 550..2_500, "ended after $took ms")
        awaitNothingInFlight()
    }

    /** A document of [bytes], in pieces of at most [piece]; from [stuckAt] on it waits for [release], deaf to interrupts and closes. */
    private class Document(val bytes: ByteArray, val piece: Int = Int.MAX_VALUE, val stuckAt: Int = Int.MAX_VALUE, val release: CountDownLatch = CountDownLatch(0)) : java.io.InputStream() {
        private var at = 0
        val closes = CopyOnWriteArrayList<String>()
        override fun read(): Int = error("one byte a time")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= stuckAt) awaitIgnoringInterrupts(release)
            if (at == bytes.size) return -1
            val count = minOf(len, piece, bytes.size - at)
            bytes.copyInto(b, off, at, at + count); at += count
            return count
        }
        override fun close() { closes += currentThreadName() }
    }

    private suspend fun FileReadSource.all(buffer: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val into = ByteArray(buffer + 3)
        while (true) {
            val count = read(into, 3, buffer)
            if (count < 0) return out.toByteArray()
            out.write(into, 3, count)
        }
    }

    /** Every byte once and in order, whatever the sizes of the pieces on either end; the stream is closed once, off the caller's thread. */
    @Test fun aDocumentTakenInPiecesIsWhole() {
        val caller = Executors.newSingleThreadExecutor { Thread(it, "caller-thread") }
        try {
            for (size in listOf(0, 1, 65_535, 65_536, 65_537, 300_000)) for (piece in listOf(1_000, Int.MAX_VALUE)) for (buffer in listOf(777, 65_536, 200_000)) {
                val document = Document(ByteArray(size) { (it % 251).toByte() }, piece)
                val read = runBlocking(caller.asCoroutineDispatcher()) { outsideRead({ document }) { it.all(buffer) } }.getOrThrow()
                assertTrue(document.bytes.contentEquals(read), "$size bytes in pieces of $piece into $buffer: ${read.size}")
                awaitNothingInFlight()
                assertEquals(1, document.closes.size)
                assertTrue(document.closes.none { it.startsWith("caller-thread") }, "closed on ${document.closes}")
            }
        } finally {
            caller.shutdownNow()
        }
    }

    @Test fun aDocumentThatCannotBeOpenedOrReadFailsAsItIs() = runBlocking<Unit> {
        assertIs<java.io.FileNotFoundException>(outsideRead({ null }) { it.all(100) }.exceptionOrNull())
        assertEquals("denied", assertIs<SecurityException>(outsideRead({ throw SecurityException("denied") }) { it.all(100) }.exceptionOrNull()).message)
        val broken = object : java.io.InputStream() {
            var reads = 0
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (reads++ == 0) 10 else throw java.io.IOException("gone")
        }
        assertEquals("gone", outsideRead({ broken }) { it.all(100) }.exceptionOrNull()?.message)
        // What the taking itself fails with, or answers without reading to the end.
        val unread = Document(ByteArray(10))
        assertEquals("full", outsideRead<Unit>({ unread }) { throw java.io.IOException("full") }.exceptionOrNull()?.message)
        assertEquals("early", outsideRead({ unread }) { "early" }.getOrThrow())
        awaitNothingInFlight()
    }

    /**
     * An app that never answers (its open, or a read part way), and hears neither the interrupt nor the close: a cancel
     * ends the taking at once with its clean-up, the next document is taken meanwhile, and what the stuck app gives in the
     * end goes nowhere. An import that read the stream itself waited for it, and nothing else could be picked.
     */
    @Test fun aCancelledTakingDoesNotWaitForAStuckApp() = runBlocking<Unit> {
        for (stage in listOf("open", "read")) {
            awaitNothingInFlight()
            val release = CountDownLatch(1)
            val document = Document(ByteArray(100_000) { 1 }, piece = 10_000, stuckAt = if (stage == "read") 20_000 else Int.MAX_VALUE, release = release)
            val taken = java.util.concurrent.atomic.AtomicInteger()
            val cleaned = CountDownLatch(1)
            val job = launch(AppDispatchers.io) {
                val _ = outsideRead({ if (stage == "open") awaitIgnoringInterrupts(release); document }) { source ->
                    try {
                        val buffer = ByteArray(10_000)
                        while (true) { val count = source.read(buffer); if (count < 0) break; val _ = taken.addAndGet(count) }
                    } finally {
                        cleaned.countDown()
                    }
                }
            }
            val until = System.nanoTime() + 5_000_000_000
            while (taken.get() < (if (stage == "read") 20_000 else 0) && System.nanoTime() < until) delay(5)
            delay(50)
            job.cancel()
            val ended = withTimeoutOrNull(500) { job.join() } != null
            // Let go before the check: a cancel that waits would hold the test for ever.
            if (!ended) release.countDown()
            assertTrue(ended, "stuck at the $stage: the cancel waited")
            assertTrue(cleaned.await(0, TimeUnit.SECONDS), "the taking cleaned up")
            assertEquals(1, outsideCallsInFlight(), "the stuck worker holds its place")
            val next = Document(ByteArray(50) { 2 })
            assertEquals(50, outsideRead({ next }) { it.all(100) }.getOrThrow().size)
            val before = taken.get()
            release.countDown()
            awaitNothingInFlight()
            assertEquals(before, taken.get(), "a late piece went nowhere")
        }
    }

    @Test fun aLateAnswerIsReleasedNotLost() = runBlocking {
        val answer = CountDownLatch(1)
        val released = CopyOnWriteArrayList<String>()
        val got = withTimeoutOrNull(100) {
            outsideCall(OutsideWait.UntilCancelled, release = { released += it }) {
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
            outsideCall(OutsideWait.UntilCancelled) {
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
            val worker = runBlocking(caller.asCoroutineDispatcher()) { outsideCall(OutsideWait.UntilCancelled) { currentThreadName() } }.getOrThrow()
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
        val failure = assertIs<java.io.IOException>(outsideCall<Unit>(OutsideWait.UntilCancelled) { throw java.io.IOException("provider failed") }.exceptionOrNull())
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
                    val _ = runCatching { if (form == "call") outsideCall(OutsideWait.UntilCancelled, work = work) else outsideWork(work) }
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
            assertNull(withTimeoutOrNull(20) { outsideCall(OutsideWait.UntilCancelled) { awaitIgnoringInterrupts(answer) } })
        }
        assertEquals(MAX_OUTSIDE_CALLS_IN_FLIGHT, outsideCallsInFlight())
        val started = System.nanoTime()
        assertIs<OutsideAppNotAnsweringException>(outsideCall(OutsideWait.UntilCancelled) { "never runs" }.exceptionOrNull())
        assertIs<OutsideAppNotAnsweringException>(outsideWork { "never runs" }.exceptionOrNull())
        // Through a picker: the refusal is "could not read" (null), which every picker tells; it used to be thrown
        // past the picker and crashed the app.
        assertNull(readImageDataFromUri(ApplicationProvider.getApplicationContext(), Uri.parse("content://stuck/1"), 1_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 100, "refused at once")
        answer.countDown()
        awaitNothingInFlight()
        assertEquals("answered", outsideCall(OutsideWait.UntilCancelled) { "answered" }.getOrThrow())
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
                    val _ = outsideCall(OutsideWait.UntilCancelled) { if (i % 2 == 0) "answer" else { Thread.yield(); "late" } }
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
            assertNull(withTimeoutOrNull(20) { outsideCall(OutsideWait.UntilCancelled) { awaitIgnoringInterrupts(answer) } })
        }
        assertIs<OutsideAppNotAnsweringException>(outsideCall(OutsideWait.UntilCancelled) { "17th" }.exceptionOrNull(), "the cap still holds")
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
        if (stuckAt != "read") {
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(byteArrayOf(-1, -40, -1, -32)) }
            return readEnd
        }
        // Nothing is written until the test lets go: the read waits. A pipe of the system, as the test runtime's createPipe
        // is a file, whose read ends at once.
        val pipe = java.io.File(java.nio.file.Files.createTempDirectory("stuck").toFile(), "pipe")
        check(ProcessBuilder("mkfifo", pipe.path).start().waitFor() == 0)
        val letGo = release
        Thread { java.io.FileOutputStream(pipe).use { awaitIgnoringInterrupts(letGo) } }.start()
        return ParcelFileDescriptor.open(pipe, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String {
        if (stuckAt == "type") awaitIgnoringInterrupts(release)
        return "image/jpeg"
    }
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
