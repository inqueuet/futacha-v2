package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.get
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.net.InetAddress
import kotlin.test.*

class HttpClientRedirectCookieTest {
    @Test fun redirectSavesIntermediateCookiesAndDoesNotForwardThemToAnotherHost() = runBlocking {
        var destinationCookie: String? = "not reached"
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/start" -> MockResponse.Builder().code(302)
                    .addHeader("Location", "http://localhost:${server.port}/destination")
                    .addHeader("Set-Cookie", "redirect_cookie=kept; Path=/")
                    .build()
                "/destination" -> {
                    destinationCookie = request.headers["Cookie"]
                    MockResponse.Builder().code(200).body("ok").build()
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val storage = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")
        val http = createFutabaHttpClients(null, storage, createRootOkHttpClient()).http
        try {
            assertEquals("ok", http.get("http://127.0.0.1:${server.port}/start", listOf("Cookie" to "explicit=private")) {
                it.body.readUtf8()
            })
            assertNull(destinationCookie)
            assertTrue(storage.listCookies().any { it.name == "redirect_cookie" && it.value == "kept" })
        } finally { server.close() }
    }
}
