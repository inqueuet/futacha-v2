package com.valoser.futacha.shared.media.source

import coil3.network.HttpException
import com.valoser.futacha.shared.media.source.createOriginalMediaDownloader
import com.valoser.futacha.shared.network.http.imageUse
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.IOException
import kotlin.test.*
import org.junit.Rule

/** [KtorOriginalMediaDownloaderTest]'s checks on `createOriginalMediaDownloader` over the OkHttp image use (10-9). */
class OriginalMediaDownloaderTest {
    @get:Rule val never = NeverCalled()

    private val request = OriginalMediaRequest("https://example.test/src/image.png?token=keep-me")

    private fun fake(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse) =
        FakeHttp(HttpStack.OkHttp, okHttp = { imageUse(null) }, handler = handler)

    @Test fun webmOriginalUsesOneGetWithoutDependingOnServerRangesOrMime(): Unit = runBlocking {
        for (mime in listOf("video/webm", "application/octet-stream", "text/plain")) {
            var gets = 0
            val original = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0)
            val fake = fake {
                gets++; assertNull(it.header("Range"))
                respond(original, 200, mapOf("Content-Type" to mime,
                    "Content-Length" to original.size.toString(), "Accept-Ranges" to "none"))
            }
            val downloader = createOriginalMediaDownloader(fake.http, 1024)
            try {
                val sink = Buffer()
                val info = downloader.download(OriginalMediaRequest("https://example.test/a.webm"), sink)
                assertContentEquals(original, sink.readByteArray()); assertEquals(mime, info.mimeType)
                assertEquals(1, gets)
            } finally { downloader.close(); fake.close() }
        }
    }

    @Test fun preservesBytesHeadersAndSignedQueryWithoutOwningAppClient(): Unit = runBlocking {
        val fake = fake {
            assertEquals(request.url, it.url)
            assertEquals("identity", it.header("Accept-Encoding"))
            assertEquals("https://example.test/thread/1", it.header("Referer"))
            respond(byteArrayOf(0, 1, 2, -1), 200,
                mapOf("Content-Type" to "image/png; charset=binary", "Content-Length" to "4", "ETag" to "v1"))
        }
        val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 16)
        try {
            val bytes = Buffer()
            val info = downloader.download(request.copy(headers = mapOf("Referer" to "https://example.test/thread/1")), bytes)
            assertContentEquals(byteArrayOf(0, 1, 2, -1), bytes.readByteArray())
            assertEquals(4, info.sizeBytes)
            assertEquals("image/png", info.mimeType)
            assertEquals("v1", info.etag)
            assertEquals(request.url, info.resolvedUrl)
        } finally { downloader.close(); fake.close() }
    }

    /** A request's own limit, just below, at and above it, with the length said by the headers and not. */
    @Test fun aRequestsOwnLimitStopsTheDownloadAndIsNotRetried(): Unit = runBlocking {
        for (declared in listOf(true, false)) for ((size, limit, taken) in listOf(Triple(3, 4L, true), Triple(4, 4L, true), Triple(5, 4L, false), Triple(5, null, true))) {
            val case = "size=$size limit=$limit declared=$declared"
            val body = ByteArray(size) { 1 }
            val fake = fake { respond(body, 200, if (declared) mapOf("Content-Length" to "$size") else emptyMap()) }
            val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 100)
            val sink = Buffer()
            try {
                val result = runCatching { downloader.download(request.copy(downloadLimitBytes = limit), sink) }
                if (taken) assertEquals(size.toLong(), result.getOrThrow().sizeBytes, case)
                else {
                    val failure = assertIs<OriginalMediaOverLimit>(result.exceptionOrNull(), case)
                    assertEquals(0, sink.size, "$case: nothing past the limit is written")
                    assertFalse(downloader.retryAfter(0, failure), case)
                }
            } finally { downloader.close(); fake.close() }
        }
    }

    @Test fun declaredAndUndeclaredOversizedBodiesAndTruncationAreRejected(): Unit = runBlocking {
        for ((body, declared) in listOf("12345" to "5", "12345" to null, "12" to "4", "12" to "invalid", "" to null)) {
            val fake = fake {
                respond(body, 200, if (declared == null) emptyMap() else mapOf("Content-Length" to declared))
            }
            val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 4)
            try { assertFailsWith<IOException> { downloader.download(request, Buffer()) } }
            finally { downloader.close(); fake.close() }
        }
    }

    @Test fun partialAndErrorResponsesAreNotTreatedAsOriginals(): Unit = runBlocking {
        for (status in listOf(206, 404, 503)) {
            val fake = fake { respond("error", status) }
            val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 128, waitBeforeRetry = { _, _ -> })
            try {
                val failure = assertFailsWith<HttpException> { downloader.download(request, Buffer()) }
                assertEquals(status, failure.response.code)
                assertEquals(status == 503, downloader.retryAfter(0, failure))
            } finally { downloader.close(); fake.close() }
        }
    }

    @Test fun cacheMissIsNeverRetried(): Unit = runBlocking {
        var waited = false
        val fake = fake { never("no request expected") }
        val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 128, waitBeforeRetry = { _, _ -> waited = true })
        try {
            assertFalse(downloader.retryAfter(0, OriginalMediaNotCached()))
            assertFalse(waited)
        } finally { downloader.close(); fake.close() }
    }

    @Test fun restrictedTransportRejectsScriptUrlsAndRangeRequests(): Unit = runBlocking {
        var sends = 0
        val fake = fake { sends++; respond("data") }
        val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 128)
        try {
            // On OkHttp the image policy refuses with ImageRedirectRejectedException (Ktor: ImageRequestRejected; 10-8).
            assertFailsWith<com.valoser.futacha.shared.network.http.ImageRedirectRejectedException> {
                downloader.download(request.copy(url = "https://example.test/post.php?fake=.png"), Buffer())
            }
            assertFailsWith<IllegalArgumentException> {
                downloader.download(request.copy(headers = mapOf("range" to "bytes=0-10")), Buffer())
            }
            assertEquals(0, sends)
        } finally { downloader.close(); fake.close() }
    }

    @Test fun noStoreResponseIsMarkedNonReusable(): Unit = runBlocking {
        val fake = fake { respond("data", 200, mapOf("Cache-Control" to "private, No-Store")) }
        val downloader = createOriginalMediaDownloader(fake.http, maxBytes = 128)
        try { assertFalse(downloader.download(request, Buffer()).cacheable) }
        finally { downloader.close(); fake.close() }
    }

    @Test fun originalKeysKeepRepresentationConditionsButIgnoreHeaderCaseAndOrder() {
        val first = request.copy(headers = linkedMapOf("Referer" to "thread", "Accept" to "image/png"))
        val second = request.copy(headers = linkedMapOf("accept" to "image/png", "referer" to "thread"), allowNetwork = false)
        assertEquals(first.cacheKey(), second.cacheKey())
        assertNotEquals(first.cacheKey(), first.copy(url = request.url.substringBefore('?')).cacheKey())
        assertNotEquals(first.cacheKey(), first.copy(headers = mapOf("Referer" to "different")).cacheKey())
        assertFailsWith<IllegalArgumentException> { request.copy(headers = mapOf("Accept" to "a", "accept" to "b")) }
    }
}
