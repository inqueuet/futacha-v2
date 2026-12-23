package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.RenameOutcome
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.writeByteStreamReplacing
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ImageZipSaveServiceTest {
    @Test
    fun streamsDistinctImagesIntoAValidStoredZipShape() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    val payload = when (request.encodedPath.substringAfterLast('/')) {
                        "a.jpg" -> "abc".encodeToByteArray()
                        else -> "xyz".encodeToByteArray()
                    }
                    respond(
                        payload,
                        status = 200,
                        headers = mapOf("Content-Length" to payload.size.toString())
                    )
        }
        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf(
                "https://may.2chan.net/b/src/a.jpg",
                "https://may.2chan.net/b/src/b.png",
                "https://may.2chan.net/b/src/c.mp4",
                "https://may.2chan.net/b/src/a.jpg"
            ),
            boardId = "may/b",
            threadId = "123",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertEquals(3, saved.savedItems)
        assertEquals(0, saved.failedItems)
        assertTrue(saved.fileName.endsWith("_media.zip"))
        val bytes = fileSystem.readBytes("manual/${saved.fileName}").getOrThrow()
        assertEquals(0x50, bytes[0].toInt() and 0xff)
        assertEquals(0x4b, bytes[1].toInt() and 0xff)
        assertTrue(bytes.decodeToString().contains("a.jpg"))
        assertTrue(bytes.decodeToString().contains("b.png"))
        assertTrue(bytes.decodeToString().contains("c.mp4"))
        assertEquals(0x50, bytes[bytes.size - 22].toInt() and 0xff)
        assertEquals(0x4b, bytes[bytes.size - 21].toInt() and 0xff)
        assertEquals(bytes.size.toLong(), saved.byteSize)
        client.close()
    }

    @Test
    fun reportsFailedMediaUrlsAndEmitsPerItemProgress() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val failedUrl = "https://may.2chan.net/b/src/missing.webm"
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    if (request.url == failedUrl) {
                        respond(ByteArray(0), status = 404)
                    } else {
                        val payload = "mp4".encodeToByteArray()
                        respond(
                            payload,
                            status = 200,
                            headers = mapOf("Content-Length" to payload.size.toString())
                        )
                    }
        }
        // R-1a: items download in parallel, so the callback runs on several threads at once.
        val progress = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Long>>())

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/ok.mp4", failedUrl),
            boardId = "b",
            threadId = "456",
            baseDirectory = "manual",
            fileNameSuffix = "retry1",
            onProgress = { current, total, _, itemBytes, _ ->
                assertEquals(2, total)
                progress += current to itemBytes
            }, whenWritten = {}
        ).getOrThrow()

        assertEquals(1, saved.savedItems)
        assertEquals(1, saved.failedItems)
        assertEquals(listOf(failedUrl), saved.failedUrls)
        assertEquals("b_456_retry1_media.zip", saved.fileName)
        assertTrue(progress.any { it.first == 1 })
        assertTrue(progress.any { it.second == 3L })
        client.close()
    }

    /**
     * R-1a: the downloads overlap, so a failure can finish while another item is mid-read. Here the failed item
     * finishes after the good one has read its bytes but before it is counted. Its completion must still reach the
     * progress callback (the count goes 0, 1, 2 and never skips the failure).
     */
    @Test
    fun aFailureThatFinishesMidReadOfAnotherItemIsStillCounted() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val failedUrl = "https://may.2chan.net/b/src/missing.webm"
        val goodHasRead = java.util.concurrent.CountDownLatch(1)
        val failureAnswered = java.util.concurrent.CountDownLatch(1)
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.url == failedUrl) {
                goodHasRead.await(5, java.util.concurrent.TimeUnit.SECONDS)
                failureAnswered.countDown()
                respond(ByteArray(0), status = 404)
            } else {
                val payload = "mp4".encodeToByteArray()
                respond(payload, status = 200, headers = mapOf("Content-Length" to payload.size.toString()))
            }
        }
        val progress = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Long>>())

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/ok.mp4", failedUrl),
            boardId = "b",
            threadId = "457",
            baseDirectory = "manual",
            onProgress = { current, _, _, itemBytes, _ ->
                progress += current to itemBytes
                if (current == 0 && itemBytes == 3L) {
                    goodHasRead.countDown()
                    failureAnswered.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    Thread.sleep(200)
                }
            }, whenWritten = {}
        ).getOrThrow()

        assertEquals(1, saved.failedItems)
        val counts = progress.toList().map { it.first }.distinct().sorted()
        assertEquals(listOf(0, 1, 2), counts, "progress: ${progress.toList()}")
        client.close()
    }

    @Test
    fun cancellationRemovesThePartialArchive() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = ByteArray(1024) { it.toByte() }
        val client = FakeHttp(HttpStack.OkHttp) {
                    respond(
                        payload,
                        status = 200,
                        headers = mapOf("Content-Length" to payload.size.toString())
                    )
        }
        val service = ImageZipSaveService(client.http, fileSystem)

        kotlin.test.assertFailsWith<CancellationException> {
            service.save(
                mediaUrls = listOf("https://may.2chan.net/b/src/cancel.mp4"),
                boardId = "b",
                threadId = "789",
                baseDirectory = "manual",
                onProgress = { _, _, _, itemBytes, _ ->
                    if (itemBytes > 0L) throw CancellationException("test cancellation")
                }, whenWritten = {}
            )
        }

        assertFalse(fileSystem.exists("manual/b_789_media.zip"))
        client.close()
    }

    @Test
    fun existingArchiveSurvivesWhenEveryDownloadFails() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        fileSystem.writeBytes("manual/b_1_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient(status = 500)

        val result = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/gone.jpg"),
            boardId = "b",
            threadId = "1",
            baseDirectory = "manual", whenWritten = {}
        )

        assertTrue(result.isFailure)
        assertContentEquals(OLD_ARCHIVE, fileSystem.readBytes("manual/b_1_media.zip").getOrThrow())
        assertEquals(listOf("b_1_media.zip"), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun existingArchiveSurvivesCancellationAndNoPartialFileRemains() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        fileSystem.writeBytes("manual/b_2_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        assertFailsWith<CancellationException> {
            ImageZipSaveService(client.http, fileSystem).save(
                mediaUrls = listOf("https://may.2chan.net/b/src/cancel.mp4"),
                boardId = "b",
                threadId = "2",
                baseDirectory = "manual",
                onProgress = { _, _, _, itemBytes, _ ->
                    if (itemBytes > 0L) throw CancellationException("test cancellation")
                }, whenWritten = {}
            )
        }

        assertContentEquals(OLD_ARCHIVE, fileSystem.readBytes("manual/b_2_media.zip").getOrThrow())
        assertEquals(listOf("b_2_media.zip"), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun successfulResaveReplacesTheArchive() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        fileSystem.writeBytes("manual/b_3_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/old.jpg", "https://may.2chan.net/b/src/new.jpg"),
            boardId = "b",
            threadId = "3",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertEquals("b_3_media.zip", saved.fileName)
        val bytes = fileSystem.readBytes("manual/b_3_media.zip").getOrThrow()
        assertEquals(0x50, bytes[0].toInt() and 0xff)
        assertTrue(!bytes.contentEquals(OLD_ARCHIVE))
        assertTrue(bytes.decodeToString().contains("new.jpg"))
        assertEquals(listOf("b_3_media.zip"), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun failedAtomicReplaceKeepsTheOldArchiveAndRemovesTheTemporaryFile() = runBlocking {
        val fileSystem = ReplaceTestFileSystem(atomic = true, failAtomicReplace = true)
        fileSystem.writeBytes("manual/b_4_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        val result = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/old.jpg", "https://may.2chan.net/b/src/new.jpg"),
            boardId = "b",
            threadId = "4",
            baseDirectory = "manual", whenWritten = {}
        )

        assertTrue(result.isFailure)
        assertContentEquals(OLD_ARCHIVE, fileSystem.readBytes("manual/b_4_media.zip").getOrThrow())
        assertEquals(listOf("b_4_media.zip"), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun nonAtomicLocationKeepsTheOldArchiveWhenTheNewOneFails() = runBlocking {
        val fileSystem = ReplaceTestFileSystem(atomic = false)
        fileSystem.writeBytes("manual/b_5_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        assertFailsWith<CancellationException> {
            ImageZipSaveService(client.http, fileSystem).save(
                mediaUrls = listOf("https://may.2chan.net/b/src/cancel.mp4"),
                boardId = "b",
                threadId = "5",
                baseDirectory = "manual",
                onProgress = { _, _, _, itemBytes, _ ->
                    if (itemBytes > 0L) throw CancellationException("test cancellation")
                }, whenWritten = {}
            )
        }

        assertContentEquals(OLD_ARCHIVE, fileSystem.readBytes("manual/b_5_media.zip").getOrThrow())
        assertEquals(listOf("b_5_media.zip"), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun nonAtomicLocationTakesOverTheNormalNameAfterTheNewArchiveIsComplete() = runBlocking {
        val fileSystem = ReplaceTestFileSystem(atomic = false, renameSupported = true)
        fileSystem.writeBytes("manual/b_6_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/old.jpg", "https://may.2chan.net/b/src/new.jpg"),
            boardId = "b",
            threadId = "6",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertEquals("b_6_media.zip", saved.fileName)
        assertTrue(fileSystem.readBytes("manual/b_6_media.zip").getOrThrow().decodeToString().contains("new.jpg"))
        assertEquals(listOf("b_6_media.zip"), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun nonAtomicLocationWithoutRenameStillKeepsTheNewArchiveUnderItsName() = runBlocking {
        val fileSystem = ReplaceTestFileSystem(atomic = false, renameSupported = false)
        fileSystem.writeBytes("manual/b_7_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/old.jpg", "https://may.2chan.net/b/src/new.jpg"),
            boardId = "b",
            threadId = "7",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        // Without a rename the whole new file is copied into the name (the earlier one went once the new one was
        // whole), so the archive keeps its usual name.
        assertEquals("b_7_media.zip", saved.fileName)
        assertEquals(listOf(saved.fileName), zipTestFileNames(fileSystem))
        client.close()
    }

    @Test
    fun oldArchiveThatCannotBeRemovedIsKeptNextToTheNewOne() = runBlocking {
        val fileSystem = ReplaceTestFileSystem(atomic = false, renameSupported = true, failDeleteOf = "manual/b_8_media.zip")
        fileSystem.writeBytes("manual/b_8_media.zip", OLD_ARCHIVE).getOrThrow()
        val client = zipTestClient()

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/old.jpg", "https://may.2chan.net/b/src/new.jpg"),
            boardId = "b",
            threadId = "8",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertTrue(saved.fileName.startsWith("b_8_media-"), saved.fileName)
        assertContentEquals(OLD_ARCHIVE, fileSystem.readBytes("manual/b_8_media.zip").getOrThrow())
        assertEquals(setOf("b_8_media.zip", saved.fileName), zipTestFileNames(fileSystem).toSet())
        client.close()
    }

    @Test
    fun nextSaveRemovesStagingFilesLeftByAKilledSave() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        // A save killed before its `finally` ran (old unstamped and stamped names).
        fileSystem.writeBytes("$ZIP_STAGING_DIRECTORY/1234-0.media", ByteArray(64)).getOrThrow()
        fileSystem.writeBytes("$ZIP_STAGING_DIRECTORY/t1000-55-0.media", ByteArray(64)).getOrThrow()
        val client = zipTestClient()

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf("https://may.2chan.net/b/src/new.jpg"),
            boardId = "b",
            threadId = "7",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertEquals(1, saved.savedItems)
        assertEquals(emptyList(), fileSystem.listFiles(ZIP_STAGING_DIRECTORY))
        client.close()
    }

    @Test
    fun staleStagingCheckKeepsFilesOfLiveSavesInThisProcess() {
        val start = 5_000L
        assertTrue(isStaleZipStagingFile("t4999-1-0.media", start, emptySet()))
        assertTrue(isStaleZipStagingFile("987654-2.media", start, emptySet()))
        assertFalse(isStaleZipStagingFile("t5000-1-0.media", start, emptySet()))
        assertFalse(isStaleZipStagingFile("t4999-1-0.media", start, setOf("t4999-1-0.media")))
        assertFalse(isStaleZipStagingFile("", start, emptySet()))
    }

    private fun zipTestClient(status: Int = 200) = FakeHttp(HttpStack.OkHttp) { request ->
                val payload = zipTestPayload(request.encodedPath.substringAfterLast('/'))
                if (status == 200) {
                    respond(payload, status, headers = mapOf("Content-Length" to payload.size.toString()))
                } else {
                    respond(ByteArray(0), status = status)
                }
    }

    private suspend fun zipTestFileNames(fileSystem: FileSystem): List<String> =
        fileSystem.listFiles("manual").map { it.substringAfterLast('/') }.sorted()

    private companion object {
        /** What the site gives for a picture of [name]. */
        fun zipTestPayload(name: String): ByteArray = name.encodeToByteArray() + ByteArray(512)

        /** An earlier archive of the same thread, holding what the new one holds too: only such a one is replaced. */
        val OLD_ARCHIVE: ByteArray = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("old.jpg")); zip.write(zipTestPayload("old.jpg")); zip.closeEntry()
            }
        }.toByteArray()
    }
}

/** Simulates locations without atomic rename (SAF) and failures at the final step. */
private class ReplaceTestFileSystem(
    private val atomic: Boolean,
    private val renameSupported: Boolean = false,
    private val failAtomicReplace: Boolean = false,
    private val failDeleteOf: String? = null,
    private val delegate: InMemoryFileSystem = InMemoryFileSystem()
) : FileSystem by delegate {
    override fun supportsAtomicReplace(base: SaveLocation): Boolean = atomic

    override suspend fun replaceAtomically(base: SaveLocation, fromRelative: String, toRelative: String): Result<Unit> =
        if (failAtomicReplace) Result.failure(IllegalStateException("rename failed"))
        else delegate.replaceAtomically(base, fromRelative, toRelative)

    override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> {
        if (!renameSupported) return Result.success(RenameOutcome.Unsupported)
        if (delegate.exists(base, toRelative)) return Result.success(RenameOutcome.Taken)
        return delegate.replaceAtomically(base, fromRelative, toRelative).map { RenameOutcome.Renamed(toRelative) }
    }

    override suspend fun delete(base: SaveLocation, relativePath: String): Result<Unit> {
        val path = (base as SaveLocation.Path).path + "/" + relativePath
        return if (path == failDeleteOf) Result.failure(IllegalStateException("locked")) else delegate.delete(base, relativePath)
    }
}
