package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.service.*
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.writeByteStreamReplacing
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.*

class FtutterHtmlSaveIntegrationTest {
    private val everything = FtutterHtmlOptions(thumbnails = true, files = true, apu = true, zip = true)
    private val noFiles = ThreadSaveFiles(emptySet(), ThreadSaveHtmlOutcome.NotAsked)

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
            var files = ThreadSaveFiles(emptySet(), ThreadSaveHtmlOutcome.NotAsked)
            val saved = ThreadSaveService(client.http, fs).saveThread("1", "b", "may/b", "https://may.2chan.net/b/",
                "Test", null, ftutterHtmlPosts(page, options), isTruncated = false, baseDirectory = "manual", writeMetadata = true,
                rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
                additionalMediaUrls = page.posts.flatMap { ftutterApuImages(it.messageHtml) },
                limits = ftutterHtmlLimits(options), onFilesSaved = { files = it }).getOrThrow()
            assertEquals(1, saved.postCount)
            assertFalse("/b/src/1.jpg" in requested)
            assertTrue("/b/thumb/1s.jpg" in requested)
            assertTrue("/up2/src/fu1234567.jpg" in requested)
            val id = requireNotNull(saved.storageId)
            val base = SaveLocation.Path("manual")
            val zipPath = ftutterZipSavedThread(fs, base, id, options, files, whenWritten = {})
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
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<Unit> {
                fs.writeString(base, relativePath, "partial").getOrThrow()
                return Result.failure(IllegalStateException("simulated write failure"))
            }
        }
        assertFailsWith<IllegalStateException> { ftutterZipSavedThread(failing, base, "one", everything, noFiles, whenWritten = {}) }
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
        val earlier = fs.readBytes(base, ftutterZipSavedThread(fs, base, "one", everything, noFiles, whenWritten = {})).getOrThrow()
        val failing = object : FileSystem by fs {
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<Unit> {
                fs.writeString(base, relativePath, "partial").getOrThrow()
                return Result.failure(IllegalStateException("simulated write failure"))
            }
        }
        assertFailsWith<IllegalStateException> { ftutterZipSavedThread(failing, base, "one", everything, noFiles, whenWritten = {}) }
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
        // A whole-file read of the video without a limit is refused for all production code (BoundedReadArchitectureTest).
        val zipPath = ftutterZipSavedThread(fs, base, "one", everything, ThreadSaveFiles(setOf("videos/1.mp4"), ThreadSaveHtmlOutcome.NotAsked), whenWritten = {})

        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(fs.readBytes(base, zipPath).getOrThrow())).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes(); zip.closeEntry() }
        }
        assertContentEquals(video, entries["videos/1.mp4"])
        assertTrue("metadata.json" in entries)
    }


    /** A ZIP that took its name before the cancel is said as saved; one that did not, as stopped. */
    @Test fun aCancelAfterTheZipTookItsNameSaysTheZip() {
        assertTrue("ZIP: t.zip" in ftutterHtmlSaveResultMessage("保存しました", "t.zip", null, cancelled = true))
        assertTrue("中止" in ftutterHtmlSaveResultMessage("保存しました", null, null, cancelled = true))
    }

    private fun post(attachments: Int) = Post("1", author = null, subject = null, timestamp = "", messageHtml = "",
        imageUrl = "https://may.2chan.net/b/src/1.jpg", thumbnailUrl = "https://may.2chan.net/b/thumb/1s.jpg",
        attachments = (1..attachments).map { PostAttachment("https://may.2chan.net/b/src/$it.jpg", "https://may.2chan.net/b/thumb/${it}s.jpg") })

    private class Zipped(val requested: Set<String>, val entries: Map<String, ByteArray>, val metadata: SavedThreadMetadata, val said: String)

    /** One "HTML保存" with its ZIP as the dialog runs it, in the folder [fs] keeps; [gone] is a thread that fell. */
    private suspend fun saveAndZip(fs: FileSystem, page: ThreadPage, options: FtutterHtmlOptions, gone: Boolean = false, html: String = "page",
        onZipping: () -> Unit = {}): Zipped {
        val requested = java.util.Collections.synchronizedSet(linkedSetOf<String>())
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.encodedPath.endsWith(".htm")) {
                if (gone) respond("gone".encodeToByteArray(), status = 404)
                else respond("<html><body>$html</body></html>", headers = mapOf("Content-Type" to "text/html; charset=UTF-8"))
            } else {
                requested += request.encodedPath.removePrefix("/b/")
                respond(request.encodedPath.encodeToByteArray(), headers = mapOf("Content-Type" to "image/jpeg"))
            }
        }
        val location = SaveLocation.Path("manual")
        var said = ""
        var zipPath: String? = null
        client.use {
            val _ = ftutterSaveThreadAndZip(ThreadSaveService(client.http, fs), fs, page, "b", "may/b", "https://may.2chan.net/b/", "Test",
                options, location, onSaved = { said = it }, onZipping = onZipping, onZipWritten = { zipPath = it })
        }
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(fs.readBytes(location, assertNotNull(zipPath)).getOrThrow())).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes(); zip.closeEntry() }
        }
        val metadata = Json { ignoreUnknownKeys = true }.decodeFromString<SavedThreadMetadata>(entries.getValue("metadata.json").decodeToString())
        return Zipped(requested.toSet(), entries, metadata, said)
    }

    private fun Zipped.named(): Set<String> = metadata.posts.flatMap { post ->
        listOf(post.localImagePath, post.localVideoPath, post.localThumbnailPath) + post.extraAttachments.flatMap { listOf(it.localPath, it.localThumbnailPath) }
    }.filterNotNull().toSet()

    /** 1 to 3 files on a post, with every choice of 画像ファイル and サムネイル: exactly what was chosen is fetched and zipped. */
    @Test fun everyFileOfAPostFollowsTheChoiceWhateverItsPlace() = runBlocking {
        for (count in 1..3) for (files in listOf(true, false)) for (thumbnails in listOf(true, false)) {
            val case = "$count files, 画像=$files, サムネイル=$thumbnails"
            val options = FtutterHtmlOptions(thumbnails = thumbnails, files = files, apu = false, zip = true)
            val made = saveAndZip(InMemoryFileSystem(), ThreadPage("1", null, null, null, listOf(post(count))), options)
            val wanted = (1..count).flatMap { listOfNotNull("src/$it.jpg".takeIf { files }, "thumb/${it}s.jpg".takeIf { thumbnails }) }.toSet()
            assertEquals(wanted, made.requested, case)
            assertEquals(wanted.map { it.substringAfterLast('/') }.toSet(),
                (made.entries.keys - setOf("metadata.json", "1.htm")).map { it.substringAfterLast('/') }.toSet(), case)
            assertTrue(made.entries.keys.containsAll(made.named()), "$case: the record names ${made.named()} and the ZIP holds ${made.entries.keys}")
            assertEquals(wanted.size, made.named().size, "$case: ${made.named()}")
        }
    }

    /** The folder keeps the originals of an earlier save; a ZIP of thumbnails alone neither holds nor names them. */
    @Test fun theRecordInTheZipNamesOnlyWhatTheZipHoldsAfterAnEarlierFullerSave() = runBlocking {
        val fs = InMemoryFileSystem()
        val page = ThreadPage("1", null, null, null, listOf(post(2)))
        saveAndZip(fs, page, FtutterHtmlOptions(thumbnails = true, files = true, apu = false, zip = true))
        val zipsBefore = fs.listFiles(SaveLocation.Path("manual"), "").filter { it.endsWith(".zip") }.associateWith { fs.readBytes(SaveLocation.Path("manual"), it).getOrThrow().toList() }
        val small = saveAndZip(fs, page, FtutterHtmlOptions(thumbnails = true, files = false, apu = false, zip = true))
        assertTrue(small.entries.keys.none { "src/" in it || it.endsWith("/1.jpg") || it.endsWith("/2.jpg") }, "${small.entries.keys}")
        assertTrue(small.entries.keys.containsAll(small.named()), "${small.named()} in ${small.entries.keys}")
        zipsBefore.forEach { (name, bytes) -> assertEquals(bytes, fs.readBytes(SaveLocation.Path("manual"), name).getOrThrow().toList(), "the fuller ZIP is kept") }
    }

    /** A fallen thread has no page to fetch: it is said, and a page an earlier save left goes in as the older one it is. */
    @Test fun aFallenThreadSaysThatItsHtmlIsMissingOrOlder() = runBlocking {
        val options = FtutterHtmlOptions(thumbnails = true, files = false, apu = false, zip = true)
        val page = ThreadPage("1", null, null, null, listOf(post(1)))
        val without = saveAndZip(InMemoryFileSystem(), page, options, gone = true)
        assertTrue("元のHTMLは保存できませんでした" in without.said, without.said)
        assertNull(without.metadata.rawHtmlPath)
        assertTrue(without.entries.keys.none { it.endsWith(".htm") }, "${without.entries.keys}")

        val fs = InMemoryFileSystem()
        val whole = saveAndZip(fs, page, options, html = "first")
        assertFalse("HTMLは" in whole.said, whole.said)
        val older = saveAndZip(fs, page, options, gone = true)
        assertTrue("HTMLは前に保存した時のものです" in older.said, older.said)
        assertEquals("1-earlier.htm", older.metadata.rawHtmlPath)
        assertTrue("first" in older.entries.getValue("1-earlier.htm").decodeToString())
        assertFalse("1.htm" in older.entries)
    }

    /** A picture that reads short (a cut read answers as its end) stops the ZIP; so does one whose size cannot be asked. */
    @Test fun aFileThatReadsShortOrHasNoSizeStopsTheZip() = runBlocking {
        val fs = InMemoryFileSystem()
        val base = SaveLocation.Path("manual")
        val page = ThreadPage("1", null, null, null, listOf(post(1)))
        saveAndZip(fs, page, FtutterHtmlOptions(thumbnails = true, files = true, apu = false, zip = true))
        val folder = fs.listFiles(base, "").single { it.endsWith(".zip") }.removeSuffix(".zip")
        val whole = fs.readBytes(base, "$folder.zip").getOrThrow()
        val short = object : FileSystem by fs {
            override suspend fun <T> readByteStream(base: SaveLocation, relativePath: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
                if (!relativePath.endsWith(".jpg")) fs.readByteStream(base, relativePath, block) else fs.readByteStream(base, relativePath) { source ->
                    block(object : com.valoser.futacha.shared.util.FileReadSource {
                        var left = 3
                        override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                            if (left == 0) -1 else source.read(bytes, offset, minOf(length, left)).also { left -= it }
                    })
                }
        }
        val sizeless = object : FileSystem by fs {
            override suspend fun getFileSize(base: SaveLocation, relativePath: String): Long =
                if (relativePath.endsWith(".jpg")) throw java.io.IOException("no answer") else fs.getFileSize(base, relativePath)
        }
        val names = fs.listFiles(base, folder).filter { it != "metadata.json" }
        assertTrue(names.isNotEmpty())
        val paths = Json { ignoreUnknownKeys = true }.decodeFromString<SavedThreadMetadata>(fs.readBytes(base, "$folder/metadata.json").getOrThrow().decodeToString())
            .posts.mapNotNull { it.localImagePath }.toSet()
        for (bad in listOf(short, sizeless)) {
            assertFails { ftutterZipSavedThread(bad, base, folder, everything, ThreadSaveFiles(paths, ThreadSaveHtmlOutcome.NotAsked), whenWritten = {}) }
            assertContentEquals(whole, fs.readBytes(base, "$folder.zip").getOrThrow())
        }
    }

    /** A deletion of the thread asked while its ZIP is made waits for the ZIP: the lock is held from the save to its end. */
    @Test fun aDeletionWaitsUntilTheZipIsWhole() = runBlocking {
        val backing = InMemoryFileSystem()
        val location = SaveLocation.Path("manual")
        val page = ThreadPage("1", null, null, null, listOf(post(1)))
        val freeDuring = mutableListOf<Boolean>()
        val id = requireNotNull(com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions(backing, "b", "1", location).storageIdOverride)
        val key = com.valoser.futacha.shared.repository.buildThreadStorageLockKey(id, "", location)
        suspend fun folderIsFree() = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
            com.valoser.futacha.shared.repository.ThreadStorageLockRegistry.withFolderOfASave(key, 1) { true } ?: false
        }.await()
        val fs = object : FileSystem by backing {
            // Another user of the folder (a deletion) asks for it at each read the ZIP makes.
            override suspend fun <T> readByteStream(base: SaveLocation, relativePath: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> {
                freeDuring += folderIsFree()
                return backing.readByteStream(base, relativePath, block)
            }
        }
        // And between the end of the save and the start of its ZIP, where the folder was free for a moment.
        var freeBetween: Boolean? = null
        saveAndZip(fs, page, everything, onZipping = { freeBetween = runBlocking { folderIsFree() } })
        assertEquals(false, freeBetween, "the folder was free between the save and its ZIP")
        assertTrue(freeDuring.isNotEmpty(), "the ZIP read nothing")
        assertTrue(freeDuring.none { it }, "the folder was free while it was used: $freeDuring")
        assertEquals(true, com.valoser.futacha.shared.repository.ThreadStorageLockRegistry.withFolderOfASave(key, 1_000) { true })
    }
}
