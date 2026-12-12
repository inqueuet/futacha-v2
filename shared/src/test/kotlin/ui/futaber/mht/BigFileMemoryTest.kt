package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.ui.ftutter.FtutterAes
import com.valoser.futacha.shared.ui.ftutter.ftutterDecryptBackup
import com.valoser.futacha.shared.util.HeapHeadroom
import com.valoser.futacha.shared.util.NOT_ENOUGH_MEMORY_MESSAGE
import com.valoser.futacha.shared.util.NotEnoughMemoryException
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Big ftutter backups and MHT files: no array of the whole size is made twice over, and a file that does not fit in
 * the memory left is refused with a message before its arrays are made. Allocation is measured on this thread.
 */
class BigFileMemoryTest {
    private val realHeadroom = HeapHeadroom.available
    private val spool = Files.createTempDirectory("big-file-memory").toFile()

    @AfterTest fun restore() {
        HeapHeadroom.available = realHeadroom
        spool.deleteRecursively()
    }

    /** Far below the arrays of 16 to 24 MiB refused here; what is left is the coroutine and test machinery. */
    private val REFUSED_BEFORE_ARRAYS = 4L * 1024 * 1024

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private inline fun <T> allocatedBy(block: () -> T): Pair<T, Long> {
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        val result = block()
        return result to threads.getThreadAllocatedBytes(id) - before
    }

    private val key = ByteArray(32) { it.toByte() }
    private val iv = ByteArray(16) { (it * 7).toByte() }

    /** A settings file of about [size] bytes, encrypted the way ftutter writes a backup. */
    private fun backup(size: Int): Pair<ByteArray, String> {
        val head = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"flutter.memo\">"
        val tail = "</string>\n</map>\n"
        val xml = head + "a".repeat(size - head.length - tail.length) + tail
        val plain = xml.encodeToByteArray()
        val pad = 16 - plain.size % 16
        return FtutterAes(key).ctr(plain + ByteArray(pad) { pad.toByte() }, iv) to xml
    }

    @Test
    fun aBigBackupIsDecryptedWithoutCopiesOfItsWholeSize() {
        val size = 24 * 1024 * 1024
        val (encrypted, xml) = backup(size)
        val (text, allocated) = allocatedBy { ftutterDecryptBackup(encrypted, key, iv, consumeInput = true) }
        assertEquals(xml, text)
        // The text only (one byte a character here). Before: a decrypted copy, a copy without the padding, a buffer of
        // characters twice the size and the text, five times the file.
        assertTrue(allocated < size * 3L / 2, "allocated $allocated for a file of $size")
    }

    @Test
    fun aBigBackupKeptByTheCallerIsDecryptedIntoOneCopy() {
        val size = 24 * 1024 * 1024
        val (encrypted, xml) = backup(size)
        val kept = encrypted.copyOf()
        val (text, allocated) = allocatedBy { ftutterDecryptBackup(encrypted, key, iv) }
        assertEquals(xml, text)
        assertTrue(encrypted.contentEquals(kept), "the input stays")
        assertTrue(allocated < size * 5L / 2, "allocated $allocated for a file of $size")
    }

    @Test
    fun aBackupThatDoesNotFitIsRefusedBeforeItsArraysAreMade() {
        val (encrypted, _) = backup(24 * 1024 * 1024)
        HeapHeadroom.available = { 16L * 1024 * 1024 }
        val (failure, allocated) = allocatedBy {
            assertFailsWith<NotEnoughMemoryException> { ftutterDecryptBackup(encrypted, key, iv, consumeInput = true) }
        }
        assertEquals(NOT_ENOUGH_MEMORY_MESSAGE, failure.message)
        assertTrue(allocated < REFUSED_BEFORE_ARRAYS, "allocated $allocated before refusing")
        // Once memory is there, the same file is read (picking again works).
        HeapHeadroom.available = realHeadroom
        assertNotNull(ftutterDecryptBackup(encrypted, key, iv, consumeInput = true))
    }

    @Test
    fun anOrdinaryBackupIsNeverRefused() {
        val (encrypted, xml) = backup(64 * 1024)
        HeapHeadroom.available = { 0L }
        assertEquals(xml, ftutterDecryptBackup(encrypted, key, iv))
    }

