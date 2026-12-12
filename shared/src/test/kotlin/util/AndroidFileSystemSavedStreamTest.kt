package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AndroidFileSystemSavedStreamTest {
    // Audit 25: a file in a save location is streamed in pieces, not handed over as one array.
    @Test
    fun aFileInAFolderLocationIsStreamedInPieces() = runBlocking {
        val root = Files.createTempDirectory("futacha-stream").toFile()
        try {
            val payload = ByteArray(300_000) { (it % 241).toByte() }
            File(root, "one/videos").mkdirs()
            File(root, "one/videos/1.mp4").writeBytes(payload)
            val fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
            val out = ByteArrayOutputStream()
            var reads = 0
            fileSystem.readByteStream(SaveLocation.Path(root.absolutePath), "one/videos/1.mp4") { source ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = source.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    out.write(buffer, 0, count); reads++
                }
            }.getOrThrow()

            assertContentEquals(payload, out.toByteArray())
            assertTrue(reads > 1)
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * Phase 14 stage 4 (12-B4): the platform streams a large file; what the reads allocate does not grow with its size.
     * The whole-file reads are only the tests' (WholeReadFileSystemDefaults). Counted over every thread, as the reads
     * run on the IO dispatcher.
     */
    @Test
    fun aLargeFileIsReadAndCopiedWithoutHoldingItWhole() = runBlocking {
        val root = Files.createTempDirectory("futacha-stream-large").toFile()
        try {
            val size = 64 * 1024 * 1024
            File(root, "one").mkdirs()
            val source = File(root, "one/big.bin")
            source.outputStream().use { out ->
                val chunk = ByteArray(1024 * 1024) { it.toByte() }
                repeat(size / chunk.size) { out.write(chunk) }
            }
            val fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
            val drain: suspend (FileReadSource) -> Long = { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    total += count
                }
                total
            }
            val limit = size / 8L
            val (byPath, pathBytes) = allocatedDuring { fileSystem.readByteStream(source.absolutePath, drain).getOrThrow() }
            assertEquals(size.toLong(), byPath)
            assertTrue(pathBytes < limit, "readByteStream(path) allocated $pathBytes bytes for a $size-byte file")
            val (byLocation, locationBytes) = allocatedDuring {
                fileSystem.readByteStream(SaveLocation.Path(root.absolutePath), "one/big.bin", drain).getOrThrow()
            }
            assertEquals(size.toLong(), byLocation)
            assertTrue(locationBytes < limit, "readByteStream(location) allocated $locationBytes bytes for a $size-byte file")
            // linkOrCopy takes paths inside the app's files (a link where it can, a copy otherwise: both stream).
            val files = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "b4-large")
            files.mkdirs()
            source.copyTo(File(files, "big.bin"), overwrite = true)
            val (_, copyBytes) = allocatedDuring {
                fileSystem.linkOrCopy("b4-large/big.bin", "b4-large/copy/big.bin").getOrThrow()
            }
            assertEquals(size.toLong(), File(files, "copy/big.bin").length())
            files.deleteRecursively()
            assertTrue(copyBytes < limit, "linkOrCopy allocated $copyBytes bytes for a $size-byte file")
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun <T> allocatedDuring(block: suspend () -> T): Pair<T, Long> {
        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        fun allocated(): Long = threads.getThreadAllocatedBytes(threads.allThreadIds).filter { it > 0 }.sum()
        val before = allocated()
        val result = block()
        return result to (allocated() - before)
    }
}
