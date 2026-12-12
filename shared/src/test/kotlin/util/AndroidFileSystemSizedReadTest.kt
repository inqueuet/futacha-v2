package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals

/**
 * Files are read into a buffer sized from their length (no growing and no last copy); empty, small and large files
 * still read back exactly.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidFileSystemSizedReadTest {
    @Test
    fun filesOfEverySizeReadBackExactly() = runBlocking {
        val root = Files.createTempDirectory("futacha-sized-read").toFile()
        try {
            val fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
            for (size in listOf(0, 1, 31, 32, 33, 8_192, 8_193, 3_000_001)) {
                val payload = ByteArray(size) { (it % 251).toByte() }
                val file = File(root, "f$size.bin").apply { writeBytes(payload) }
                assertContentEquals(payload, fileSystem.readBytes(file.absolutePath).getOrThrow(), "size $size")
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun filled(output: SizedByteOutput, size: Int): ByteArray {
        val payload = ByteArray(size) { (it % 249).toByte() }
        var at = 0
        while (at < size) {
            val n = minOf(8_192, size - at)
            output.write(payload, at, n)
            at += n
        }
        return payload
    }

    /** A length that was right, too long, too short or not given: the bytes read back exactly. */
    @Test
    fun aWrongOrMissingLengthStillReadsExactly() {
        for ((declared, actual) in listOf(100_000L to 100_000, 100_000L to 90_000, 10_000L to 30_000, 0L to 50_000, 0L to 0)) {
            val output = SizedByteOutput(declared)
            val payload = filled(output, actual)
            assertContentEquals(payload, output.bytes(), "declared $declared, actual $actual")
        }
        val exact = SizedByteOutput(1_000)
        filled(exact, 1_000)
        kotlin.test.assertSame(exact.bytes(), exact.bytes(), "the right length is handed over without a copy")
    }

    /** Each new array is asked for first: one that would not fit fails with the message, not out of memory. */
    @Test
    fun anArrayThatWouldNotFitIsRefusedBeforeItIsMade() {
        val real = HeapHeadroom.available
        try {
            HeapHeadroom.available = { 10L * 1024 * 1024 }
            kotlin.test.assertFailsWith<NotEnoughMemoryException> { SizedByteOutput(16L * 1024 * 1024) }

            // Shorter than it said: the trimmed copy is asked for when the first array has taken the memory.
            var left = 20L * 1024 * 1024
            HeapHeadroom.available = { left }
            val short = SizedByteOutput(16L * 1024 * 1024)
            left = 4L * 1024 * 1024
            filled(short, 15 * 1024 * 1024)
            kotlin.test.assertFailsWith<NotEnoughMemoryException> { short.bytes() }

            // Longer than it said: the growth is asked for.
            left = 20L * 1024 * 1024
            val long = SizedByteOutput(9L * 1024 * 1024)
            left = 4L * 1024 * 1024
            kotlin.test.assertFailsWith<NotEnoughMemoryException> { filled(long, 12 * 1024 * 1024) }
        } finally {
            HeapHeadroom.available = real
        }
    }
}
