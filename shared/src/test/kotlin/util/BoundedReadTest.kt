package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BoundedReadTest {
    /** A provider that answers a size it does not keep to (or none: 0), as some do. */
    private class LyingSize(private val disk: FaultyFileSystem, private val claimed: Long) : FileSystem by disk {
        override suspend fun getFileSize(path: String): Long = claimed
        override suspend fun getFileSize(base: SaveLocation, relativePath: String): Long = claimed
    }

    @Test
    fun aFileLargerThanItsSizeSaidStopsAtTheLimit() = runBlocking<Unit> {
        val disk = FaultyFileSystem()
        disk.writeBytes("big.json", ByteArray(5_000_000) { 'a'.code.toByte() }).getOrThrow()
        for (claimed in listOf(10L, 0L)) {
            val fs = LyingSize(disk, claimed)
            val read = fs.readBytesWithin("big.json", 1_000_000)
            assertIs<ReadLimitExceededException>(read.exceptionOrNull(), "claimed $claimed")
        }
    }

    @Test
    fun aFileWithinTheLimitIsReadWhole() = runBlocking<Unit> {
        val disk = FaultyFileSystem()
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        disk.writeBytes("ok.bin", bytes).getOrThrow()
        assertTrue(disk.readBytesWithin("ok.bin", 200_000).getOrThrow().contentEquals(bytes))
        assertEquals("héllo", disk.also { it.writeString("t.txt", "héllo").getOrThrow() }.readStringWithin("t.txt", 16).getOrThrow())
        assertIs<ReadLimitExceededException>(disk.readBytesWithin("ok.bin", 199_999).exceptionOrNull())
    }

    @Test
    fun readsThatShareABudgetStopTogether() = runBlocking<Unit> {
        val disk = FaultyFileSystem()
        repeat(5) { disk.writeBytes("e$it.json", ByteArray(300_000)).getOrThrow() }
        val budget = DecodeBudget(1_000_000)
        val results = (0 until 5).map { disk.readBytesWithin("e$it.json", 2_000_000, budget) }
        assertEquals(3, results.count { it.isSuccess }, "three files fit in the budget")
        results.filter { it.isFailure }.forEach { assertIs<DecodeBudgetExhaustedException>(it.exceptionOrNull()) }
    }

    @Test
    fun aPlainFileAndAStreamStopAtTheLimit() {
        val file = java.io.File.createTempFile("bounded", ".txt").apply { deleteOnExit(); writeText("x".repeat(70_000)) }
        assertIs<ReadLimitExceededException>(runCatching { file.readTextWithin(SMALL_STATE_FILE_MAX_BYTES) }.exceptionOrNull())
        assertEquals(70_000, file.readTextWithin(70_000).length)
        val stream = java.io.ByteArrayInputStream(ByteArray(10))
        assertIs<ReadLimitExceededException>(runCatching { stream.readBytesWithin(9) }.exceptionOrNull())
    }

    /**
     * The size is a hint (an early refusal, the array's first size): one that cannot be looked up does not fail the
     * read, and the limit still holds. A failed look-up failed every read through this part (a kept attachment, a
     * saved thread's metadata) whose provider could not tell a size.
     */
    @Test
    fun aSizeThatCannotBeLookedUpIsNoReasonToFail() = runBlocking<Unit> {
        val disk = FaultyFileSystem()
        val location = SaveLocation.TreeUri("content://tree/x")
        disk.writeBytes("/data/a.bin", ByteArray(100) { 1 }).getOrThrow()
        disk.writeBytes(location, "b.bin", ByteArray(100) { 2 }).getOrThrow()
        val sizeUnknown = object : FileSystem by disk {
            override suspend fun getFileSize(path: String): Long = throw java.io.IOException("no size")
            override suspend fun getFileSize(base: SaveLocation, relativePath: String): Long = throw java.io.IOException("no size")
        }
        assertEquals(100, sizeUnknown.readBytesWithin("/data/a.bin", 1_000).getOrThrow().size)
        assertEquals(100, sizeUnknown.readBytesWithin(location, "b.bin", 1_000).getOrThrow().size)
        assertIs<ReadLimitExceededException>(sizeUnknown.readBytesWithin("/data/a.bin", 99).exceptionOrNull())
        assertIs<ReadLimitExceededException>(sizeUnknown.readBytesWithin(location, "b.bin", 99).exceptionOrNull())
    }
}
