package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchResult
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.test.*
import com.valoser.futacha.shared.ui.board.thread.searchThreadImage
import com.valoser.futacha.shared.ui.board.thread.threadImageSearchTargets

class ThreadImageSearchTest {
    private val imageUrl = "https://may.2chan.net/b/src/a b.png"

    @Test fun searchesOriginalUrlAndExcludesLocalFilesVideosAndAscii2dGif() = runBlocking<Unit> {
        val result = searchThreadImage(null, imageUrl, ToshiakiImageSearchTarget.LENS_URL).getOrThrow()
        assertEquals(
            "https://lens.google.com/uploadbyurl?url=https%3A%2F%2Fmay.2chan.net%2Fb%2Fsrc%2Fa%20b.png",
            assertIs<ToshiakiImageSearchResult.RemoteUrl>(result).url
        )
        assertEquals(13, threadImageSearchTargets(imageUrl).size)
        listOf("file:///private/photo.png", "content://photos/1.png", "https://may.2chan.net/b/src/1.webm").forEach {
            assertTrue(threadImageSearchTargets(it).isEmpty())
            assertTrue(searchThreadImage(null, it, ToshiakiImageSearchTarget.LENS_URL).isFailure)
        }
        assertFalse(ToshiakiImageSearchTarget.ASCII2D_URL in threadImageSearchTargets("https://may.2chan.net/b/src/1.gif"))
    }

    @Test fun fileAndAscii2dSearchUseExistingProvidersAndReturnInlineOrRemoteResults() = runBlocking<Unit> {
        val hosts = mutableListOf<String>()
        // The plain OkHttp fake does not follow redirects (the old client's followRedirects = false).
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            hosts += request.host
            when (request.host) {
                "may.2chan.net" -> respond(byteArrayOf(1, 2, 3), headers = mapOf("Content-Type" to "image/png"))
                "iqdb.org" -> respond("<html><body>Image match</body></html>")
                "ascii2d.net" -> respond("", 302, mapOf("Location" to "/search/abc123"))
                else -> error("Unexpected request")
            }
        }
        try {
            assertIs<ToshiakiImageSearchResult.InlineHtml>(
                searchThreadImage(client.http, imageUrl, ToshiakiImageSearchTarget.IQDB_FILE).getOrThrow()
            )
            assertEquals("https://ascii2d.net/search/abc123", assertIs<ToshiakiImageSearchResult.RemoteUrl>(
                searchThreadImage(client.http, imageUrl, ToshiakiImageSearchTarget.ASCII2D_URL).getOrThrow()
            ).url)
            assertEquals(listOf("may.2chan.net", "iqdb.org", "ascii2d.net"), hosts)
        } finally { client.close() }
    }

    @Test fun failedImageAcquisitionDoesNotUploadAndCancellationPropagates() = runBlocking<Unit> {
        var requests = 0
        val failed = FakeHttp(HttpStack.OkHttp) { requests++; respond("missing", 404) }
        // A CancellationException thrown on OkHttp's thread does not reach the caller as a cancellation (OkHttp turns
        // it into an IOException), so the request cancels the calling coroutine instead: the same "closed while
        // the request was in flight" case.
        lateinit var caller: Job
        val cancelled = FakeHttp(HttpStack.OkHttp) { caller.cancel(CancellationException("closed")); respond("closed") }
        try {
            assertTrue(searchThreadImage(failed.http, imageUrl, ToshiakiImageSearchTarget.LENS_FILE).isFailure)
            assertEquals(1, requests)
            assertFailsWith<CancellationException> {
                coroutineScope {
                    caller = coroutineContext.job
                    searchThreadImage(cancelled.http, imageUrl, ToshiakiImageSearchTarget.LENS_FILE)
                }
            }
        } finally { failed.close(); cancelled.close() }
    }

    @Test fun providerTimeoutReturnsAnErrorInsteadOfLeavingSearchPending() = runBlocking<Unit> {
        // 10-9: the timeout is raised by the transport call itself (as MockEngine's handler raised it in the caller's
        // coroutine); an OkHttp-thread fake would turn it into an IOException, so the port is a direct stub.
        val client = object : com.valoser.futacha.shared.network.http.FutachaHttp {
            override suspend fun <T> execute(
                request: com.valoser.futacha.shared.network.http.HttpRequestSpec,
                block: suspend (com.valoser.futacha.shared.network.http.HttpResponseView) -> T,
            ): T = withTimeout(1) { delay(100); error("unreachable") }
        }
        val error = searchThreadImage(client, imageUrl, ToshiakiImageSearchTarget.LENS_FILE).exceptionOrNull()
        // The provider now reports its own timeout; either message must surface instead of a pending search.
        assertTrue(error?.message.orEmpty().contains("タイムアウトしました"), error?.message)
    }
}
