package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.url.Parameters
import com.valoser.futacha.shared.network.url.parseQueryString
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CompatImageSearchTest {
    @Test
    fun referenceTargetListAndDefaultsMatchOldUi1810b() {
        assertEquals(13, ToshiakiImageSearchTarget.entries.size)
        assertEquals(
            listOf("lens.file", "ascii2d.url"),
            parseCompatImageSearchTargets(null).map { it.id }
        )
        val selected = setOf(
            ToshiakiImageSearchTarget.GOOGLE_URL,
            ToshiakiImageSearchTarget.IQDB_FILE,
            ToshiakiImageSearchTarget.BING_URL
        )
        assertEquals(
            "google.url|iqdb.file|bing.url",
            serializeCompatImageSearchTargets(selected)
        )
        assertEquals(selected.toList(), parseCompatImageSearchTargets("google.url|iqdb.file|bing.url"))
        assertEquals(
            listOf(
                ToshiakiImageSearchTarget.GOOGLE_FILE,
                ToshiakiImageSearchTarget.LENS_FILE,
                ToshiakiImageSearchTarget.IQDB_FILE,
                ToshiakiImageSearchTarget.SAUCENAO_FILE,
                ToshiakiImageSearchTarget.YANDEX_FILE
            ),
            toshiakiConfiguredFileSearchTargets(ToshiakiImageSearchTarget.entries)
        )
        assertTrue(
            requireNotNull(
                buildCompatImageSearchTargetUrl(
                    ToshiakiImageSearchTarget.BING_URL,
                    "https://may.2chan.net/b/src/a b.jpg"
                )
            ).contains("a%20b.jpg")
        )
        assertEquals(
            ToshiakiImageSearchTarget.entries.map { it.label },
            toshiakiImageSearchActionTargets(
                serializeCompatImageSearchTargets(ToshiakiImageSearchTarget.entries)
            ).map { it.label }
        )
        assertTrue(
            "Bing Visual Search (URL)" in toshiakiImageSearchActionTargets("bing.url").map { it.label }
        )
    }

    @Test
    fun ascii2dRequiresFirstUseRegistrationButAcceptsLegacyConfiguredEndpoint() {
        assertFalse(isCompatAscii2dRegistered(emptyMap()))
        assertFalse(
            isCompatAscii2dRegistered(
                mapOf(TOSHIAKI_ASCII2D_ENDPOINT_KEY to "https://evil.example/search")
            )
        )
        assertTrue(
            isCompatAscii2dRegistered(
                mapOf(TOSHIAKI_ASCII2D_ENDPOINT_KEY to DEFAULT_COMPAT_ASCII2D_ENDPOINT)
            )
        )
        assertTrue(
            isCompatAscii2dRegistered(
                mapOf(TOSHIAKI_ASCII2D_ENABLED_KEY to "ON")
            )
        )
    }

    @Test
    fun endpointValidationAllowsAscii2dOnly() {
        assertTrue(isValidCompatAscii2dEndpoint(DEFAULT_COMPAT_ASCII2D_ENDPOINT))
        assertTrue(isValidCompatAscii2dEndpoint("https://www.ascii2d.net/imagesearch/search"))
        assertFalse(isValidCompatAscii2dEndpoint("https://evil.example/ascii2d"))
        assertFalse(isValidCompatAscii2dEndpoint("javascript:alert(1)"))
    }

    @Test
    fun failedSearchWithAChangedEndpointSaysWhereToCorrectIt() {
        val failed = "二次元画像検索に失敗しました"
        // A valid host with a wrong path passes validation and fails every search.
        val mistaken = toshiakiAscii2dFailureMessage(failed, "https://ascii2d.net/wrong-path")
        assertTrue(mistaken.startsWith(failed))
        assertTrue(mistaken.endsWith(TOSHIAKI_ASCII2D_ENDPOINT_HINT))
        // The default endpoint failing is the service, not the setting.
        assertEquals(failed, toshiakiAscii2dFailureMessage(failed, " $DEFAULT_COMPAT_ASCII2D_ENDPOINT "))
    }

    @Test
    fun customSearchEnginesSerializeInStableOrderAndBuildPublicUrls() {
        val selected = setOf(
            ToshiakiImageSearchEngine.YANDEX,
            ToshiakiImageSearchEngine.TINEYE,
            ToshiakiImageSearchEngine.IQDB
        )
        assertEquals(
            "TinEye Search|IQDB Search|Yandex画像検索",
            serializeCompatImageSearchEngines(selected)
        )
        assertEquals(
            listOf(
                ToshiakiImageSearchEngine.TINEYE,
                ToshiakiImageSearchEngine.IQDB,
                ToshiakiImageSearchEngine.YANDEX
            ),
            parseCompatImageSearchEngines("Yandex画像検索|TinEye Search|IQDB Search")
        )
        assertEquals(
            "https://tineye.com/search/?url=https%3A%2F%2Fmay.2chan.net%2Fb%2Fsrc%2Fa.jpg",
            buildCompatImageSearchEngineUrl(
                ToshiakiImageSearchEngine.TINEYE,
                "https://may.2chan.net/b/src/a.jpg"
            )
        )
    }

    @Test
    fun everyConfiguredProviderUsesHttpsAndEncodedPublicImageUrl() {
        val imageUrl = "https://may.2chan.net/b/src/a b.jpg?x=1&y=2"
        val expectedHosts = mapOf(
            ToshiakiImageSearchEngine.TINEYE to "tineye.com",
            ToshiakiImageSearchEngine.IQDB to "iqdb.org",
            ToshiakiImageSearchEngine.SAUCENAO to "saucenao.com",
            ToshiakiImageSearchEngine.YANDEX to "yandex.com"
        )
        expectedHosts.forEach { (engine, host) ->
            val result = requireNotNull(buildCompatImageSearchEngineUrl(engine, imageUrl))
            assertTrue(result.startsWith("https://$host/"))
            assertTrue(result.contains("a%20b.jpg"))
            assertTrue(result.contains("%26y%3D2"))
        }
    }

    @Test
    fun customProviderRejectsLocalOrNonHttpImageUrls() {
        ToshiakiImageSearchEngine.entries.forEach { engine ->
            assertEquals(null, buildCompatImageSearchEngineUrl(engine, "file:///tmp/a.jpg"))
            assertEquals(null, buildCompatImageSearchEngineUrl(engine, "javascript:alert(1)"))
            assertEquals(null, buildCompatImageSearchEngineUrl(engine, "https://user:pass@evil.example/a.jpg"))
        }
    }

    @Test
    fun referenceGoogleImageSearchAndMediaRestrictionsMatchLegacyViewer() {
        assertEquals(
            "https://www.google.com/searchbyimage?hl=ja&safe=off&client=chrome&image_url=https%3A%2F%2Fmay.2chan.net%2Fb%2Fsrc%2Fa.jpg",
            buildCompatGoogleImageSearchUrl("https://may.2chan.net/b/src/a.jpg")
        )
        assertEquals(
            "https://lens.google.com/uploadbyurl?url=https%3A%2F%2Fmay.2chan.net%2Fb%2Fsrc%2Fa.jpg",
            buildCompatGoogleLensUrl("https://may.2chan.net/b/src/a.jpg")
        )
        val encodedImageUrl = "https://may.2chan.net/b/src/a.jpg?x=1&y=2"
        assertTrue(requireNotNull(buildCompatGoogleLensUrl(encodedImageUrl)).contains("%26y%3D2"))
        assertEquals(null, buildCompatGoogleImageSearchUrl("file:///tmp/a.jpg"))
        assertEquals(null, buildCompatGoogleLensUrl("file:///tmp/a.jpg"))
        assertTrue(isCompatImageSearchableMediaUrl("https://may.2chan.net/b/src/a.jpg"))
        assertTrue(isCompatImageSearchableMediaUrl("https://may.2chan.net/b/src/a.gif"))
        assertFalse(isCompatImageSearchableMediaUrl("https://may.2chan.net/b/src/a.webm"))
        assertFalse(isCompatImageSearchableMediaUrl("https://may.2chan.net/b/src/a.mp4"))
        assertFalse(
            isCompatImageSearchableMediaUrl(
                "https://may.2chan.net/b/src/a.gif",
                allowGif = false
            )
        )
    }

    @Test
    fun googleLensFileSearchUploadsEncodedImageAndAcceptsTrustedRedirect() = runBlocking {
        var getCount = 0
        var postPath = ""
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    if (request.encodedPath == "/b/src/example.jpg") {
                        getCount += 1
                        respond(
                            byteArrayOf(1, 2, 3),
                            status = 200,
                            headers = mapOf("Content-Type" to "image/jpeg", "Content-Length" to "3")
                        )
                    } else {
                        postPath = request.url
                        respond(
                            "",
                            status = 302,
                            headers = mapOf("Location" to "https://lens.google.com/search?p=abc")
                        )
                    }
                }

        assertEquals(
            "https://lens.google.com/search?p=abc",
            searchCompatGoogleLensFile(
                client.http,
                "https://may.2chan.net/b/src/example.jpg",
                nowEpochMillis = 1234L
            ).getOrThrow()
        )
        assertEquals(1, getCount)
        assertTrue(postPath.contains("/v3/upload"))
        assertTrue(postPath.contains("ep=cntpubb"))
    }

    @Test
    fun iqdbAndSauceNaoFileTargetsUploadMultipartAndKeepProviderHtml() = runBlocking {
        suspend fun search(target: ToshiakiImageSearchTarget): ToshiakiImageSearchResult.InlineHtml {
            var uploadUrl = ""
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                        if (request.host == "may.2chan.net") {
                            respond(
                                byteArrayOf(1, 2, 3),
                                status = 200,
                                headers = mapOf("Content-Type" to "image/jpeg")
                            )
                        } else {
                            uploadUrl = request.url
                            respond(
                                "<html><a href=\"/result/1\">result</a></html>",
                                status = 200,
                                headers = mapOf("Content-Type" to "text/html")
                            )
                        }
                    }
            val result = searchCompatImageFileTarget(
                client.http,
                target,
                "https://may.2chan.net/b/src/example.jpg"
            ).getOrThrow() as? ToshiakiImageSearchResult.InlineHtml
            assertNotNull(result)
            assertTrue(result.html.contains("/result/1"))
            assertTrue(uploadUrl.startsWith(if (target == ToshiakiImageSearchTarget.IQDB_FILE) {
                "https://iqdb.org/"
            } else {
                "https://saucenao.com/search.php"
            }))
            return result
        }

        assertEquals("https://iqdb.org/", search(ToshiakiImageSearchTarget.IQDB_FILE).baseUrl)
        assertEquals("https://saucenao.com/", search(ToshiakiImageSearchTarget.SAUCENAO_FILE).baseUrl)
    }

    @Test
    fun yandexFileTargetBuildsResultUrlFromBoundedJson() = runBlocking {
        var yandexRequestBodySeen = false
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    if (request.host == "may.2chan.net") {
                        respond(
                            byteArrayOf(4, 5, 6),
                            status = 200,
                            headers = mapOf("Content-Type" to "image/png")
                        )
                    } else {
                        yandexRequestBodySeen = true
                        assertEquals("yandex.com", request.host)
                        assertEquals("https://yandex.com", request.header("Origin"))
                        respond(
                            """{"cbir_id":"cbir 123","url":"https://may.2chan.net/b/src/a b.png"}""",
                            status = 200,
                            headers = mapOf("Content-Type" to "application/json")
                        )
                    }
                }

        val result = searchCompatImageFileTarget(
            client.http,
            ToshiakiImageSearchTarget.YANDEX_FILE,
            "https://may.2chan.net/b/src/example.png"
        ).getOrThrow() as? ToshiakiImageSearchResult.RemoteUrl

        assertNotNull(result)
        assertTrue(yandexRequestBodySeen)
        assertEquals("Yandex画像検索", result.title)
        assertTrue(result.url.startsWith("https://yandex.com/images/search?"))
        assertTrue(result.url.contains("cbir_id=cbir+123") || result.url.contains("cbir_id=cbir%20123"))
        assertTrue(result.url.contains("a+b.png") || result.url.contains("a%20b.png"))
    }

    @Test
    fun searchPostsExistingMediaUriAndExtractsRelativeResult() = runBlocking {
        var requestBody: Parameters? = null
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    requestBody = decodeForm(request)
                    respond(
                        "<a href=\"/search/color/abc123\">result</a>",
                        status = 200,
                        headers = mapOf("Content-Type" to "text/html")
                    )
                }

        val result = searchCompatAscii2d(
            client.http,
            DEFAULT_COMPAT_ASCII2D_ENDPOINT,
            "https://may.2chan.net/b/src/example.jpg"
        ).getOrThrow()

        assertEquals("https://ascii2d.net/search/color/abc123", result)
        assertEquals("https://may.2chan.net/b/src/example.jpg", requestBody?.get("uri"))
    }

    @Test
    fun searchAcceptsProviderRedirectButRejectsUntrustedResult() = runBlocking {
        val trusted = FakeHttp(HttpStack.OkHttp) {
                    respond(
                        "",
                        status = 302,
                        headers = mapOf("Location" to "https://ascii2d.net/search/bovw/xyz")
                    )
                }
        assertEquals(
            "https://ascii2d.net/search/bovw/xyz",
            searchCompatAscii2d(
                trusted.http,
                DEFAULT_COMPAT_ASCII2D_ENDPOINT,
                "https://img.2chan.net/b/src/example.png"
            ).getOrThrow()
        )

        val untrusted = FakeHttp(HttpStack.OkHttp) {
                    respond(
                        "",
                        status = 302,
                        headers = mapOf("Location" to "https://evil.example/result")
                    )
                }
        assertTrue(
            searchCompatAscii2d(
                untrusted.http,
                DEFAULT_COMPAT_ASCII2D_ENDPOINT,
                "https://img.2chan.net/b/src/example.png"
            ).isFailure
        )
    }

    private fun decodeForm(request: FakeRequest): Parameters =
        parseQueryString(request.bodyText)
}
