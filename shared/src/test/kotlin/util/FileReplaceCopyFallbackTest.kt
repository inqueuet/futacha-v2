package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A chosen folder whose provider will not rename: the whole new file is copied into the usual name. A copy the provider
 * ends early, or one cancelled half way, never leaves a cut file under the usual name nor removes the whole new file:
 * once the earlier file is gone, the new one stays recorded (read in place of the name; see WriteJournal) until it has
 * the name, and the next start gives it the name.
 */
class FileReplaceCopyFallbackTest {
    private val base = SaveLocation.TreeUri("content://tree/test")
    private val path = "save/index.json"
    private val old = ByteArray(25) { 1 }
    private val new = ByteArray(90_000) { 2 }

    private fun noRename(disk: FaultyFileSystem, reads: (String, FileReadSource) -> FileReadSource = { _, it -> it }, writes: ((String) -> Unit)? = null) =
        object : FileSystem by disk {
            override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
                Result.success<RenameOutcome>(RenameOutcome.Unsupported)
            override suspend fun <T> readByteStream(base: SaveLocation, relativePath: String, block: suspend (FileReadSource) -> T) =
                disk.readByteStream(base, relativePath) { block(reads(relativePath, it)) }
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
                disk.writeByteStream(base, relativePath) { sink -> writes?.invoke(relativePath); block(sink) }
        }

    private fun wholeFiles(disk: FaultyFileSystem) =
        disk.snapshot().filterKeys { !it.contains(".partial-") && !it.contains("/$WRITE_JOURNAL_DIRECTORY/") }

    /** What a reader of the file gets now, and the usual name once the next start (on a storage that renames) finished it. */
    private suspend fun readNowAndAfterTheNextStart(disk: FaultyFileSystem): Pair<ByteArray?, ByteArray?> {
        val now = disk.readBytesWithin(base, path, 1_000_000).getOrNull()
        disk.finishInterruptedWrites()
        return now to disk.readBytes(base, path).getOrNull()
    }

