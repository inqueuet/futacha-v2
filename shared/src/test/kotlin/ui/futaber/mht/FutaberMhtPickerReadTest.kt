package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.util.LatestPickedRead
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FutaberMhtPickerReadTest {
    private val spool: File = Files.createTempDirectory("mht-spool").toFile()

    @AfterTest fun cleanUp() { spool.deleteRecursively() }

    /** Hands out at most a few bytes per read, as a provider stream may. */
    private class Trickle(private val bytes: ByteArray) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at == bytes.size) -1 else bytes[at++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (at == bytes.size) return -1
            val count = minOf(len, 7, bytes.size - at)
            bytes.copyInto(b, off, at, at + count); at += count
            return count
        }
    }

    private val payload = ByteArray(50_000) { (it % 253).toByte() }

    @Test fun aReportedSizeIsReadIntoOneArrayOfThatSize() = runBlocking {
        val read = readMhtLimited(Trickle(payload), payload.size.toLong(), spool)
        assertContentEquals(payload, read)
        assertEquals(0, spool.listFiles()!!.size)
    }

    // Audit 26: an unknown size grew a buffer by doubling and trimmed it at the end, up to twice the file at once.
    @Test fun anUnknownSizeIsSpooledAndReadBackAtItsExactSize() = runBlocking {
        val read = readMhtLimited(Trickle(payload), -1, spool)
        assertContentEquals(payload, read)
        assertEquals(payload.size, read.size)
        assertEquals(0, spool.listFiles()!!.size, "the spool file is removed")
    }

    @Test fun aFileLongerThanReportedIsReadWhole() = runBlocking {
        assertContentEquals(payload, readMhtLimited(Trickle(payload), 1_000, spool))
        assertEquals(0, spool.listFiles()!!.size)
    }

    /** A provider that ends early gives a part of a file, at every length: it was taken in as the whole one. */
    @Test fun aFileShorterThanReportedIsNotTakenForAWholeOne() {
        for (missing in listOf(1, payload.size / 2, payload.size - 1)) {
            val failure = assertFailsWith<IllegalStateException> {
                runBlocking { readMhtLimited(Trickle(payload.copyOf(payload.size - missing)), payload.size.toLong(), spool) }
            }
            assertEquals(MHT_READ_CUT_MESSAGE, failure.message, "$missing bytes short")
            assertEquals(0, spool.listFiles()!!.size)
        }
    }

    @Test fun aFileOverTheLimitIsRefusedAndLeavesNoSpool() {
        val failure = assertFailsWith<IllegalStateException> {
            runBlocking { readMhtLimited(ByteArrayInputStream(payload), -1, spool, limit = 10_000) }
        }
        assertEquals(FUTABER_MHT_TOO_LARGE_MESSAGE, failure.message)
        assertEquals(0, spool.listFiles()!!.size)
        assertFailsWith<IllegalStateException> {
            runBlocking { readMhtLimited(ByteArrayInputStream(payload), 10_000, spool, limit = 10_000) }
        }
        assertTrue(spool.listFiles()!!.isEmpty())
    }

    @Test fun anEmptyFileIsRefused() {
        assertFailsWith<IllegalStateException> { runBlocking { readMhtLimited(ByteArrayInputStream(ByteArray(0)), -1, spool) } }
        assertFailsWith<IllegalStateException> { runBlocking { readMhtLimited(ByteArrayInputStream(ByteArray(0)), 5, spool) } }
    }

    /** Hands out [before] bytes, then returns 0 for a non-empty buffer from then on (against InputStream's contract). */
    private class Stalls(private val bytes: ByteArray, private val before: Int, private val zeroEvery: Int = 0) : InputStream() {
        private var at = 0
        private var reads = 0
        override fun read(): Int = if (at == bytes.size) -1 else bytes[at++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reads++
            if (at == bytes.size) return -1
            if (at >= before) return 0
            if (zeroEvery > 0 && reads % zeroEvery == 0) return 0
            val count = minOf(len, 1_000, before - at, bytes.size - at)
            bytes.copyInto(b, off, at, at + count); at += count
            return count
        }
    }

    @Test fun aStreamThatStopsHandingOutBytesIsGivenUpOnWithAKnownOrUnknownSize() {
        for (declared in listOf(payload.size.toLong(), -1L)) {
            val started = System.nanoTime()
            val failure = assertFailsWith<IllegalStateException> {
                runBlocking { readMhtLimited(Stalls(payload, before = 20_000), declared, spool) }
            }
            assertEquals(MHT_READ_STALLED_MESSAGE, failure.message)
            // Before: it read 0 bytes for ever. Now a few dozen short waits.
            assertTrue(System.nanoTime() - started < 10_000_000_000L, "gave up in time")
            assertTrue(spool.listFiles()!!.isEmpty(), "no spool file is left (size $declared)")
        }
    }

    @Test fun aStreamThatSometimesHandsOutNothingIsStillReadWhole() = runBlocking {
        for (declared in listOf(payload.size.toLong(), -1L)) {
            assertContentEquals(payload, readMhtLimited(Stalls(payload, before = payload.size, zeroEvery = 3), declared, spool))
        }
    }

    @Test fun aSlowEarlierPickNeverReplacesALaterOne() = runBlocking {
        val delivered = mutableListOf<String>()
        val aRead = kotlinx.coroutines.CompletableDeferred<Unit>()
        val reads = LatestPickedRead(this)
        // A: slow, and its read finishes even when cancelled (a provider that does not stop).
        val a = reads.start { isLatest ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { aRead.await() }
            if (isLatest()) delivered += "A"
        }
        kotlinx.coroutines.yield()
        // B is picked right after; it reads at once.
        reads.start { isLatest -> if (isLatest()) delivered += "B" }.join()
        assertTrue(a.isCancelled, "the earlier read is cancelled")
        aRead.complete(Unit)
        a.join()
        assertEquals(listOf("B"), delivered)
    }
}
