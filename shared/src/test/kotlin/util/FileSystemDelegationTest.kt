package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A wrapper written "FileSystem by delegate" that changes one single step sees that step in every save made of
 * several steps. Such saves used to be members with a body, which the wrapper forwarded whole: the steps then ran on
 * the delegate and a test's fault or counter on them was skipped without a sign.
 */
class FileSystemDelegationTest {
    private val base = SaveLocation.Path("/save")

    private class Hooked(private val disk: FaultyFileSystem) : FileSystem by disk {
        val written = mutableListOf<String>()
        var failWrites = false
        override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Unit> {
            written += relativePath
            if (failWrites) return Result.failure(java.io.IOException("hooked failure"))
            return disk.writeByteStream(base, relativePath, block)
        }
        override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Boolean> {
            written += relativePath
            if (!failWrites) return disk.writeIntoNewFile(base, relativePath, block)
            return disk.writeIntoNewFile(base, relativePath) { throw java.io.IOException("hooked failure") }
        }
    }

    @Test
    fun theReplacingWriteGoesThroughTheWrappersWrite() = runBlocking {
        for (atomic in listOf(true, false)) {
            val disk = FaultyFileSystem()
            val fs = if (atomic) object : FileSystem by Hooked(disk) {
                override fun supportsAtomicReplace(base: SaveLocation) = true
            } else Hooked(disk)
            val hooked = if (fs is Hooked) fs else null
            val saved = fs.writeByteStreamReplacing(base, "a.txt") { it.write(byteArrayOf(1, 2)) }
            if (hooked != null) assertEquals(1, hooked.written.size, "the write reached the wrapper: ${hooked.written}")
            assertTrue(saved.isSuccess, "saved: $saved")
        }
    }

    @Test
    fun theNewFileWriteGoesThroughTheWrappersStepAndItsFailureRemovesOnlyItsFile() = runBlocking {
        val disk = FaultyFileSystem()
        val fs = Hooked(disk)
        assertEquals("b.txt", fs.writeNewByteStream(base, "b.txt") { it.write(byteArrayOf(3)) }.getOrThrow())
        assertEquals(listOf("b.txt"), fs.written)
        fs.failWrites = true
        assertTrue(fs.writeNewByteStream(base, "c.txt") { it.write(byteArrayOf(4)) }.isFailure)
        assertEquals(listOf("b.txt", "c.txt"), fs.written)
        assertTrue(!disk.exists(base, "c.txt"), "the file this write made is removed")
        assertTrue(disk.readBytes(base, "b.txt").getOrThrow().contentEquals(byteArrayOf(3)))
    }
}
