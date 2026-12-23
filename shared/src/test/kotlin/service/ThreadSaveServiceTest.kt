package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.repository.buildThreadStorageId

class ThreadSaveServiceTest {
    @Test
    fun defaultMediaLimit_coversImageHeavyThousandReplyThreads() {
        assertTrue(ThreadSaveService.DEFAULT_MAX_MEDIA_ITEMS >= 1_000)
        assertEquals(3 * 60 * 60_000L, ThreadSaveService.DEFAULT_MAX_SAVE_DURATION_MS)
        assertEquals(30_000L, THREAD_SAVE_READ_IDLE_TIMEOUT_MILLIS)
    }

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun saveThread_writesMetadataAndRawHtmlWithRewrittenPaths() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createClient(),
            fileSystem = fileSystem
        )

        val saved = service.saveThread(
            threadId = "123",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = "soon",
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val metadataJson = fileSystem.readString("manual/$storageId/metadata.json").getOrThrow()
        val metadata = json.decodeFromString<SavedThreadMetadata>(metadataJson)
        val rawHtml = fileSystem.readString("manual/$storageId/123.htm").getOrThrow()

        assertEquals(SaveStatus.COMPLETED, saved.status)
        assertFalse(metadataJson.contains('\n'))
        assertEquals("b/thumb/1s.jpg", saved.thumbnailPath)
        assertEquals(1, saved.imageCount)
        assertEquals(0, saved.videoCount)

        assertEquals("123.htm", metadata.rawHtmlPath)
        assertTrue(metadata.strippedExternalResources)
        assertEquals("b/src/1.jpg", metadata.posts.single().localImagePath)
        assertEquals("b/thumb/1s.jpg", metadata.posts.single().localThumbnailPath)
        assertTrue(metadata.posts.single().messageHtml.contains("""src="b/thumb/1s.jpg""""))
        assertTrue(metadata.posts.single().messageHtml.contains("""href="b/src/1.jpg""""))

        assertTrue(fileSystem.exists("manual/$storageId/b/thumb/.nomedia"))
        assertFalse(rawHtml.contains("<script"))
        assertFalse(rawHtml.contains("<iframe"))
        assertTrue(rawHtml.contains("""charset="UTF-8""""))
        assertTrue(rawHtml.contains("""src="b/thumb/1s.jpg""""))
        assertTrue(rawHtml.contains("""href="b/src/1.jpg""""))
    }

    @Test
    fun saveThread_thumbnailsOnlyKeepsEarlierOriginalsWithoutDownloadingNewOnes() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val requestedPaths = mutableListOf<String>()
        val engine = fake { request ->
                    requestedPaths += request.encodedPath
                    val path = request.encodedPath
                    when {
                        path.endsWith("/thumb/1s.jpg") || path.endsWith("/thumb/2s.jpg") -> binaryResponse(
                            body = "thumb".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        path.endsWith("/src/1.jpg") || path.endsWith("/src/2.jpg") -> binaryResponse(
                            body = "image".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        else -> error("Unexpected request: ${request.url}")
                    }
        }
        val service = ThreadSaveService(httpClient = engine, fileSystem = fileSystem)
        suspend fun save(posts: List<Post>, downloadFullMedia: Boolean) = service.saveThread(
            threadId = "555",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = posts,
            isTruncated = false, baseDirectory = "auto",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            limits = ThreadSaveLimits(downloadFullMedia = downloadFullMedia),
            storageOptions = ThreadSaveStorageOptions(
                storageIdOverride = buildThreadStorageId("b", "555"),
                clearExistingOutput = false,
                reuseExistingMedia = true,
                pruneUnreferencedExistingMedia = true
            )
        ).getOrThrow()
        val first = samplePost()
        save(listOf(first), downloadFullMedia = true)
        requestedPaths.clear()

        val second = samplePost(
            postId = "2",
            imageUrl = "https://may.2chan.net/b/src/2.jpg",
            thumbnailUrl = "https://may.2chan.net/b/thumb/2s.jpg"
        )
        save(listOf(first, second), downloadFullMedia = false)

        assertEquals(listOf("/b/thumb/2s.jpg"), requestedPaths)
        val storageId = buildThreadStorageId("b", "555")
        val metadata = readMetadata(fileSystem, "auto/$storageId/metadata.json")
        assertEquals("b/src/1.jpg", metadata.posts[0].localImagePath)
        assertNull(metadata.posts[1].localImagePath)
        assertEquals("b/thumb/2s.jpg", metadata.posts[1].localThumbnailPath)
        assertTrue(fileSystem.exists("auto/$storageId/b/src/1.jpg"))
    }

    /**
     * Saved again as "HTML only" (no pictures asked for) into the same folder after a full save: the pictures of the
     * full save stay (they used to be removed as no longer listed).
     */
    @Test
    fun saveThread_aLaterSaveWithFewerPicturesKeepsTheEarlierOnes() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(httpClient = createClient(), fileSystem = fileSystem)
        val storageId = buildThreadStorageId("b", "556")
        suspend fun save(maxMediaItems: Int) = service.saveThread(
            threadId = "556",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            limits = ThreadSaveLimits(maxMediaItems = maxMediaItems),
            storageOptions = ThreadSaveStorageOptions(
                storageIdOverride = storageId,
                clearExistingOutput = false,
                reuseExistingMedia = true,
                pruneUnreferencedExistingMedia = true
            )
        ).getOrThrow()
        save(ThreadSaveService.DEFAULT_MAX_MEDIA_ITEMS)
        assertTrue(fileSystem.exists("manual/$storageId/b/src/1.jpg"))
        save(0)
        assertTrue(fileSystem.exists("manual/$storageId/b/src/1.jpg"), "the earlier full picture was removed")
        assertTrue(fileSystem.exists("manual/$storageId/b/thumb/1s.jpg"), "the earlier thumbnail was removed")
    }

    /**
     * The earlier save's record is there but cannot be read just now: the save stops instead of writing its own record
     * over it (with no backup). Once it reads, the save goes on and keeps a backup of it.
     */
    @Test
    fun saveThread_anUnreadableEarlierRecordIsNotWrittenOver() = runBlocking {
        val backing = InMemoryFileSystem()
        var unreadable = false
        val fileSystem = object : com.valoser.futacha.shared.util.FileSystem by backing {
            override suspend fun <T> readByteStream(
                path: String,
                block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T
            ): Result<T> =
                if (unreadable && path.endsWith("metadata.json")) Result.failure(java.io.IOException("busy"))
                else backing.readByteStream(path, block)
        }
        val service = ThreadSaveService(httpClient = createClient(), fileSystem = fileSystem)
        val storageId = buildThreadStorageId("b", "557")
        suspend fun save() = service.saveThread(
            threadId = "557",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "auto",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            storageOptions = ThreadSaveStorageOptions(
                storageIdOverride = storageId,
                clearExistingOutput = false,
                reuseExistingMedia = true,
                pruneUnreferencedExistingMedia = true
            )
        )
        save().getOrThrow()
        val earlier = backing.readString("auto/$storageId/metadata.json").getOrThrow()
        unreadable = true
        assertTrue(save().isFailure)
        assertEquals(earlier, backing.readString("auto/$storageId/metadata.json").getOrThrow())
        unreadable = false
        save().getOrThrow()
        assertTrue(backing.exists("auto/$storageId/metadata.json.backup"))
    }

    /**
     * A picture fetched again into the same saved folder (not reused this time) that breaks off partway: the earlier
     * file stays as it was (it used to be deleted before the fetch and again when it failed).
     */
    @Test
    fun saveThread_aPictureThatBreaksOffKeepsTheEarlierFile() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val storageId = buildThreadStorageId("b", "558")
        suspend fun save(client: FutachaHttp) = ThreadSaveService(httpClient = client, fileSystem = fileSystem).saveThread(
            threadId = "558",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            storageOptions = ThreadSaveStorageOptions(
                storageIdOverride = storageId,
                clearExistingOutput = false,
                reuseExistingMedia = false
            )
        )
        save(createClient()).getOrThrow()
        val earlier = fileSystem.readBytes("manual/$storageId/b/src/1.jpg").getOrThrow()
        val breaking = fake { _ ->
            respond("cut".encodeToByteArray(), 200, mapOf("Content-Type" to "image/jpeg", "Content-Length" to "4096"))
        }
        save(breaking)
        assertContentEquals(earlier, fileSystem.readBytes("manual/$storageId/b/src/1.jpg").getOrThrow())
    }

    @Test
    fun saveThread_mediaRetriesAreOwnedBySaverNotTheClient() = runBlocking {
        var thumbnailRequests = 0
        // Same automatic retry policy as the Android/iOS/JVM clients: the Futaba hop interceptor (reads retried twice).
        val client = FakeHttp(
            HttpStack.OkHttp,
            okHttp = { addInterceptor(FutabaHopInterceptor(null, retryDelayMillis = { 1L })) }
        ) { request ->
                    when {
                        request.encodedPath.endsWith("/thumb/1s.jpg") -> {
                            thumbnailRequests += 1
                            respond("busy", status = 503)
                        }
                        request.encodedPath.endsWith("/src/1.jpg") -> binaryResponse(
                            body = "image-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/res/321.htm") -> textResponse(
                            body = "<html><body></body></html>",
                            contentType = "text/html; charset=UTF-8"
                        )
                        else -> error("Unexpected request: ${request.url}")
                    }
        }.also { fakes += it }.http
        val service = ThreadSaveService(httpClient = client, fileSystem = InMemoryFileSystem())

        service.saveThread(
            threadId = "321",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true
        )

        // The saver's own 3 attempts, not 3 x 3 with the client retrying each.
        assertEquals(3, thumbnailRequests)
    }

    @Test
    fun saveThread_skipsRawHtmlWhenDisabled() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createClient(),
            fileSystem = fileSystem
        )

        val saved = service.saveThread(
            threadId = "456",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false, stripExternalResources = false)
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val metadata = readMetadata(fileSystem, "manual/$storageId/metadata.json")

        assertNull(metadata.rawHtmlPath)
        assertFalse(fileSystem.exists("manual/$storageId/456.htm"))
    }

    @Test
    fun saveThread_reusesExistingMediaWhenStableStorageIsUsed() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val stableStorageId = buildThreadStorageId("b", "456")
        val firstService = ThreadSaveService(
            httpClient = createClient(),
            fileSystem = fileSystem
        )
        val storageOptions = ThreadSaveStorageOptions(
            storageIdOverride = stableStorageId,
            clearExistingOutput = false,
            reuseExistingMedia = true,
            pruneUnreferencedExistingMedia = true
        )

        val first = firstService.saveThread(
            threadId = "456",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "auto",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            storageOptions = storageOptions
        ).getOrThrow()

        val secondService = ThreadSaveService(
            httpClient = createFailingClient(),
            fileSystem = fileSystem
        )
        val second = secondService.saveThread(
            threadId = "456",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "auto",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            storageOptions = storageOptions
        ).getOrThrow()
        val metadata = readMetadata(fileSystem, "auto/$stableStorageId/metadata.json")

        assertEquals(stableStorageId, first.storageId)
        assertEquals(stableStorageId, second.storageId)
        assertEquals(SaveStatus.COMPLETED, second.status)
        assertEquals("b/src/1.jpg", metadata.posts.single().localImagePath)
        assertEquals("b/thumb/1s.jpg", metadata.posts.single().localThumbnailPath)
        assertTrue(fileSystem.exists("auto/$stableStorageId/metadata.json.backup"))
    }

    @Test
    fun saveThread_reusesMediaDownloadedBeforeAnEarlierRunFailed() = runBlocking {
        val fileSystem = MetadataWriteFailingFileSystem()
        val storageId = buildThreadStorageId("b", "458")
        val storageOptions = ThreadSaveStorageOptions(
            storageIdOverride = storageId,
            clearExistingOutput = false,
            reuseExistingMedia = true
        )
        suspend fun save(client: FutachaHttp) = ThreadSaveService(httpClient = client, fileSystem = fileSystem)
            .saveThread(
                threadId = "458",
                boardId = "b",
                boardName = "may/b",
                boardUrl = "https://may.2chan.net/b/futaba.php",
                title = "title",
                expiresAtLabel = null,
                posts = listOf(samplePost()),
                isTruncated = false, baseDirectory = "auto",
                writeMetadata = true,
                rawHtmlOptions = RawHtmlSaveOptions(enable = false),
                storageOptions = storageOptions
            )

        // The first run downloads the media but fails before its metadata exists.
        fileSystem.failMetadata = true
        assertTrue(save(createClient()).isFailure)
        assertTrue(fileSystem.exists("auto/$storageId/media-reuse.partial.json"))

        // The next run cannot download anything, yet still has the media.
        fileSystem.failMetadata = false
        val second = save(createFailingClient()).getOrThrow()
        val metadata = readMetadata(fileSystem.delegate, "auto/$storageId/metadata.json")

        assertEquals(SaveStatus.COMPLETED, second.status)
        assertEquals("b/src/1.jpg", metadata.posts.single().localImagePath)
        assertEquals("b/thumb/1s.jpg", metadata.posts.single().localThumbnailPath)
        assertFalse(fileSystem.exists("auto/$storageId/media-reuse.partial.json"))
    }

    /**
     * Phase 14 11-D5 (measured, then fixed): a manual save cancelled while a file is still downloading (the notification's
     * キャンセル, or the system stopping the service) keeps what finished, and the next save of the thread continues
     * from it instead of fetching it again.
     */
    @Test
    fun saveThread_cancelledMidMediaKeepsFinishedFilesAndTheNextSaveContinues() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val storageId = buildThreadStorageId("b", "459")
        val started = java.util.concurrent.CountDownLatch(1)
        val cutFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val blockingSource = object : okio.Source {
            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                started.countDown()
                while (!cutFlag.get()) Thread.sleep(10)
                throw okio.IOException("connection closed")
            }
            override fun timeout() = okio.Timeout.NONE
            override fun close() {}
        }
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun client(blockSecond: Boolean) = fake { request ->
            requested += request.encodedPath
            when {
                request.encodedPath.endsWith("/src/2.jpg") && blockSecond -> respondStream(blockingSource, 200, mapOf("Content-Type" to "image/jpeg"))
                request.encodedPath.endsWith("s.jpg") -> binaryResponse("thumb-${request.encodedPath}".encodeToByteArray(), "image/jpeg")
                request.encodedPath.endsWith(".jpg") -> binaryResponse("image-${request.encodedPath}".encodeToByteArray(), "image/jpeg")
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val posts = listOf(
            samplePost("1"),
            samplePost("2", imageUrl = "https://may.2chan.net/b/src/2.jpg", thumbnailUrl = "https://may.2chan.net/b/thumb/2s.jpg")
        )
        suspend fun save(http: FutachaHttp) = ThreadSaveService(httpClient = http, fileSystem = fileSystem).saveThread(
            threadId = "459", boardId = "b", boardName = "may/b", boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title", expiresAtLabel = null, posts = posts, isTruncated = false, baseDirectory = "manual", writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            storageOptions = com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions(fileSystem, "b", "459", null, "manual")
        )

        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { save(client(blockSecond = true)) }
        assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
        // Let the other files finish first, as a real save would before the slow one is cut.
        while (requested.size < 3) Thread.sleep(10)
        Thread.sleep(200)
        job.cancel()
        cutFlag.set(true)
        job.join()
        suspend fun walk(dir: String): List<String> = fileSystem.listFiles(dir).flatMap { name ->
            val path = "$dir/${name.substringAfterLast('/')}"
            if (fileSystem.exists(path) && fileSystem.listFiles(path).isEmpty()) listOf(path) else walk(path)
        }
        val left = walk("manual/$storageId").map { it.removePrefix("manual/$storageId/") }.sorted()
        println("11-D5 after cancel: $left")
        println("11-D5 partial record: ${fileSystem.readString("manual/$storageId/media-reuse.partial.json").getOrNull()}")
        assertTrue("media-reuse.partial.json" in left, left.toString())
        assertFalse(left.any { it.endsWith("src/2.jpg") }, "the cut file must not be kept as if whole: $left")

        requested.clear()
        val second = save(client(blockSecond = false)).getOrThrow()
        println("11-D5 second run fetched: ${requested.sorted()}")
        assertEquals(SaveStatus.COMPLETED, second.status)
        assertEquals(listOf("/b/src/2.jpg"), requested.sorted(), "only the cut file is fetched again")
        assertFalse(fileSystem.exists("manual/$storageId/media-reuse.partial.json"))
    }

    @Test
    fun saveThread_ignoresADamagedPartialMediaRecord() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val storageId = buildThreadStorageId("b", "459")
        fileSystem.writeString("auto/$storageId/media-reuse.partial.json", "{not json").getOrThrow()

        val saved = ThreadSaveService(httpClient = createClient(), fileSystem = fileSystem).saveThread(
            threadId = "459",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "auto",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            storageOptions = ThreadSaveStorageOptions(
                storageIdOverride = storageId,
                clearExistingOutput = false,
                reuseExistingMedia = true
            )
        ).getOrThrow()

        assertEquals(SaveStatus.COMPLETED, saved.status)
        assertEquals("b/src/1.jpg", readMetadata(fileSystem, "auto/$storageId/metadata.json").posts.single().localImagePath)
    }

    @Test
    fun saveThread_seedsMediaFromAnotherGenerationWithoutDownloading() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val previous = "b_460_generation_old"
        suspend fun save(client: FutachaHttp, options: ThreadSaveStorageOptions) =
            ThreadSaveService(httpClient = client, fileSystem = fileSystem).saveThread(
                threadId = "460",
                boardId = "b",
                boardName = "may/b",
                boardUrl = "https://may.2chan.net/b/futaba.php",
                title = "title",
                expiresAtLabel = null,
                posts = listOf(samplePost()),
                isTruncated = false, baseDirectory = "auto",
                writeMetadata = true,
                rawHtmlOptions = RawHtmlSaveOptions(enable = false),
                storageOptions = options
            )
        save(createClient(), ThreadSaveStorageOptions(storageIdOverride = previous)).getOrThrow()
        val sourceImage = fileSystem.readBytes("auto/$previous/b/src/1.jpg").getOrThrow()

        // A new generation cannot download anything but takes over the media.
        val next = "b_460_generation_new"
        val saved = save(
            createFailingClient(),
            ThreadSaveStorageOptions(storageIdOverride = next, seedFromStorageId = previous)
        ).getOrThrow()
        val metadata = readMetadata(fileSystem, "auto/$next/metadata.json")

        assertEquals(SaveStatus.COMPLETED, saved.status)
        assertEquals("b/src/1.jpg", metadata.posts.single().localImagePath)
        assertEquals("b/thumb/1s.jpg", metadata.posts.single().localThumbnailPath)
        assertTrue(fileSystem.exists("auto/$next/b/src/1.jpg"))
        assertContentEquals(sourceImage, fileSystem.readBytes("auto/$previous/b/src/1.jpg").getOrThrow())
    }

    @Test
    fun saveThread_preservesTruncationStateInMetadata() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createClient(),
            fileSystem = fileSystem
        )

        val saved = service.saveThread(
            threadId = "457",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "truncated",
            expiresAtLabel = null,
            posts = listOf(
                Post(
                    id = "1",
                    author = "author",
                    subject = "subject",
                    timestamp = "24/01/01(月)00:00:00",
                    messageHtml = "body",
                    imageUrl = null,
                    thumbnailUrl = null
                )
            ),
            isTruncated = true,
            truncationReason = "Thread has more than 3000 posts",
            baseDirectory = "manual",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false)
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val metadata = readMetadata(fileSystem, "manual/$storageId/metadata.json")

        assertEquals(SaveStatus.PARTIAL, saved.status)
        assertTrue(metadata.isTruncated)
        assertEquals("Thread has more than 3000 posts", metadata.truncationReason)
    }

    @Test
    fun saveThread_canWriteInitialMetadataBeforeMediaDownloads() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createClient(),
            fileSystem = fileSystem
        )
        var initialSavedThread: com.valoser.futacha.shared.model.SavedThread? = null
        var initialMetadata: SavedThreadMetadata? = null

        val saved = service.saveThread(
            threadId = "456",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "title",
            expiresAtLabel = null,
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false, stripExternalResources = false),
            writeInitialMetadataBeforeMedia = true,
            onInitialSavedThread = { initial ->
                initialSavedThread = initial
                initialMetadata = readMetadata(fileSystem, "manual/${initial.storageId}/metadata.json")
            }
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val firstSnapshot = requireNotNull(initialSavedThread)
        val firstMetadata = requireNotNull(initialMetadata)
        val finalMetadata = readMetadata(fileSystem, "manual/$storageId/metadata.json")

        assertEquals(storageId, firstSnapshot.storageId)
        assertEquals(SaveStatus.DOWNLOADING, firstSnapshot.status)
        assertNull(firstMetadata.posts.single().localImagePath)
        assertNull(firstMetadata.posts.single().localThumbnailPath)

        assertEquals(SaveStatus.COMPLETED, saved.status)
        assertEquals("b/src/1.jpg", finalMetadata.posts.single().localImagePath)
        assertEquals("b/thumb/1s.jpg", finalMetadata.posts.single().localThumbnailPath)
        assertTrue(finalMetadata.posts.single().messageHtml.contains("""src="b/thumb/1s.jpg""""))
        assertTrue(finalMetadata.posts.single().messageHtml.contains("""href="b/src/1.jpg""""))
    }

    @Test
    fun saveThread_marksPartialWhenMediaLimitSkipsItems() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createClient(),
            fileSystem = fileSystem
        )

        val saved = service.saveThread(
            threadId = "457",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "limited",
            expiresAtLabel = null,
            posts = listOf(
                samplePost(postId = "1"),
                samplePost(
                    postId = "2",
                    imageUrl = "https://may.2chan.net/b/src/2.jpg",
                    thumbnailUrl = "https://may.2chan.net/b/thumb/2s.jpg"
                )
            ),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
            limits = ThreadSaveLimits(maxMediaItems = 1)
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val metadata = readMetadata(fileSystem, "manual/$storageId/metadata.json")

        assertEquals(SaveStatus.PARTIAL, saved.status)
        assertEquals("b/thumb/1s.jpg", saved.thumbnailPath)
        assertEquals(0, saved.imageCount)
        assertEquals("b/thumb/1s.jpg", metadata.posts[0].localThumbnailPath)
        assertNull(metadata.posts[0].localImagePath)
        assertNull(metadata.posts[1].localThumbnailPath)
        assertNull(metadata.posts[1].localImagePath)
    }

    @Test
    fun saveThread_marksMetadataPartialWhenSomeMediaFail() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createPartialFailureClient(),
            fileSystem = fileSystem
        )

        val saved = service.saveThread(
            threadId = "789",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "partial",
            expiresAtLabel = null,
            posts = listOf(
                samplePost(postId = "1"),
                samplePost(
                    postId = "2",
                    imageUrl = "https://may.2chan.net/b/src/2.jpg",
                    thumbnailUrl = "https://may.2chan.net/b/thumb/2s.jpg"
                )
            ),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val metadata = readMetadata(fileSystem, "manual/$storageId/metadata.json")
        val firstPost = metadata.posts[0]
        val secondPost = metadata.posts[1]

        assertEquals(SaveStatus.PARTIAL, saved.status)
        assertEquals(1, saved.imageCount)
        assertEquals(0, saved.videoCount)
        assertEquals("b/thumb/1s.jpg", saved.thumbnailPath)
        assertEquals(saved.totalSize, metadata.totalSize)
        assertTrue(firstPost.downloadSuccess)
        assertEquals("b/src/1.jpg", firstPost.localImagePath)
        assertTrue(secondPost.messageHtml.contains("""src="b/thumb/2s.jpg""""))
        assertTrue(secondPost.messageHtml.contains("""href="https://may.2chan.net/b/src/2.jpg""""))
        assertFalse(secondPost.downloadSuccess)
        assertNull(secondPost.localImagePath)
        assertEquals("b/thumb/2s.jpg", secondPost.localThumbnailPath)
        assertFalse(fileSystem.exists("manual/$storageId/b/src/2.jpg"))
    }

    @Test
    fun saveThread_keepsMetadataConsistentWhenRawHtmlFetchFails() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val service = ThreadSaveService(
            httpClient = createRawHtmlFailingClient(),
            fileSystem = fileSystem
        )

        val saved = service.saveThread(
            threadId = "999",
            boardId = "b",
            boardName = "may/b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            title = "no raw html",
            expiresAtLabel = "soon",
            posts = listOf(samplePost()),
            isTruncated = false, baseDirectory = "manual",
            writeMetadata = true
        ).getOrThrow()

        val storageId = requireNotNull(saved.storageId)
        val metadata = readMetadata(fileSystem, "manual/$storageId/metadata.json")

        assertEquals(SaveStatus.PARTIAL, saved.status)
        assertTrue(saved.isHtmlMissing)
        assertTrue(metadata.isHtmlMissing)
        assertEquals(saved.totalSize, metadata.totalSize)
        assertNull(metadata.rawHtmlPath)
        assertFalse(fileSystem.exists("manual/$storageId/999.htm"))
        assertEquals("b/src/1.jpg", metadata.posts.single().localImagePath)
        assertEquals("b/thumb/1s.jpg", metadata.posts.single().localThumbnailPath)
    }

    private val fakes = mutableListOf<FakeHttp>()

    /** A disk that calls [onWrite] after each whole-file write, with the file's path. */
    private class WatchedDisk(val inner: InMemoryFileSystem) : com.valoser.futacha.shared.util.FileSystem by inner {
        var onWrite: (String) -> Unit = {}
        override suspend fun writeString(path: String, content: String): Result<Unit> =
            inner.writeString(path, content).also { onWrite(path) }
    }

    private suspend fun saveTitled(
        service: ThreadSaveService,
        title: String,
        limits: ThreadSaveLimits = ThreadSaveLimits(),
        whenWritten: suspend (com.valoser.futacha.shared.model.SavedThread) -> Unit = {}
    ) = service.saveThread(
        threadId = "777", boardId = "b", boardName = "may/b", boardUrl = "https://may.2chan.net/b/futaba.php",
        title = title, expiresAtLabel = null, posts = listOf(samplePost()), isTruncated = false, baseDirectory = "manual", writeMetadata = true,
        rawHtmlOptions = RawHtmlSaveOptions(enable = false), limits = limits,
        storageOptions = com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions(service.fileSystem, "b", "777", null, "manual"),
        whenWritten = whenWritten
    )

    private val committedRecord = "manual/${buildThreadStorageId("b", "777")}/metadata.json"

    /**
     * A cancel that comes as a save's record is written (its commit point) does not cut short what follows it: the
     * record is the new one and [ThreadSaveService.saveThread]'s whenWritten runs once (the index and the message used to
     * be skipped, and the person was told the save was cancelled).
     */
    @Test
    fun aCancelAsTheRecordIsWrittenStillRunsWhatFollowsTheCommitOnce() = runBlocking {
        val disk = WatchedDisk(InMemoryFileSystem())
        val service = ThreadSaveService(httpClient = createClient(), fileSystem = disk)
        saveTitled(service, "first").getOrThrow()
        var followed = 0
        lateinit var job: kotlinx.coroutines.Job
        disk.onWrite = { path -> if (path.endsWith("/metadata.json")) job.cancel() }
        // It suspends, as the index does: a cancel that reached it would end it there.
        job = launch { val _ = saveTitled(service, "second", whenWritten = { kotlinx.coroutines.yield(); followed++ }) }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, followed)
        assertEquals("second", readMetadata(disk.inner, committedRecord).title)
    }

    /** A cancel before the commit point leaves the earlier record, and nothing that follows a commit runs. */
    @Test
    fun aCancelBeforeTheRecordLeavesTheEarlierOneAndRunsNothingAfter() = runBlocking {
        val disk = WatchedDisk(InMemoryFileSystem())
        val service = ThreadSaveService(httpClient = createClient(), fileSystem = disk)
        saveTitled(service, "first").getOrThrow()
        var followed = 0
        lateinit var job: kotlinx.coroutines.Job
        disk.onWrite = { path -> if (path.endsWith("/metadata.json.backup")) job.cancel() }
        job = launch { val _ = saveTitled(service, "second", whenWritten = { followed++ }) }
        job.join()
        assertEquals(0, followed)
        assertEquals("first", readMetadata(disk.inner, committedRecord).title)
    }

    /**
     * A save over its time fails with the earlier record in place: the time was checked after the record was written,
     * and the person was told the save failed with the record already replaced.
     */
    @Test
    fun aSaveOverItsTimeFailsWithTheEarlierRecordInPlace() = runBlocking {
        val disk = WatchedDisk(InMemoryFileSystem())
        val service = ThreadSaveService(httpClient = createClient(), fileSystem = disk)
        saveTitled(service, "first").getOrThrow()
        var followed = 0
        // The last step before the record: it runs past the save's time.
        disk.onWrite = { path -> if (path.endsWith("/metadata.json.backup")) Thread.sleep(2_500) }
        val second = saveTitled(service, "second", ThreadSaveLimits(maxSaveDurationMs = 2_000), whenWritten = { followed++ })
        assertTrue(second.isFailure)
        assertEquals(0, followed)
        assertEquals("first", readMetadata(disk.inner, committedRecord).title)
    }

    @kotlin.test.AfterTest
    fun closeFakes() { fakes.forEach { it.close() } }

    private fun fake(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse): FutachaHttp =
        FakeHttp(HttpStack.OkHttp, handler = handler).also { fakes += it }.http

    private fun createClient(): FutachaHttp {
        val engine = fake { request ->
                    when {
                        request.encodedPath.endsWith("/thumb/1s.jpg") -> binaryResponse(
                            body = "thumb-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/src/1.jpg") -> binaryResponse(
                            body = "image-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/res/123.htm") ||
                            request.encodedPath.endsWith("/res/456.htm") -> textResponse(
                            body = """
                                <html>
                                  <head>
                                    <meta charset="Shift_JIS">
                                    <script src="https://dec.2chan.net/bin/ad.js"></script>
                                  </head>
                                  <body>
                                    <iframe src="https://dec.2chan.net/bin/frame.html"></iframe>
                                    <img src="https://may.2chan.net/b/thumb/1s.jpg">
                                    <a href="https://may.2chan.net/b/src/1.jpg">image</a>
                                  </body>
                                </html>
                            """.trimIndent(),
                            contentType = "text/html; charset=UTF-8"
                        )
                        else -> error("Unexpected request: ${request.url}")
                    }
        }
        return engine
    }

    private fun createPartialFailureClient(): FutachaHttp {
        val engine = fake { request ->
                    when {
                        request.encodedPath.endsWith("/thumb/1s.jpg") -> binaryResponse(
                            body = "thumb-1".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/src/1.jpg") -> binaryResponse(
                            body = "image-1".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/thumb/2s.jpg") -> binaryResponse(
                            body = "thumb-2".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/src/2.jpg") -> respond(
                            body = "missing",
                            status = 404,
                            headers = mapOf("Content-Type" to "text/plain")
                        )
                        request.encodedPath.endsWith("/res/789.htm") -> textResponse(
                            body = """
                                <html>
                                  <body>
                                    <img src="https://may.2chan.net/b/thumb/1s.jpg">
                                    <a href="https://may.2chan.net/b/src/1.jpg">image1</a>
                                    <img src="https://may.2chan.net/b/thumb/2s.jpg">
                                    <a href="https://may.2chan.net/b/src/2.jpg">image2</a>
                                  </body>
                                </html>
                            """.trimIndent(),
                            contentType = "text/html; charset=UTF-8"
                        )
                        else -> error("Unexpected request: ${request.url}")
                    }
        }
        return engine
    }

    private fun createRawHtmlFailingClient(): FutachaHttp {
        val engine = fake { request ->
                    when {
                        request.encodedPath.endsWith("/thumb/1s.jpg") -> binaryResponse(
                            body = "thumb-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/src/1.jpg") -> binaryResponse(
                            body = "image-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/res/999.htm") -> respond(
                            body = "server error",
                            status = 500,
                            headers = mapOf("Content-Type" to "text/plain")
                        )
                        else -> error("Unexpected request: ${request.url}")
                    }
        }
        return engine
    }

    private fun createFailingClient(): FutachaHttp {
        val engine = fake { request ->
                    error("Unexpected request: ${request.url}")
        }
        return engine
    }

    private fun FakeHttpScope.binaryResponse(
        body: ByteArray,
        contentType: String
    ): FakeResponse = respond(
        body = body,
        status = 200,
        headers = mapOf("Content-Type" to contentType, "Content-Length" to body.size.toString())
    )

    private fun FakeHttpScope.textResponse(
        body: String,
        contentType: String
    ): FakeResponse = respond(
        body = body,
        status = 200,
        headers = mapOf("Content-Type" to contentType, "Content-Length" to body.encodeToByteArray().size.toString())
    )

    private fun samplePost(
        postId: String = "1",
        imageUrl: String = "https://may.2chan.net/b/src/1.jpg",
        thumbnailUrl: String = "https://may.2chan.net/b/thumb/1s.jpg"
    ): Post {
        return Post(
            id = postId,
            order = postId.toIntOrNull() ?: 1,
            author = "author",
            subject = "subject",
            timestamp = "24/01/01(月)00:00:00",
            messageHtml = """
                <img src="$thumbnailUrl">
                <a href="$imageUrl">image</a>
            """.trimIndent(),
            imageUrl = imageUrl,
            thumbnailUrl = thumbnailUrl
        )
    }

    private suspend fun readMetadata(
        fileSystem: InMemoryFileSystem,
        path: String
    ): SavedThreadMetadata {
        return json.decodeFromString(
            fileSystem.readString(path).getOrThrow()
        )
    }
}

private class MetadataWriteFailingFileSystem(
    val delegate: InMemoryFileSystem = InMemoryFileSystem()
) : com.valoser.futacha.shared.util.FileSystem by delegate {
    var failMetadata = false

    override suspend fun writeString(path: String, content: String): Result<Unit> =
        if (failMetadata && path.endsWith("/metadata.json")) Result.failure(IllegalStateException("disk full"))
        else delegate.writeString(path, content)

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
        if (failMetadata && path.endsWith("/metadata.json")) Result.failure(IllegalStateException("disk full"))
        else delegate.writeBytes(path, bytes)
}
