package com.valoser.futacha.shared.media.analysis

import com.valoser.futacha.shared.download.assetDownloadFake
import com.valoser.futacha.shared.network.http.testing.BothStacksTest
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.*

private typealias Handler = suspend FakeHttpScope.(FakeRequest) -> FakeResponse

class ModelDownloadTransportTest(stack: HttpStack) : BothStacksTest(stack) {
    @Test fun resumeUsesValidatedRangeAndOnlyAppendsRemainingBytes() = runBlocking {
        using(handler = { request ->
            assertEquals("bytes=2-", request.header("Range"))
            respond("del", 206, mapOf("Content-Range" to "bytes 2-4/5", "Content-Length" to "3"))
        }) { downloader ->
            val sink = Buffer().writeUtf8("mo")
            downloader.resumeDownload(spec, sink, 2L)
            assertEquals("model", sink.readUtf8())
        }
        using(handler = { respond("wrong", 206, mapOf("Content-Range" to "bytes 0-4/5")) }) { downloader ->
            val sink = Buffer().writeUtf8("mo")
            assertFails { downloader.resumeDownload(spec, sink, 2L) }
            assertEquals("mo", sink.readUtf8())
        }
    }

    @Test fun resumedResponsesThatCannotContinueThePartialRequestARestart() = runBlocking {
        for (response in listOf<Handler>(
            { respond("", 416, mapOf("Content-Range" to "bytes */5")) },
            { respond("del", 206, mapOf("Content-Range" to "bytes 2-4/9")) },
            { respond("del", 206, mapOf("Content-Range" to "bytes 2-4/5", "Content-Length" to "4")) },
            { respond("del", 206, mapOf("Content-Range" to "bytes 2-4/5", "Content-Encoding" to "gzip")) }
        )) {
            using(handler = response) { downloader ->
                val sink = Buffer().writeUtf8("mo")
                assertFailsWith<ModelResumeUnavailableException> { downloader.resumeDownload(spec, sink, 2L) }
                assertEquals("mo", sink.readUtf8())
            }
        }
        // Transient server failures keep the partial for a later resume.
        using(handler = { respond("", 503) }) { downloader ->
            val failure = assertFails { downloader.resumeDownload(spec, Buffer(), 2L) }
            assertFalse(failure is ModelResumeUnavailableException)
        }
    }

    private val spec = ModelDistribution("https://model.test/model", 5, "model".encodeUtf8().sha256().hex())
    private suspend fun using(handler: Handler, block: suspend (HttpModelDownloader) -> Unit) {
        assetDownloadFake(stack, handler).use { fake -> HttpModelDownloader(fake.http).use { block(it) } }
    }

    @Test fun redirectsDoNotCarryCredentialsCookiesOrMediaAndUnknownLengthIsBounded() = runBlocking {
        val requests = mutableListOf<String>()
        using(handler = { request ->
            requests += request.url
            assertEquals("GET", request.method)
            for (header in listOf("Cookie", "Authorization", "Proxy-Authorization", "Referer")) {
                assertNull(request.header(header))
            }
            assertEquals("identity", request.header("Accept-Encoding"))
            when (requests.size) {
                1 -> respondHeaders("", 302, listOf("Location" to "/redirect", "Set-Cookie" to "session=private"))
                2 -> respond("", 307, mapOf("Location" to "https://cdn.test/file"))
                else -> respond("model")
            }
        }) { downloader ->
            val sink = Buffer(); downloader.download(spec, sink)
            assertEquals("model", sink.readUtf8())
            assertEquals(listOf("https://model.test/model", "https://model.test/redirect", "https://cdn.test/file"), requests)
        }
    }

    @Test fun refusesHttpDowngradeAndEmbeddedCredentialsBeforeFollowing() = runBlocking {
        for (target in listOf("http://model.test/file", "https://user:password@model.test/file")) {
            var requests = 0
            using(handler = { requests++; respond("", 302, mapOf("Location" to target)) }) { downloader ->
                assertFails { downloader.download(spec, Buffer()) }
                assertEquals(1, requests)
            }
        }
    }

    @Test fun rejectsUnexpectedStatusEncodingTruncationAndSizeWithoutRetry() = runBlocking {
        data class Response(val text: String = "model", val status: Int = 200, val headers: Map<String, String> = emptyMap())
        for (response in listOf(
            Response(status = 500), Response(status = 206),
            Response(headers = mapOf("Content-Length" to "-1")),
            Response(headers = mapOf("Content-Length" to "6")),
            Response(headers = mapOf("Content-Encoding" to "gzip")),
            Response(text = "part"), Response(text = "model extra")
        )) {
            var requests = 0
            using(handler = { requests++; respond(response.text, response.status, response.headers) }) { downloader ->
                assertFails { downloader.download(spec, Buffer()) }; assertEquals(1, requests)
            }
        }
    }

    @Test fun redirectsAreLimitedAndMissingLocationIsRejected() = runBlocking {
        var requests = 0
        using(handler = { requests++; respond("", 302, mapOf("Location" to "/again")) }) { downloader ->
            assertFails { downloader.download(spec, Buffer()) }; assertEquals(6, requests)
        }
        using(handler = { respond("", 302) }) { downloader ->
            assertFails { downloader.download(spec, Buffer()) }
        }
    }
}
