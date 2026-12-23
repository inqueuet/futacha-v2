package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.MEDIA_BATCH_CONCURRENCY
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** v1 review R-1a: the ZIP bulk save downloads a few media at once but keeps the archive in list order. */
class ImageZipSaveConcurrencyTest {
    @Test
    fun downloadsUpToTheLimitAtOnceAndKeepsEntryOrder() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            val name = request.encodedPath.substringAfterLast('/')
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            // The first file is the slowest, so a later file finishes first. It also waits (bounded) until a
            // second download has started, so the overlap does not depend on how fast the threads are scheduled.
            if (name == "m0.jpg") {
                val deadline = System.nanoTime() + 5_000_000_000L
                while (maxInFlight.get() < 2 && System.nanoTime() < deadline) Thread.sleep(5)
            }
            Thread.sleep(if (name == "m0.jpg") 400 else 80)
            inFlight.decrementAndGet()
            val payload = name.encodeToByteArray()
            respond(payload, status = 200, headers = mapOf("Content-Length" to payload.size.toString()))
        }
        val fileSystem = InMemoryFileSystem()
        val urls = (0 until 10).map { "https://may.2chan.net/b/src/m$it.jpg" }

        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = urls, boardId = "b", threadId = "1", baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()

        assertEquals(10, saved.savedItems)
        assertTrue(maxInFlight.get() in 2..MEDIA_BATCH_CONCURRENCY, "max in flight ${maxInFlight.get()}")
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(fileSystem.readBytes("manual/${saved.fileName}").getOrThrow())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertEquals(entry.name, zip.readBytes().decodeToString())
                names += entry.name
            }
        }
        assertEquals((0 until 10).map { "m$it.jpg" }, names)
        // No staging file is left behind.
        assertTrue(fileSystem.listFiles(ZIP_STAGING_DIRECTORY).isEmpty())
        client.close()
    }

    @Test
    fun failedUrlsKeepListOrderWhenDownloadsOverlap() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            val name = request.encodedPath.substringAfterLast('/')
            Thread.sleep(if (name == "m1.jpg") 300 else 30)
            if (name == "m1.jpg" || name == "m4.jpg") respondError(404)
            else respond(name.encodeToByteArray(), status = 200, headers = mapOf("Content-Length" to name.length.toString()))
        }
        val urls = (0 until 6).map { "https://may.2chan.net/b/src/m$it.jpg" }
        val saved = ImageZipSaveService(client.http, InMemoryFileSystem()).save(
            mediaUrls = urls, boardId = "b", threadId = "2", baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()
        assertEquals(4, saved.savedItems)
        assertEquals(listOf(urls[1], urls[4]), saved.failedUrls)
        client.close()
    }
}
