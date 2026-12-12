package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.url.Parameters
import com.valoser.futacha.shared.network.url.parseQueryString
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompatExternalArchiveLinksTest {
    @Test
    fun existingTsumanneEntryIsOpenedWithoutPostingDuplicate() = runBlocking {
        val requests = mutableListOf<String>()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    requests += "${request.method} ${request.encodedPath}"
                    assertEquals("https://tsumanne.net/my/", request.header("Referer"))
                    assertEquals(
                        "https://may.2chan.net/b/res/123.htm",
                        request.queryParameter("w")
                    )
                    assertEquals("URL", request.queryParameter("sbmt"))
                    assertEquals("json", request.queryParameter("format"))
                    respond(
                        "{\"success\":true,\"logs\":[{\"path\":\"data/2026/08/09/123/\"}]}",
                        200,
                        mapOf("Content-Type" to "application/json")
                    )
        }

        try {
            val result = registerCompatTsumanne(
                client.http,
                "https://may.2chan.net/b/res/123.htm",
                "タイトル"
            )
            assertEquals("https://tsumanne.net/data/2026/08/09/123/", result.getOrThrow())
            assertEquals(listOf("GET /my/indexes.php"), requests)
        } finally {
            client.close()
        }
    }

    @Test
    fun unregisteredTsumanneEntryUsesReferenceFormAndReturnsBoard() = runBlocking {
        val requests = mutableListOf<String>()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    requests += "${request.method} ${request.encodedPath}"
                    when (request.encodedPath) {
                        "/si/indexes.php" -> respond(
                            "{\"success\":true,\"logs\":[]}",
                            200,
                            mapOf("Content-Type" to "application/json")
                        )
                        "/si/input.php" -> {
                            assertEquals("POST", request.method)
                            assertEquals("https://tsumanne.net/si/", request.header("Referer"))
                            check(request.header("Content-Type").orEmpty().startsWith("application/x-www-form-urlencoded")) {
                                "expected form body, got ${request.header("Content-Type")}"
                            }
                            val form: Parameters = parseQueryString(request.bodyText)
                            assertEquals("https://img.2chan.net/b/res/456.htm", form["url"])
                            assertEquals("タイトル", form["category"])
                            assertEquals("追加", form["sbmt"])
                            respond("registered", 200, emptyMap())
                        }
                        else -> error("unexpected URL: ${request.url}")
                    }
        }

        try {
            val result = registerCompatTsumanne(
                client.http,
                "https://img.2chan.net/b/res/456.htm",
                "タイトル\n本文"
            )
            assertEquals("https://tsumanne.net/si/", result.getOrThrow())
            assertEquals(
                listOf("GET /si/indexes.php", "POST /si/input.php"),
                requests
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun tsumanneRejectsUnsupportedBoardsBeforeNetworkAccess() = runBlocking {
        var requested = false
        val client = FakeHttp(HttpStack.OkHttp) {
                    requested = true
                    error("network must not be used")
        }

        try {
            val result = registerCompatTsumanne(
                client.http,
                "https://dec.2chan.net/1/res/789.htm",
                "タイトル"
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("mayかimg"))
            assertTrue(!requested)
        } finally {
            client.close()
        }
    }
}
