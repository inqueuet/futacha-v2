package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * A picture already at its name (a save retried into the same folder, the auto-save folder), saved again while the
 * lookup of its name fails and the download is cut: the earlier picture stays. The failed lookup read as "not there", so
 * the write went in place over the picture and the clean-up after the cut removed what was left.
 *
 * The steps are those of the thread save (ThreadSaveNetworkSupport): ask whether the name is taken, then write in place
 * or beside it.
 */
class ThreadSaveFailedLookupTest {
    private val earlier = "img".encodeToByteArray()

    private suspend fun saveCut(fs: FileSystem, target: ThreadSaveBinaryWriteTarget) {
        val replace = threadSaveBinaryTargetExists(fs, target)
        try {
            val _ = writeThreadSaveBinaryStream(fs, target, writeTimeoutMillis = 5_000, replaceExisting = replace) { sink ->
                sink.write("pa".encodeToByteArray(), 0, 2)
                throw java.io.IOException("download cut")
            }
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            // The cut download fails the save; what matters is what it left (nothing is removed by name afterwards,
            // as in the thread save: the write removed what it made).
        }
    }

    private fun unsure(disk: FileSystem) = object : FileSystem by disk {
        override suspend fun exists(path: String): Boolean =
            if (path.endsWith(".jpg")) throw java.io.IOException("lookup failed") else disk.exists(path)
        override suspend fun exists(base: SaveLocation, relativePath: String): Boolean =
            if (relativePath.endsWith(".jpg")) throw java.io.IOException("lookup failed") else disk.exists(base, relativePath)
    }

    @Test fun aPictureWhoseLookupFailsIsNotLostWhenItsDownloadIsCut() = runBlocking {
        val targets = listOf(
            ThreadSaveBinaryWriteTarget(saveLocation = null, relativePath = null, absolutePath = "/virtual/t/b/src/1.jpg"),
            ThreadSaveBinaryWriteTarget(SaveLocation.Path("/virtual/t"), relativePath = "b/src/2.jpg", absolutePath = null),
        )
        for (target in targets) {
            val disk = InMemoryFileSystem()
            val path = target.absolutePath ?: "/virtual/t/${target.relativePath}"
            disk.writeBytes(path, earlier).getOrThrow()
            assertTrue(disk.exists(path))
            saveCut(unsure(disk), target)
            assertContentEquals(earlier, disk.readBytes(path).getOrNull(), "$path after a failed lookup and a cut download")
        }
    }

    /**
     * The same lookup failing, with the whole download: the save succeeds and the new picture is saved. A failed lookup
     * taken for "not there" made the write go in place, where the name was taken, and the save failed.
     */
    @Test fun aPictureWhoseLookupFailsIsSavedWhenItsDownloadIsWhole() = runBlocking {
        val targets = listOf(
            ThreadSaveBinaryWriteTarget(saveLocation = null, relativePath = null, absolutePath = "/virtual/t/b/src/1.jpg"),
            ThreadSaveBinaryWriteTarget(SaveLocation.Path("/virtual/t"), relativePath = "b/src/2.jpg", absolutePath = null),
        )
        val newer = "newer".encodeToByteArray()
        for (target in targets) {
            val disk = InMemoryFileSystem()
            val path = target.absolutePath ?: "/virtual/t/${target.relativePath}"
            disk.writeBytes(path, earlier).getOrThrow()
            val fs = unsure(disk)
            val replace = threadSaveBinaryTargetExists(fs, target)
            val _ = writeThreadSaveBinaryStream(fs, target, writeTimeoutMillis = 5_000, replaceExisting = replace) { sink ->
                sink.write(newer, 0, newer.size)
            }
            assertContentEquals(newer, disk.readBytes(path).getOrNull(), "$path after a failed lookup and a whole download")
        }
    }
}
