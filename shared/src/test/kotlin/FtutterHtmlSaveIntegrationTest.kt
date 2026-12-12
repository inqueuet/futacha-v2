package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.service.*
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.writeByteStreamReplacingImpl
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.*

class FtutterHtmlSaveIntegrationTest {
    @Test fun savedHtmlAndZipContainOnlySelectedAttachmentsWithoutAddingReplies() = runBlocking {
        val fs = InMemoryFileSystem()
        val requested = mutableListOf<String>()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            synchronized(requested) { requested += request.encodedPath }
            if (request.encodedPath.endsWith(".htm")) respond(
                "<html><body><img src=\"https://may.2chan.net/b/thumb/1s.jpg\"><a href=\"https://dec.2chan.net/up2/src/fu1234567.jpg\">あぷ小</a></body></html>",
                headers = mapOf("Content-Type" to "text/html; charset=UTF-8"))
            else respond("image".encodeToByteArray(), headers = mapOf("Content-Type" to "image/jpeg"))
        }
        try {
            val page = ThreadPage("1", null, null, null, listOf(Post("1", author = null, subject = null,
                timestamp = "", messageHtml = "fu1234567.jpg", imageUrl = "https://may.2chan.net/b/src/1.jpg",
                thumbnailUrl = "https://may.2chan.net/b/thumb/1s.jpg")))
            val options = FtutterHtmlOptions(thumbnails = true, files = false, apu = true, zip = true)
            var paths = emptySet<String>()
            val saved = ThreadSaveService(client.http, fs).saveThread("1", "b", "may/b", "https://may.2chan.net/b/",
                "Test", null, ftutterHtmlPosts(page, options), baseDirectory = "manual", writeMetadata = true,
                rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
                additionalMediaUrls = page.posts.flatMap { ftutterApuImages(it.messageHtml) },
                onMediaPathsSaved = { paths = it }).getOrThrow()
            assertEquals(1, saved.postCount)
            assertFalse("/b/src/1.jpg" in requested)
            assertTrue("/b/thumb/1s.jpg" in requested)
            assertTrue("/up2/src/fu1234567.jpg" in requested)
            val id = requireNotNull(saved.storageId)
            val base = SaveLocation.Path("manual")
            val zipPath = ftutterZipSavedThread(fs, base, id, paths)
            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(fs.readBytes(base, zipPath).getOrThrow())).use { zip ->
                while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes(); zip.closeEntry() }
            }
            assertTrue("metadata.json" in entries); assertTrue("1.htm" in entries)
            assertTrue(entries.keys.any { it.endsWith("1s.jpg") })
            assertTrue(entries.keys.any { it.endsWith("fu1234567.jpg") })
            assertFalse(entries.keys.any { it.endsWith("src/1.jpg") })
            assertFalse(entries.getValue("1.htm").decodeToString().contains("https://dec.2chan.net/up2/src/fu1234567.jpg"))
        } finally { client.close() }
    }
    @Test fun aFailedZipWriteRemovesThePartialArchiveAndKeepsTheSavedThread() = runBlocking {
        val fs = InMemoryFileSystem()
        val base = SaveLocation.Path("manual")
        val metadata = SavedThreadMetadata(threadId = "1", boardId = "b", boardName = "b",
            boardUrl = "https://may.2chan.net/b/", title = "Test", savedAt = 0,
            expiresAtLabel = null, posts = emptyList(), totalSize = 0)
        fs.writeString(base, "one/metadata.json", Json.encodeToString(metadata)).getOrThrow()
        val failing = object : FileSystem by fs {
            override suspend fun writeByteStreamReplacing(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<String> =
                writeByteStreamReplacingImpl(base, relativePath, block)
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<Unit> {
                fs.writeString(base, relativePath, "partial").getOrThrow()
                return Result.failure(IllegalStateException("simulated write failure"))
            }
        }
        assertFailsWith<IllegalStateException> { ftutterZipSavedThread(failing, base, "one", emptySet()) }
        assertFalse(fs.exists(base, "one.zip"))
        assertTrue(fs.exists(base, "one/metadata.json"))
    }

    /** A ZIP made again that fails keeps the earlier ZIP of the thread as it was (it was written over, then removed). */
    @Test fun aFailedZipKeepsTheEarlierZip() = runBlocking {
        val fs = InMemoryFileSystem()
        val base = SaveLocation.Path("manual")
        val metadata = SavedThreadMetadata(threadId = "1", boardId = "b", boardName = "b",
            boardUrl = "https://may.2chan.net/b/", title = "Test", savedAt = 0,
            expiresAtLabel = null, posts = emptyList(), totalSize = 0)
        fs.writeString(base, "one/metadata.json", Json.encodeToString(metadata)).getOrThrow()
        val earlier = fs.readBytes(base, ftutterZipSavedThread(fs, base, "one", emptySet())).getOrThrow()
        val failing = object : FileSystem by fs {
            override suspend fun writeByteStreamReplacing(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<String> =
                writeByteStreamReplacingImpl(base, relativePath, block)
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<Unit> {
                fs.writeString(base, relativePath, "partial").getOrThrow()
                return Result.failure(IllegalStateException("simulated write failure"))
            }
        }
        assertFailsWith<IllegalStateException> { ftutterZipSavedThread(failing, base, "one", emptySet()) }
        assertContentEquals(earlier, fs.readBytes(base, "one.zip").getOrThrow())
        assertEquals(listOf("one", "one.zip"), fs.listFiles(base, "").sorted())
    }

    // Audit 25: each media file went through a whole-file read before it was copied into the ZIP in pieces.
    @Test fun mediaFilesAreStreamedIntoTheZipWithoutAWholeFileRead() = runBlocking {
        val fs = InMemoryFileSystem()
        val base = SaveLocation.Path("manual")
        val metadata = SavedThreadMetadata(threadId = "1", boardId = "b", boardName = "b",
            boardUrl = "https://may.2chan.net/b/", title = "Test", savedAt = 0,
            expiresAtLabel = null, posts = emptyList(), totalSize = 0)
        fs.writeString(base, "one/metadata.json", Json.encodeToString(metadata)).getOrThrow()
        val video = ByteArray(200_000) { (it % 251).toByte() }
        fs.writeBytes(base, "one/videos/1.mp4", video).getOrThrow()
        val streamingOnly = object : FileSystem by fs {
            override suspend fun readBytes(base: SaveLocation, relativePath: String): Result<ByteArray> =
                if (relativePath.endsWith(".mp4")) Result.failure(AssertionError("whole-file read of $relativePath"))
                else fs.readBytes(base, relativePath)
        }

        val zipPath = ftutterZipSavedThread(streamingOnly, base, "one", setOf("videos/1.mp4"))

        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(fs.readBytes(base, zipPath).getOrThrow())).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes(); zip.closeEntry() }
        }
        assertContentEquals(video, entries["videos/1.mp4"])
        assertTrue("metadata.json" in entries)
    }

}
