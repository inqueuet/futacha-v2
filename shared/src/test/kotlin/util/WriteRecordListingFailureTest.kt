package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * The write records cannot be listed (a storage error): a reader of a file in a location is not told "no replace is
 * unfinished" and given the earlier content, which a whole new file under its hidden name may have replaced. The read
 * fails instead; the start's recovery leaves every record for the next time and does not fail.
 */
class WriteRecordListingFailureTest {
    private val base = SaveLocation.TreeUri("content://tree/test")
    private val path = "save/index.json"
    private val earlier = ByteArray(25) { 1 }

    private fun recordsUnlistable(disk: FaultyFileSystem) = object : FileSystem by disk {
        override suspend fun listFiles(directory: String): List<String> =
            if (directory.trimEnd('/').endsWith(WRITE_JOURNAL_DIRECTORY)) throw IOException("listing failed") else disk.listFiles(directory)
    }

    @Test fun aReadFailsWhenTheRecordsCannotBeListed() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, earlier).getOrThrow()
        assertContentEquals(earlier, disk.readBytesWithin(base, path, 1_000).getOrThrow(), "listed: the file is read")
        val read = recordsUnlistable(disk).readBytesWithin(base, path, 1_000)
        assertTrue(read.isFailure, "not listed: the read fails instead of giving what may be the earlier content")
    }

    @Test fun theRecoveryLeavesTheRecordsWhenTheyCannotBeListed() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, earlier).getOrThrow()
        recordsUnlistable(disk).finishInterruptedWrites()
        assertContentEquals(earlier, disk.readBytes(base, path).getOrThrow())
    }
}
