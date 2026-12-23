package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class MediaSaveDestinationTest {
    private val location = SaveLocation.TreeUri("content://tree/chosen")
    private class DestinationFs(val backing: InMemoryFileSystem = InMemoryFileSystem()) : FileSystem by backing {
        var writable = false
        var cancelled = false
        override suspend fun createDirectory(base: SaveLocation, relativePath: String): Result<Unit> {
            if (cancelled) throw CancellationException("cancel destination check")
            return if (writable) backing.createDirectory(base, relativePath)
                else Result.failure(IllegalStateException("permission lost"))
        }
        override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
            block: suspend (FileWriteSink) -> Unit): Result<Unit> =
            if (writable) backing.writeByteStream(base, relativePath, block)
            else Result.failure(IllegalStateException("permission lost"))
    }
    @Test fun unavailableFolderIsRejectedBeforeAnyMediaRequestForRootAndNestedSaves() = runBlocking {
        for (root in listOf(true, false)) {
            val fs = DestinationFs()
            var requests = 0
            FakeHttp(HttpStack.OkHttp) { requests++; respond(byteArrayOf(1, 2, 3)) }.use { client ->
                val result = SingleMediaSaveService(client.http, fs).saveMedia("https://example.invalid/one.jpg", "b", "1",
                    baseSaveLocation = location, storageDirectoryOverride = if (root) "" else "folder",
                    useTypeSubdirectory = !root, outputFileNameOverride = "one.jpg", whenWritten = {})
                assertTrue(result.isFailure)
                assertEquals(0, requests, "An unavailable destination must not download a payload")
                assertTrue(result.exceptionOrNull()!!.message!!.contains("選び直し"))
            }
        }
    }
    @Test fun reselectedFolderCanBeRetriedAndTheFailedAttemptPreservesOldBytes() = runBlocking {
        val fs = DestinationFs()
        val old = byteArrayOf(9, 8)
        fs.backing.writeBytes(location, "one.jpg", old).getOrThrow()
        var requests = 0
        val fresh = byteArrayOf(1, 2, 3)
        FakeHttp(HttpStack.OkHttp) { requests++; respond(fresh) }.use { client ->
            val saver = SingleMediaSaveService(client.http, fs)
            suspend fun save() = saver.saveMedia("https://example.invalid/one.jpg", "b", "1",
                baseSaveLocation = location, storageDirectoryOverride = "", useTypeSubdirectory = false,
                outputFileNameOverride = "one.jpg", whenWritten = {})
            assertTrue(save().isFailure)
            assertEquals(0, requests)
            assertContentEquals(old, fs.backing.readBytes(location, "one.jpg").getOrThrow())
            fs.writable = true
            val saved = save().getOrThrow()
            assertEquals(1, requests)
            // Another picture is under the name: it stays, and this one goes beside it.
            assertContentEquals(old, fs.backing.readBytes(location, "one.jpg").getOrThrow())
            assertContentEquals(fresh, fs.backing.readBytes(location, saved.relativePath).getOrThrow())
        }
    }
    @Test fun cancellationDuringDestinationCheckDoesNotDownloadOrBecomeASaveFailure() = runBlocking {
        val fs = DestinationFs().apply { cancelled = true }
        var requests = 0
        FakeHttp(HttpStack.OkHttp) { requests++; respond(byteArrayOf(1)) }.use { client ->
            assertFailsWith<CancellationException> {
                SingleMediaSaveService(client.http, fs).saveMedia("https://example.invalid/one.jpg", "b", "1",
                    baseSaveLocation = location, whenWritten = {})
            }
            assertEquals(0, requests)
        }
    }
}
