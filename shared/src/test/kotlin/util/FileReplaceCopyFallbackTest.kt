package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A chosen folder whose provider will not rename: the whole new file is copied into the usual name. A copy the provider
 * ends early, or one cancelled half way, never leaves a cut file under the usual name nor removes the whole new file.
 */
class FileReplaceCopyFallbackTest {
    private val base = SaveLocation.TreeUri("content://tree/test")
    private val path = "save/index.json"
    private val old = ByteArray(25) { 1 }
    private val new = ByteArray(90_000) { 2 }

    private fun noRename(disk: FaultyFileSystem, reads: (FileReadSource) -> FileReadSource = { it }, writes: ((String) -> Unit)? = null) =
        object : FileSystem by disk {
            override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
                Result.success<String?>(null)
            override suspend fun <T> readByteStream(base: SaveLocation, relativePath: String, block: suspend (FileReadSource) -> T) =
                disk.readByteStream(base, relativePath) { block(reads(it)) }
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
                disk.writeByteStream(base, relativePath) { sink -> writes?.invoke(relativePath); block(sink) }
        }

    private fun wholeFiles(disk: FaultyFileSystem) = disk.snapshot().filterKeys { !it.contains(".partial-") }

    /** Each rename in a chosen folder asks the provider for the folder afresh: a save renames once, into its name. */
    @Test
    fun aSaveIntoAChosenFolderRenamesOnlyOnce() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val renames = mutableListOf<String>()
        val fs = object : FileSystem by disk {
            override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<String?> {
                renames += "$fromRelative -> $toRelative"
                return disk.renameIfAbsent(base, fromRelative, toRelative)
            }
        }
        val saved = fs.writeByteStreamReplacingImpl(base, path) { it.write(new) }.getOrThrow()
        assertEquals(path, saved)
        assertTrue(disk.readBytes(base, path).getOrThrow().contentEquals(new))
        assertEquals(1, renames.size, "renames: $renames")
        val left = wholeFiles(disk).keys.toList()
        assertTrue(left.size == 1 && left.single().endsWith("/$path"), "only the saved file is left: $left")
    }

    @Test
    fun aCopyTheProviderEndsEarlyKeepsTheWholeNewFile() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val shortReads: (FileReadSource) -> FileReadSource = { input ->
            object : FileReadSource {
                var once = false
                override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (once) return -1
                    once = true
                    return input.read(bytes, offset, minOf(length, 100))
                }
            }
        }
        val saved = noRename(disk, shortReads).writeByteStreamReplacingImpl(base, path) { it.write(new) }.getOrThrow()
        assertTrue(saved != path, "a short copy is not taken for the file: $saved")
        assertTrue(disk.readBytes(base, saved).getOrThrow().contentEquals(new))
        val files = wholeFiles(disk).values.map { it.size }
        assertTrue(files.none { it in 1 until new.size && it != old.size }, "a cut file is left: $files")
    }

    @Test
    fun aCancelledCopyLeavesNoCutFileUnderTheName() = runBlocking {
        val disk = FaultyFileSystem()
        disk.writeBytes(base, path, old).getOrThrow()
        val fs = object : FileSystem by noRename(disk) {
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
                disk.writeByteStream(base, relativePath) { output ->
                    if (relativePath == path) {
                        output.write(new, 0, 100)
                        throw CancellationException("cancelled during the copy")
                    }
                    block(output)
                }
        }
        var cancelled = false
        try {
            val _ = fs.writeByteStreamReplacingImpl(base, path) { it.write(new) }.getOrThrow()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled, "the cancellation goes on")
        val visible = disk.readBytes(base, path).getOrNull()
        assertTrue(visible == null || visible.contentEquals(old) || visible.contentEquals(new), "cut file under the name: ${visible?.size}")
        assertTrue(wholeFiles(disk).values.any { it.toByteArray().contentEquals(new) }, "the whole new file is kept")
    }

    @Test
    fun aWholeCopyTakesTheNameAndAnEmptyFileIsWhole() = runBlocking {
        for (payload in listOf(new, ByteArray(0))) {
            val disk = FaultyFileSystem()
            disk.writeBytes(base, path, old).getOrThrow()
            val saved = noRename(disk).writeByteStreamReplacingImpl(base, path) { it.write(payload) }.getOrThrow()
            assertEquals(path, saved)
            assertTrue(disk.readBytes(base, path).getOrThrow().contentEquals(payload))
            assertEquals(1, wholeFiles(disk).size, "the dated copy is removed")
        }
    }
}
