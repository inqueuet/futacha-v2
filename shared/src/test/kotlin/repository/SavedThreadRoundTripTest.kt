package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SavedThreadRoundTripTest {
    @Test
    fun saveIndexLoadAndDelete_roundTripsSavedThreadMetadata() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val repository = SavedThreadRepository(
            fileSystem = fileSystem,
            baseDirectory = "manual"
        )
        val service = ThreadSaveService(
            httpClient = createClient().http,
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

        repository.addThreadToIndex(saved, startedAtMillis = Long.MAX_VALUE).getOrThrow()

        val indexed = repository.getAllThreads()
        val metadata = repository.loadThreadMetadata(threadId = "123", boardId = "b").getOrThrow()
        val page = metadata.toThreadPage(
            fileSystem = fileSystem,
            baseDirectory = "manual"
        )

        assertEquals(1, indexed.size)
        assertEquals("123", indexed.single().threadId)
        assertEquals("123", metadata.threadId)
        assertEquals("123.htm", metadata.rawHtmlPath)
        assertEquals("/virtual/manual/${saved.storageId}/b/src/1.jpg", page.posts.single().imageUrl)
        assertEquals("/virtual/manual/${saved.storageId}/b/thumb/1s.jpg", page.posts.single().thumbnailUrl)

        assertTrue(repository.threadExists(threadId = "123", boardId = "b"))
        repository.deleteThread(threadId = "123", boardId = "b").getOrThrow()
        assertFalse(repository.threadExists(threadId = "123", boardId = "b"))
        assertTrue(repository.getAllThreads().isEmpty())
    }

    private fun createClient(): FakeHttp =
        FakeHttp(HttpStack.OkHttp) { request ->
                    when {
                        request.encodedPath.endsWith("/thumb/1s.jpg") -> binaryResponse(
                            body = "thumb-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/src/1.jpg") -> binaryResponse(
                            body = "image-bytes".encodeToByteArray(),
                            contentType = "image/jpeg"
                        )
                        request.encodedPath.endsWith("/res/123.htm") -> textResponse(
                            body = """
                                <html>
                                  <head><meta charset="Shift_JIS"></head>
                                  <body>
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

    private fun FakeHttpScope.binaryResponse(
        body: ByteArray,
        contentType: String
    ): FakeResponse = respond(
        body = body,
        status = 200,
        headers = mapOf(
            "Content-Type" to contentType,
            "Content-Length" to body.size.toString(),
        )
    )

    private fun FakeHttpScope.textResponse(
        body: String,
        contentType: String
    ): FakeResponse = respond(
        body = body,
        status = 200,
        headers = mapOf(
            "Content-Type" to contentType,
            "Content-Length" to body.encodeToByteArray().size.toString(),
        )
    )

    private fun samplePost(): Post {
        return Post(
            id = "1",
            order = 1,
            author = "author",
            subject = "subject",
            timestamp = "24/01/01(月)00:00:00",
            messageHtml = """
                <img src="https://may.2chan.net/b/thumb/1s.jpg">
                <a href="https://may.2chan.net/b/src/1.jpg">image</a>
            """.trimIndent(),
            imageUrl = "https://may.2chan.net/b/src/1.jpg",
            thumbnailUrl = "https://may.2chan.net/b/thumb/1s.jpg"
        )
    }
}