    /** An MHT whose page has [pageBytes] bytes, followed by [images] pictures of [imageBytes] each. */
    private fun mht(pageBytes: Int, images: Int = 0, imageBytes: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(s: String) = out.write(s.encodeToByteArray())
        text("MIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=\"B\"\r\n\r\n")
        text("--B\r\nContent-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n<html><body>")
        out.write(ByteArray(pageBytes) { 'x'.code.toByte() })
        text("</body></html>\r\n")
        val encoder = java.util.Base64.getMimeEncoder()
        repeat(images) { i ->
            text("--B\r\nContent-Type: image/jpeg\r\nContent-Transfer-Encoding: base64\r\nContent-Location: https://may.2chan.net/b/src/$i.jpg\r\n\r\n")
            out.write(encoder.encode(ByteArray(imageBytes) { (it * 31 + i).toByte() }))
            text("\r\n")
        }
        text("--B--\r\n")
        return out.toByteArray()
    }

    @Test
    fun aPageOverItsOwnLimitIsRefusedBeforeItIsDecoded() {
        val file = mht(FUTABER_MHT_MAX_PAGE_SOURCE_BYTES + 1)
        val (failure, allocated) = allocatedBy { assertFailsWith<FutaberMhtFormatException> { FutaberMhtReader.parse(file) } }
        assertEquals(FUTABER_MHT_PAGE_TOO_LARGE_MESSAGE, failure.message)
        assertTrue(allocated < REFUSED_BEFORE_ARRAYS, "allocated $allocated before refusing")
    }

    @Test
    fun aBigPageThatDoesNotFitIsRefusedBeforeItIsDecodedAndReadWhenItDoes() {
        val file = mht(16 * 1024 * 1024)
        HeapHeadroom.available = { 16L * 1024 * 1024 }
        val (failure, allocated) = allocatedBy { assertFailsWith<NotEnoughMemoryException> { FutaberMhtReader.parse(file) } }
        assertEquals(NOT_ENOUGH_MEMORY_MESSAGE, failure.message)
        assertTrue(allocated < REFUSED_BEFORE_ARRAYS, "allocated $allocated before refusing")
        HeapHeadroom.available = realHeadroom
        assertEquals(16 * 1024 * 1024 + 26, FutaberMhtReader.parse(file).htmlPart?.body?.size)
    }

    @Test
    fun anMhtWithManyPicturesDecodesOnlyItsPageWhenOpened() {
        val file = mht(pageBytes = 64 * 1024, images = 40, imageBytes = 512 * 1024)
        val (document, allocated) = allocatedBy { FutaberMhtReader.parse(file) }
        assertEquals(41, document.parts.size)
        // About 27 MB of pictures stay undecoded until they are used.
        assertTrue(allocated < 4L * 1024 * 1024, "allocated $allocated for a file of ${file.size}")
    }

    /**
     * A file shorter than its reported size: the copy at its real size is made beside the array of the reported size,
     * so it is asked for too. Here the memory left fits the first array and not the copy beside it.
     */
    @Test
    fun aFileShorterThanReportedAsksAgainBeforeItsCopy() = runBlocking {
        val reported = 20L * 1024 * 1024
        val real = 19 * 1024 * 1024
        var asked = 0
        HeapHeadroom.available = { if (asked++ == 0) reported else 10L * 1024 * 1024 }
        val failure = assertFailsWith<NotEnoughMemoryException> {
            readMhtLimited(ByteArrayInputStream(ByteArray(real)), reported, spool)
        }
        assertEquals(real.toLong(), failure.neededBytes)
        assertTrue(spool.listFiles().isNullOrEmpty(), "no spool file is left")
        // With the memory there, the file is read at its real size.
        HeapHeadroom.available = realHeadroom
        assertEquals(real, readMhtLimited(ByteArrayInputStream(ByteArray(real)), reported, spool).size)
    }

    @Test
    fun thePickerAsksBeforeItMakesTheArrayOfTheFile() = runBlocking {
        val size = 24 * 1024 * 1024
        HeapHeadroom.available = { 16L * 1024 * 1024 }
        // Once untimed: the first call loads the classes on the way (megabytes on this thread, whatever the size).
        assertFailsWith<NotEnoughMemoryException> { readMhtLimited(ByteArrayInputStream(ByteArray(0)), size.toLong(), spool) }
        val (failure, allocated) = allocatedBy {
            assertFailsWith<NotEnoughMemoryException> { readMhtLimited(ByteArrayInputStream(ByteArray(0)), size.toLong(), spool) }
        }
        assertEquals(NOT_ENOUGH_MEMORY_MESSAGE, failure.message)
        assertTrue(allocated < REFUSED_BEFORE_ARRAYS, "allocated $allocated before refusing")
        assertTrue(spool.listFiles().isNullOrEmpty(), "no spool file is left")
    }
}