    /** Each rename in a chosen folder asks the provider for the folder afresh: a save renames once, into its name. */
    @Test
    fun aSaveIntoAChosenFolderRenamesOnlyOnce() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val renames = mutableListOf<String>()
        val fs = object : FileSystem by disk {
            override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> {
                renames += "$fromRelative -> $toRelative"
                return disk.renameIfAbsent(base, fromRelative, toRelative)
            }
        }
        val saved = fs.writeByteStreamReplacing(base, path) { it.write(new) }.getOrThrow()
        assertEquals(path, saved)
        assertTrue(disk.readBytes(base, path).getOrThrow().contentEquals(new))
        assertEquals(1, renames.size, "renames: $renames")
        val left = wholeFiles(disk).keys.toList()
        assertTrue(left.size == 1 && left.single().endsWith("/$path"), "only the saved file is left: $left")
    }

    private fun cutAt(size: Int, input: FileReadSource) = object : FileReadSource {
        var once = false
        override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (once) return -1
            once = true
            return input.read(bytes, offset, minOf(length, size))
        }
    }

    /** A new file that reads short is not known to be whole: the earlier file is not touched, now or at the next start. */
    @Test
    fun aNewFileThatReadsShortLeavesTheEarlierOne() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val saved = noRename(disk, { name, input -> if (".partial-" in name) cutAt(100, input) else input })
            .writeByteStreamReplacing(base, path) { it.write(new) }
        assertTrue(saved.isFailure, "$saved")
        val (now, afterNextStart) = readNowAndAfterTheNextStart(disk)
        assertTrue(now?.contentEquals(old) == true && afterNextStart?.contentEquals(old) == true, "the earlier file stays")
        assertEquals(1, wholeFiles(disk).size)
    }

    @Test
    fun aCopyTheProviderEndsEarlyKeepsTheWholeNewFile() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        // The new file is read whole when it is looked at before the earlier one goes, and short when it is copied.
        var readsOfTheNew = 0
        val shortCopy: (String, FileReadSource) -> FileReadSource = { name, input ->
            if (".partial-" in name && ++readsOfTheNew > 1) cutAt(100, input) else input
        }
        val saved = noRename(disk, shortCopy).writeByteStreamReplacing(base, path) { it.write(new) }
        assertTrue(saved.isFailure, "a short copy is not taken for the file: $saved")
        assertTrue(readsOfTheNew > 1, "the copy was read")
        val files = wholeFiles(disk).values.map { it.size }
        assertTrue(files.none { it in 1 until new.size && it != old.size }, "a cut file is left: $files")
        val (now, afterNextStart) = readNowAndAfterTheNextStart(disk)
        assertTrue(now?.contentEquals(new) == true, "the whole new file is read in place of the name: ${now?.size}")
        assertTrue(afterNextStart?.contentEquals(new) == true, "the next start gives it the name: ${afterNextStart?.size}")
    }

    @Test
    fun aCancelledCopyLeavesNoCutFileUnderTheName() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val fs = object : FileSystem by noRename(disk) {
            override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
                disk.writeIntoNewFile(base, relativePath) { output ->
                    if (relativePath == path) {
                        output.write(new, 0, 100)
                        throw CancellationException("cancelled during the copy")
                    }
                    block(output)
                }
        }
        var cancelled = false
        try {
            val _ = fs.writeByteStreamReplacing(base, path) { it.write(new) }.getOrThrow()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled, "the cancellation goes on")
        val visible = disk.readBytes(base, path).getOrNull()
        assertTrue(visible == null || visible.contentEquals(old) || visible.contentEquals(new), "cut file under the name: ${visible?.size}")
        val (now, afterNextStart) = readNowAndAfterTheNextStart(disk)
        assertTrue(now?.contentEquals(new) == true, "the whole new file is kept and read: ${now?.size}")
        assertTrue(afterNextStart?.contentEquals(new) == true, "the next start gives it the name: ${afterNextStart?.size}")
    }

    @Test
    fun aWholeCopyTakesTheNameAndAnEmptyFileIsWhole() = runBlocking {
        for (payload in listOf(new, ByteArray(0))) {
            val disk = FaultyFileSystem()
            disk.writeBytes(base, path, old).getOrThrow()
            val saved = noRename(disk).writeByteStreamReplacing(base, path) { it.write(payload) }.getOrThrow()
            assertEquals(path, saved)
            assertTrue(disk.readBytes(base, path).getOrThrow().contentEquals(payload))
            assertEquals(1, wholeFiles(disk).size, "the dated copy is removed")
        }
    }

    /**
     * A rename that fails (not refused: the storage said nothing about the name) never leads to the copy: the save
     * fails, the whole new file stays recorded and is read in place of the name, and the next start gives it the name.
     */
    @Test
    fun aFailedRenameKeepsTheNewFileRecordedAndWritesNothingUnderTheName() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val written = mutableListOf<String>()
        val fs = object : FileSystem by disk {
            override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
                Result.failure<RenameOutcome>(java.io.IOException("provider error"))
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
                disk.writeByteStream(base, relativePath) { sink -> written += relativePath; block(sink) }
            override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
                disk.writeIntoNewFile(base, relativePath) { sink -> written += relativePath; block(sink) }
        }
        val saved = fs.writeByteStreamReplacing(base, path) { it.write(new) }
        assertTrue(saved.isFailure, "not under its name yet: $saved")
        assertTrue(path !in written, "nothing is written under the usual name: $written")
        val (now, afterNextStart) = readNowAndAfterTheNextStart(disk)
        assertTrue(now?.contentEquals(new) == true, "the whole new file is read in place of the name: ${now?.size}")
        assertTrue(afterNextStart?.contentEquals(new) == true, "the next start gives it the name: ${afterNextStart?.size}")
    }

    private enum class CopyEnd { WOULD_WORK, CANNOT_OPEN, CANCELLED }

    /**
     * A provider without rename, and another app makes the usual name right after the rename was refused (the hardest
     * case: the copy is the next step).
     */
    private fun takenJustBeforeTheCopy(disk: FaultyFileSystem, theirs: ByteArray, end: CopyEnd) = object : FileSystem by disk {
        override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> {
            if (toRelative == path && !disk.exists(base, path)) disk.writeBytes(base, toRelative, theirs).getOrThrow()
            return Result.success(RenameOutcome.Unsupported)
        }
        override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Boolean> {
            // Only once the name is free (a taken name is answered "taken" before anything is opened).
            if (relativePath == path && !disk.exists(base, path)) when (end) {
                CopyEnd.WOULD_WORK -> Unit
                CopyEnd.CANNOT_OPEN -> return Result.failure(java.io.IOException("could not open"))
                CopyEnd.CANCELLED -> throw CancellationException("cancelled at the copy")
            }
            return disk.writeIntoNewFile(base, relativePath, block)
        }
    }

    /** Whether the copy would have worked, could not open, or is cancelled: the other app's file stays as it is. */
    @Test
    fun aNameAnotherAppTookAtTheRenameIsLeftAlone() = runBlocking {
        for (end in CopyEnd.entries) {
            val disk = FaultyFileSystem()
            disk.writeBytes(base, path, old).getOrThrow()
            val theirs = ByteArray(40) { 7 }
            val saved = try {
                takenJustBeforeTheCopy(disk, theirs, end).writeByteStreamReplacing(base, path) { it.write(new) }.getOrThrow()
            } catch (_: CancellationException) {
                null
            }
            assertTrue(disk.readBytes(base, path).getOrThrow().contentEquals(theirs), "$end: the other app's file is untouched")
            assertTrue(saved != path, "$end: the save does not claim the name: $saved")
            assertTrue(wholeFiles(disk).values.any { it.toByteArray().contentEquals(new) }, "$end: the whole new file is kept")
        }
    }
}
