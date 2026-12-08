package com.valoser.futacha.shared.ui.futaber.mht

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

    @Test fun aFileShorterThanReportedIsReadWhole() = runBlocking {
        assertContentEquals(payload, readMhtLimited(Trickle(payload), payload.size * 2L, spool))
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
}
