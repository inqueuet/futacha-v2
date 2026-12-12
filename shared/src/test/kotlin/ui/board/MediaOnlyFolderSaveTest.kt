package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

class MediaOnlyFolderSaveTest {
    private class Batch : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Batch>
    }

    @Test
    fun folderSaveSharesOneIndexAcrossFilesAndCreatesANewIndexForTheNextSave() = runBlocking {
        val backing = InMemoryFileSystem()
        val batches = mutableListOf<Batch>()
        val writes = java.util.Collections.synchronizedList(mutableListOf<Batch?>())
        val fs = object : FileSystem by backing {
            override fun saveBatchContext(): CoroutineContext = Batch().also { batches += it }
            override suspend fun writeByteStreamReplacing(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<String> {
                writes += currentCoroutineContext()[Batch]
                return backing.writeByteStreamReplacing(base, relativePath, block)
            }
        }
        val page = ThreadPage("1", "b", null, null, (0..2).map {
            Post(id = "$it", order = it, author = "", subject = "", timestamp = "", messageHtml = "",
                imageUrl = "https://example.invalid/$it.jpg", thumbnailUrl = null)
        })
        FakeHttp(HttpStack.OkHttp) { request ->
            val body = request.encodedPath.encodeToByteArray()
            respond(body, headers = mapOf("Content-Length" to body.size.toString()))
        }.use { client ->
            repeat(2) { attempt ->
                val result = runFutachaMediaOnlySave(FutachaMediaOnlySaveKind.FOLDER, page, "b", "may", "test",
                    SaveLocation.Path("manual"), client.http, fs, MutableStateFlow<SaveProgress?>(null)).message
                assertTrue("成功3件 / 失敗0件" in result, result)
                // R-1b: the second save finds every file already in the folder and downloads none of them.
                assertEquals(attempt == 1, "（保存済み3件は飛ばしました）" in result, result)
            }
        }
        assertEquals(2, batches.size)
        assertEquals<List<Batch?>>(List(3) { batches[0] }, writes)
        val folder = buildCompatManualImageFolderName("may", "test", "1")
        repeat(3) { assertContentEquals("/$it.jpg".encodeToByteArray(), backing.readBytes("manual/$folder/$it.jpg").getOrThrow()) }
    }

    /** L74: a folder save with no media says so (as ふたちゃ did, now in every mode), and reports what it saved. */
    @Test
    fun aFolderSaveWithoutMediaSaysSoAndASaveReportsEachFileSaved() = runBlocking {
        val fs = InMemoryFileSystem()
        FakeHttp(HttpStack.OkHttp) { request ->
            val body = request.encodedPath.encodeToByteArray()
            respond(body, headers = mapOf("Content-Length" to body.size.toString()))
        }.use { client ->
            val saver = com.valoser.futacha.shared.service.SingleMediaSaveService(client.http, fs)
            assertEquals(COMPAT_NO_MEDIA_TO_SAVE_MESSAGE, saveCompatMediaFolder(emptyList(), saver, "b", "1", "may", "test",
                SaveLocation.Path("manual"), fs, onProgress = {}))
            val saved = mutableListOf<Int>()
            val result = saveCompatMediaFolder(listOf("https://example.invalid/1.jpg", "https://example.invalid/2.jpg"), saver,
                "b", "1", "may", "test", SaveLocation.Path("manual"), fs, onProgress = {}, onSaved = { saved += it })
            assertTrue("成功2件 / 失敗0件" in result, result)
            assertEquals(listOf(1, 2), saved)
        }
    }

    /** R-1a: after the first file (which makes the folder), up to MEDIA_BATCH_CONCURRENCY files download at once. */
    @Test
    fun folderSaveDownloadsSeveralFilesAtOnceAfterTheFirst() = runBlocking {
        val fs = InMemoryFileSystem()
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxInFlight = java.util.concurrent.atomic.AtomicInteger(0)
        FakeHttp(HttpStack.OkHttp) { request ->
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
            // After the first (folder-making) file, wait (bounded) until a second download has started, so the
            // overlap does not depend on how fast the threads are scheduled.
            if (request.encodedPath != "/0.jpg") {
                val deadline = System.nanoTime() + 5_000_000_000L
                while (maxInFlight.get() < 2 && System.nanoTime() < deadline) Thread.sleep(5)
            }
            Thread.sleep(80)
            inFlight.decrementAndGet()
            val body = request.encodedPath.encodeToByteArray()
            respond(body, headers = mapOf("Content-Length" to body.size.toString()))
        }.use { client ->
            val saver = com.valoser.futacha.shared.service.SingleMediaSaveService(client.http, fs)
            val urls = (0 until 9).map { "https://example.invalid/$it.jpg" }
            val result = saveCompatMediaFolder(urls, saver, "b", "1", "may", "test",
                SaveLocation.Path("manual"), fs, onProgress = {})
            assertTrue("成功9件 / 失敗0件" in result, result)
            assertTrue(maxInFlight.get() in 2..com.valoser.futacha.shared.util.MEDIA_BATCH_CONCURRENCY, "max ${maxInFlight.get()}")
            val folder = buildCompatManualImageFolderName("may", "test", "1")
            urls.indices.forEach { assertContentEquals("/$it.jpg".encodeToByteArray(), fs.readBytes("manual/$folder/$it.jpg").getOrThrow()) }
        }
    }

    /** R-1b: a folder save downloads only the files not yet in the folder; an empty file is downloaded again. */
    @Test
    fun folderSaveSkipsFilesAlreadyInTheFolder() = runBlocking {
        val fs = InMemoryFileSystem()
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        val folder = buildCompatManualImageFolderName("may", "test", "1")
        fs.writeBytes("manual/$folder/0.jpg", "old".encodeToByteArray()).getOrThrow()
        fs.writeBytes("manual/$folder/1.jpg", ByteArray(0)).getOrThrow()
        FakeHttp(HttpStack.OkHttp) { request ->
            requested += request.encodedPath
            val body = request.encodedPath.encodeToByteArray()
            respond(body, headers = mapOf("Content-Length" to body.size.toString()))
        }.use { client ->
            val saver = com.valoser.futacha.shared.service.SingleMediaSaveService(client.http, fs)
            val urls = (0 until 3).map { "https://example.invalid/$it.jpg" }
            val result = saveCompatMediaFolder(urls, saver, "b", "1", "may", "test",
                SaveLocation.Path("manual"), fs, onProgress = {})
            assertTrue("成功3件 / 失敗0件（保存済み1件は飛ばしました）" in result, result)
            assertEquals(setOf("/1.jpg", "/2.jpg"), requested.toSet())
            assertContentEquals("old".encodeToByteArray(), fs.readBytes("manual/$folder/0.jpg").getOrThrow())
            assertContentEquals("/1.jpg".encodeToByteArray(), fs.readBytes("manual/$folder/1.jpg").getOrThrow())
        }
    }
}
