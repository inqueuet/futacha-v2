package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** v1 review R-1d: a ZIP save cut off part way is finished by the next save without downloading the done media again. */
class ImageZipResumeTest {
    private val urls = (0 until 6).map { "https://may.2chan.net/b/src/m$it.jpg" }

    private fun zipEntries(bytes: ByteArray): List<Pair<String, String>> {
        val entries = mutableListOf<Pair<String, String>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries += entry.name to zip.readBytes().decodeToString()
            }
        }
        return entries
    }

    private fun serving(requests: MutableList<String>, block: (String) -> Unit = {}) = FakeHttp(HttpStack.OkHttp) { request ->
        val name = request.encodedPath.substringAfterLast('/')
        requests += name
        block(name)
        if (name == "m1.jpg" && "fail-m1" in requests) respondError(404)
        else respond(name.encodeToByteArray(), status = 200, headers = mapOf("Content-Length" to name.length.toString()))
    }

    /** Starts a save that stops at m3 (the network hangs there) and is cancelled once m0..m2 are kept. */
    private fun cutOff(fileSystem: InMemoryFileSystem, threadId: String, failM1: Boolean = false): List<String> = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        if (failM1) requests += "fail-m1"
        val release = CountDownLatch(1)
        val client = serving(requests) { name -> if (name == "m3.jpg") release.await(10, TimeUnit.SECONDS) }
        val service = ImageZipSaveService(client.http, fileSystem)
        val job = launch(Dispatchers.IO) {
            service.save(mediaUrls = urls, boardId = "b", threadId = threadId, baseDirectory = "manual", whenWritten = {})
        }
        val manifest = "$ZIP_RESUME_DIRECTORY/b_${threadId}_media/manifest.json"
        val expected = if (failM1) 2 else 3
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline &&
            (fileSystem.readString(manifest).getOrNull()?.split("\"url\"")?.size ?: 0) - 1 < expected) Thread.sleep(20)
        job.cancelAndJoin()
        release.countDown()
        client.close()
        requests.filter { it.endsWith(".jpg") }
    }

    @Test fun aCutOffSaveIsFinishedWithoutDownloadingTheDoneMediaAgain() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        cutOff(fileSystem, "10")

        val requests = Collections.synchronizedList(mutableListOf<String>())
        val client = serving(requests)
        val saved = ImageZipSaveService(client.http, fileSystem).save(mediaUrls = urls, boardId = "b", threadId = "10", baseDirectory = "manual", whenWritten = {}).getOrThrow()
        client.close()

        assertEquals(6, saved.savedItems)
        assertTrue(requests.none { it in setOf("m0.jpg", "m1.jpg", "m2.jpg") }, "downloaded again: $requests")
        // The same archive as a save from the start.
        val fresh = InMemoryFileSystem()
        val freshClient = serving(mutableListOf())
        val reference = ImageZipSaveService(freshClient.http, fresh).save(mediaUrls = urls, boardId = "b", threadId = "10", baseDirectory = "manual", whenWritten = {}).getOrThrow()
        freshClient.close()
        assertEquals(zipEntries(fresh.readBytes("manual/${reference.fileName}").getOrThrow()),
            zipEntries(fileSystem.readBytes("manual/${saved.fileName}").getOrThrow()))
        // Nothing is kept once the archive is written.
        assertTrue(fileSystem.listFiles(ZIP_RESUME_DIRECTORY).none { it.trimEnd('/').endsWith("b_10_media") })
    }

    // Phase 11 audit: a kept file was trusted by its length alone. After a crash with unsynced data the length can
    // be right and the bytes wrong, and they went into the archive with a valid checksum of their own.
    @Test fun aKeptFileWhoseBytesChangedIsNotPutInTheArchiveAndIsDownloadedAgain() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        cutOff(fileSystem, "crc")
        val folder = "$ZIP_RESUME_DIRECTORY/b_crc_media"
        val kept = fileSystem.listFiles(folder).map { it.trim().trimEnd('/').substringAfterLast('/') }
            .single { it.startsWith("i1-") }
        // Same length ("m1.jpg" is six bytes), other bytes.
        fileSystem.writeString("$folder/$kept", "XXXXXX").getOrThrow()

        val requests = Collections.synchronizedList(mutableListOf<String>())
        val client = serving(requests)
        val service = ImageZipSaveService(client.http, fileSystem)
        val first = service.save(mediaUrls = urls, boardId = "b", threadId = "crc", baseDirectory = "manual", whenWritten = {})
        assertTrue(first.isFailure, "the changed file must not be archived")
        assertTrue(!fileSystem.exists("$folder/$kept"))

        val second = service.save(mediaUrls = urls, boardId = "b", threadId = "crc", baseDirectory = "manual", whenWritten = {}).getOrThrow()
        client.close()
        assertEquals(urls.size, second.savedItems)
        assertEquals(urls.map { it.substringAfterLast('/') to it.substringAfterLast('/') },
            zipEntries(fileSystem.readBytes("manual/${second.fileName}").getOrThrow()))
        // Only the changed one was downloaded again (m3 was never kept: the first save hung there).
        assertEquals(1, requests.count { it == "m1.jpg" })
        assertTrue("m0.jpg" !in requests && "m2.jpg" !in requests, "$requests")
    }

    // Phase 11 audit: a manifest that could not be written made a finished download count as failed.
    @Test fun aManifestThatCannotBeWrittenDoesNotLoseTheDownload() = runBlocking {
        val memory = InMemoryFileSystem()
        val fileSystem = object : com.valoser.futacha.shared.util.FileSystem by memory {
            var manifestWrites = 0
            override suspend fun writeString(path: String, content: String): Result<Unit> {
                // The first write is open()'s; every later one (a recorded item) fails as a full disk would.
                if (path.endsWith("/manifest.json") && manifestWrites++ > 0) return Result.failure(java.io.IOException("ENOSPC"))
                return memory.writeString(path, content)
            }
        }
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val client = serving(requests)
        val result = ImageZipSaveService(client.http, fileSystem)
            .save(mediaUrls = urls, boardId = "b", threadId = "full", baseDirectory = "manual", whenWritten = {}).getOrThrow()
        client.close()
        assertEquals(urls.size, result.savedItems)
        assertEquals(0, result.failedItems)
    }

    @Test fun manyItemsAreWrittenToTheManifestInGroupsAndTheRestWhenTheSaveEnds() = runBlocking {
        val memory = InMemoryFileSystem()
        var manifestWrites = 0
        val fileSystem = object : com.valoser.futacha.shared.util.FileSystem by memory {
            override suspend fun writeString(path: String, content: String): Result<Unit> {
                if (path.endsWith("/manifest.json")) manifestWrites++
                return memory.writeString(path, content)
            }
        }
        val session = ZipResumeSession.open(fileSystem, "many", "h") { false }
        repeat(400) { index ->
            session.record(ZipResumeItem("https://example.com/$index.jpg", "$index.jpg", 1, "$ZIP_RESUME_DIRECTORY/many/i$index-1.media", 0))
        }
        // Not one write per item any more (1 + 400 before).
        assertTrue(manifestWrites < 120, "manifest written $manifestWrites times")
        session.flush()
        val manifest = memory.readString("$ZIP_RESUME_DIRECTORY/many/manifest.json").getOrThrow()
        assertEquals(400, manifest.split("\"url\"").size - 1)
    }

    @Test fun aChangedListStartsOver() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        cutOff(fileSystem, "11")
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val client = serving(requests)
        val saved = ImageZipSaveService(client.http, fileSystem).save(mediaUrls = urls.dropLast(1), boardId = "b", threadId = "11", baseDirectory = "manual", whenWritten = {}).getOrThrow()
        client.close()
        assertEquals(5, saved.savedItems)
        assertEquals((0 until 5).map { "m$it.jpg" }.toSet(), requests.toSet())
    }

    @Test fun aMediaThatFailedIsTriedAgainOnTheNextSave() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        cutOff(fileSystem, "12", failM1 = true)
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val client = serving(requests)
        val saved = ImageZipSaveService(client.http, fileSystem).save(mediaUrls = urls, boardId = "b", threadId = "12", baseDirectory = "manual", whenWritten = {}).getOrThrow()
        client.close()
        assertEquals(6, saved.savedItems)
        assertTrue("m1.jpg" in requests)
        assertTrue("m0.jpg" !in requests && "m2.jpg" !in requests, "$requests")
    }

    @Test fun anUnreadableManifestOrLowStorageKeepsNothing() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val hash = zipResumeListHash(urls, false)
        fileSystem.createDirectory("$ZIP_RESUME_DIRECTORY/k").getOrThrow()
        fileSystem.writeString("$ZIP_RESUME_DIRECTORY/k/manifest.json", "{not json").getOrThrow()
        fileSystem.writeString("$ZIP_RESUME_DIRECTORY/k/i0-1.media", "m0.jpg").getOrThrow()
        val session = ZipResumeSession.open(fileSystem, "k", hash) { false }
        assertNull(session.finished(urls[0]))
        // The stray file went with it.
        assertTrue(fileSystem.listFiles("$ZIP_RESUME_DIRECTORY/k").none { it.endsWith(".media") })
        assertNull(ZipResumeSession.open(fileSystem, "k", hash) { true }.keptPath(0))
    }

    // Phase 11 audit B2: a save killed before its first manifest left up to four partial files (512 MB each) that
    // the sweep never removed, because it only looked at folders whose manifest reads.
    @Test fun aFolderWithoutAManifestThatReadsIsRemoved() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        fileSystem.writeString("$ZIP_RESUME_DIRECTORY/killed/i0-1.media", "partial").getOrThrow()
        fileSystem.writeString("$ZIP_RESUME_DIRECTORY/torn/manifest.json", "{\"version\":1,\"listHa").getOrThrow()
        fileSystem.writeString("$ZIP_RESUME_DIRECTORY/torn/i0-1.media", "m0.jpg").getOrThrow()
        val live = ZipResumeSession.open(fileSystem, "live", "h") { false }
        live.record(ZipResumeItem(urls[0], "m0.jpg", 6, "$ZIP_RESUME_DIRECTORY/live/i0-1.media"))

        sweepStaleZipResumeFolders(fileSystem)

        assertTrue(!fileSystem.exists("$ZIP_RESUME_DIRECTORY/killed/i0-1.media"))
        assertTrue(!fileSystem.exists("$ZIP_RESUME_DIRECTORY/torn/i0-1.media"))
        assertTrue(fileSystem.exists("$ZIP_RESUME_DIRECTORY/live/manifest.json"))
    }

    // A new folder has its manifest before the first download ends, so a sweep from another save does not take it
    // for a killed one; and a folder whose save is running is not touched, however old its manifest says it is.
    @Test fun aFolderASaveIsWorkingInIsLeftAlone() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        ZipResumeSession.open(fileSystem, "fresh", "h") { false }
        assertTrue(fileSystem.exists("$ZIP_RESUME_DIRECTORY/fresh/manifest.json"))

        val session = ZipResumeSession.open(fileSystem, "busy", "h") { false }
        session.record(ZipResumeItem(urls[0], "m0.jpg", 6, "$ZIP_RESUME_DIRECTORY/busy/i0-1.media"))
        ZipResumeLocks.withLock("busy") {
            kotlinx.coroutines.withTimeout(2_000) {
                sweepStaleZipResumeFolders(fileSystem, nowMillis = System.currentTimeMillis() + 30L * 24 * 3600 * 1000)
            }
            assertTrue(fileSystem.exists("$ZIP_RESUME_DIRECTORY/busy/manifest.json"))
        }
        // Resumed after a week or more, the folder counts as used now.
        ZipResumeSession.open(fileSystem, "busy", "h") { false }
        sweepStaleZipResumeFolders(fileSystem, nowMillis = System.currentTimeMillis() + 6L * 24 * 3600 * 1000)
        assertTrue(fileSystem.exists("$ZIP_RESUME_DIRECTORY/busy/manifest.json"))
    }

    @Test fun keptMediaOlderThanAWeekAreRemoved() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val session = ZipResumeSession.open(fileSystem, "old", "h") { false }
        session.record(ZipResumeItem(urls[0], "m0.jpg", 6, "$ZIP_RESUME_DIRECTORY/old/i0-1.media"))
        sweepStaleZipResumeFolders(fileSystem, nowMillis = System.currentTimeMillis() + 6L * 24 * 3600 * 1000)
        assertTrue(fileSystem.exists("$ZIP_RESUME_DIRECTORY/old/manifest.json"))
        sweepStaleZipResumeFolders(fileSystem, nowMillis = System.currentTimeMillis() + 8L * 24 * 3600 * 1000)
        assertTrue(!fileSystem.exists("$ZIP_RESUME_DIRECTORY/old/manifest.json"))
    }
}
