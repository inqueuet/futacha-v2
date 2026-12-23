package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileNameTakenException
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * A save names its file from the source's name and the time (`source_<millis>.jpg`). Two files of the same name saved in
 * the same millisecond, or a file already there, took the name; the save then failed ("is taken") although nothing was
 * wrong (seen in a full-suite run of OriginalMediaSaveIntegrationTest). Now the next free name is used, and the file
 * that was there is never touched.
 */
class SingleMediaSaveFreeNameTest {
    private fun offlineClient() = FakeHttp(HttpStack.OkHttp) { error("Local exports must not use the network") }

    private suspend fun SingleMediaSaveService.save() = saveMedia(
        "/cache/source.jpg", "b", "1",
        baseDirectory = "manual",
        storageDirectoryOverride = "",
        useTypeSubdirectory = false, whenWritten = {}
    )

    @Test fun aTakenTimeNameGoesToTheNextFreeNameAndLeavesTheFileThere() = runBlocking {
        val fs = InMemoryFileSystem()
        val bytes = ByteArray(9_000) { (it % 251).toByte() }
        fs.writeBytes("/cache/source.jpg", bytes).getOrThrow()
        // Every name this save can make from the time in the next two seconds is taken by someone else's file.
        val start = Clock.System.now().toEpochMilliseconds()
        val other = "someone else's".encodeToByteArray()
        for (t in start..start + 2_000) fs.writeBytes("manual/source_$t.jpg", other).getOrThrow()
        val saved = offlineClient().use { client -> SingleMediaSaveService(client.http, fs).save().getOrThrow() }
        assertTrue(saved.fileName.matches(Regex("""source_\d+_2\.jpg""")), saved.fileName)
        assertContentEquals(bytes, fs.readBytes("manual/${saved.relativePath}").getOrThrow())
        for (t in start..start + 2_000) assertContentEquals(other, fs.readBytes("manual/source_$t.jpg").getOrThrow())
    }

    @Test fun whenEveryNameIsTakenTheSaveFailsAndWritesNothing() = runBlocking {
        val backing = InMemoryFileSystem()
        backing.writeBytes("/cache/source.jpg", byteArrayOf(1, 2, 3)).getOrThrow()
        var tried = 0
        val fs = object : FileSystem by backing {
            override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Boolean> {
                tried++
                return Result.success(false)
            }
        }
        val result = offlineClient().use { client -> SingleMediaSaveService(client.http, fs).save() }
        assertTrue(result.exceptionOrNull() is FileNameTakenException, "$result")
        assertEquals(20, tried)
        assertEquals(listOf("source.jpg"), backing.listFiles("/cache").map { it.substringAfterLast('/') })
        assertTrue(backing.listFiles("manual").isEmpty())
    }
}
