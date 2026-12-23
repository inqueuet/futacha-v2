package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ImageZipSaveServiceJvmReaderTest {
    private val large = ByteArray(200_000) { (it * 31).toByte() }

    private fun client(): FakeHttp = FakeHttp(HttpStack.OkHttp) { request ->
        when (request.encodedPath.substringAfterLast('/')) {
            "broken.mp4" -> {
                // Sends part of the body and then fails mid-stream.
                respondStream(cutAfter(ByteArray(70_000) { 7 }), status = 200, headers = mapOf("Content-Length" to "300000"))
            }
            // A body shorter than its Content-Length (streamed so the declared length is kept).
            "short.jpg" -> respondStream(
                Buffer().write("abc".encodeToByteArray()),
                status = 200,
                headers = mapOf("Content-Length" to "10")
            )
            "large.png" -> respond(
                large,
                status = 200,
                headers = mapOf("Content-Length" to large.size.toString())
            )
            else -> respond(
                "xyz".encodeToByteArray(),
                status = 200,
                headers = mapOf("Content-Length" to "3")
            )
        }
    }

    /** A source that yields [head] and then fails like a reset connection. */
    private fun cutAfter(head: ByteArray): Source = object : Source {
        private val buffer = Buffer().write(head)
        override fun read(sink: Buffer, byteCount: Long): Long =
            if (buffer.size > 0) buffer.read(sink, byteCount) else throw IOException("connection reset")
        override fun timeout(): Timeout = Timeout.NONE
        override fun close() = Unit
    }

    @Test
    fun archiveOpensWithZipInputStreamAndZipFileAndSkipsEntriesThatFailMidway() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val client = client()
        val saved = ImageZipSaveService(client.http, fileSystem).save(
            mediaUrls = listOf(
                "https://may.2chan.net/b/src/a.jpg",
                "https://may.2chan.net/b/src/broken.mp4",
                "https://may.2chan.net/b/src/large.png",
                "https://may.2chan.net/b/src/short.jpg",
                "https://may.2chan.net/b/src/c.gif"
            ),
            boardId = "b",
            threadId = "1",
            baseDirectory = "manual", whenWritten = {}
        ).getOrThrow()
        client.close()

        assertEquals(3, saved.savedItems)
        assertEquals(
            listOf("https://may.2chan.net/b/src/broken.mp4", "https://may.2chan.net/b/src/short.jpg"),
            saved.failedUrls
        )
        val bytes = fileSystem.readBytes("manual/${saved.fileName}").getOrThrow()

        val file = Files.createTempFile("media", ".zip").toFile()
        try {
            file.writeBytes(bytes)
            ZipFile(file).use { zip ->
                val names = zip.entries().toList().map { it.name }
                assertEquals(listOf("a.jpg", "large.png", "c.gif"), names)
                assertContentEquals(large, zip.getInputStream(zip.getEntry("large.png")).readBytes())
                assertContentEquals("xyz".encodeToByteArray(), zip.getInputStream(zip.getEntry("a.jpg")).readBytes())
            }
        } finally {
            file.delete()
        }

        // Streaming and central-directory readers must see the same complete entries.
        val streamed = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                streamed[entry.name] = zip.readBytes()
            }
        }
        assertEquals(setOf("a.jpg", "large.png", "c.gif"), streamed.keys)
        assertContentEquals(large, streamed.getValue("large.png"))
        assertContentEquals("xyz".encodeToByteArray(), streamed.getValue("a.jpg"))
        assertContentEquals("xyz".encodeToByteArray(), streamed.getValue("c.gif"))
    }
}
