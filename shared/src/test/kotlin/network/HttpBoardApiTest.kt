package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.url.Parameters
import com.valoser.futacha.shared.network.url.parseQueryString
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpBoardApiTest {
    private val fakes = mutableListOf<FakeHttp>()

    @AfterTest fun closeFakes() = fakes.forEach { it.close() }

    @Test
    fun fetchThread_recoversFromClosedConnectionWithoutManualReload() = runBlocking {
        var attempts = 0
        val api = createApi {
            attempts += 1
            if (attempts == 1) throw IOException("unexpected end of stream")
            htmlResponse("<html><body>loaded automatically</body></html>")
        }

        try {
            val html = api.fetchThreadByUrl("https://may.2chan.net/b/res/123.htm")

            assertTrue(html.contains("loaded automatically"))
            assertEquals(2, attempts)
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchThreadIfModified_sendsValidatorsAndReportsNotModified() = runBlocking {
        val requests = mutableListOf<FakeRequest>()
        val api = createApi { request ->
            requests += request
            if (request.header("If-None-Match") == "\"v1\"") {
                respond("", 304)
            } else {
                respond(
                    body = "<html><body>page</body></html>",
                    status = 200,
                    headers = mapOf(
                        "Content-Type" to "text/html; charset=UTF-8",
                        "ETag" to "\"v1\"",
                        "Last-Modified" to "Wed, 23 Sep 2026 10:00:00 GMT"
                    )
                )
            }
        }

        try {
            val first = api.fetchThreadIfModified("https://may.2chan.net/b/", "123", validators = null)
            first as ConditionalTextFetchResult.Modified
            assertTrue(first.body.contains("page"))
            assertEquals(
                HttpConditionalValidators(etag = "\"v1\"", lastModified = "Wed, 23 Sep 2026 10:00:00 GMT"),
                first.validators
            )
            assertEquals(null, requests.single().header("If-None-Match"))

            val second = api.fetchThreadIfModified("https://may.2chan.net/b/", "123", first.validators)

            assertEquals(ConditionalTextFetchResult.NotModified, second)
            // An ETag wins; the second-granular date is not sent alongside it.
            assertEquals(null, requests.last().header("If-Modified-Since"))
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchThreadIfModified_treatsUnrequested304AsAnError(): Unit = runBlocking {
        val api = createApi { respond("", 304) }
        try {
            assertFailsWith<NetworkException> {
                api.fetchThreadIfModified("https://may.2chan.net/b/", "123", validators = null)
            }
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchThread_acceptsImageHeavyResponseBeyondLegacyFiveMiBLimit() = runBlocking {
        val prefix = "<html><body>"
        val suffix = "</body></html>"
        val payload = prefix + "x".repeat(6 * 1024 * 1024) + suffix
        val api = createApi { htmlResponse(payload) }

        try {
            val html = api.fetchThread("https://may.2chan.net/b/", "123")

            assertEquals(payload.length, html.length)
            assertTrue(html.startsWith(prefix))
            assertTrue(html.endsWith(suffix))
        } finally {
            api.close()
        }
    }

    /**
     * One HEAD request tells a thread: 2xx is there, 404 and 410 gone, and any other answer (a redirect, 429, 5xx) or a
     * failure tells nothing. A busy server used to read as "not there", and the catalog recorded threads as deleted.
     */
    @Test
    fun probeThreadUsesHeadAndTellsGoneOnlyOn404And410() = runBlocking {
        val requests = mutableListOf<FakeRequest>()
        val answers = mapOf(200 to ThreadPresence.ALIVE, 204 to ThreadPresence.ALIVE, 301 to ThreadPresence.UNKNOWN,
            404 to ThreadPresence.GONE, 410 to ThreadPresence.GONE, 429 to ThreadPresence.UNKNOWN,
            500 to ThreadPresence.UNKNOWN, 503 to ThreadPresence.UNKNOWN)
        val api = createApi { request ->
            requests += request
            val status = request.encodedPath.substringAfterLast('/').substringBefore('.').toInt()
            if (status == 999) error("connection lost")
            htmlResponse("", status)
        }
        try {
            answers.forEach { (status, presence) ->
                assertEquals(presence, api.probeThread("https://may.2chan.net/b/res/$status.htm"), "$status")
            }
            assertEquals(ThreadPresence.UNKNOWN, api.probeThread("https://may.2chan.net/b/res/999.htm"), "a failure")
            assertTrue(requests.all { it.method == "HEAD" })
            assertTrue(requests.all { it.header("Referer") == "https://may.2chan.net/b/res/" })
        } finally {
            api.close()
        }
    }

    @Test
    fun boundedResponseReader_rejectsOversizedBodyWithoutContentLength() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) {
            respondStream(
                okio.Buffer().write(ByteArray(1_025) { 1 }),
                status = 200,
                headers = mapOf("Content-Type" to "application/octet-stream")
            )
        }
        try {
            client.http.get("https://example.com/unbounded") { response ->
                assertFailsWith<NetworkException> {
                    readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, maxBytes = 1_024)
                }
            }
        } finally {
            client.close()
        }
        Unit
    }

    @Test
    fun createThread_extractsThreadIdFromHtmlResponse() = runBlocking {
        val requests = mutableListOf<FakeRequest>()
        val api = createApi { request ->
            requests += request
            when {
                request.encodedPath.endsWith("/futaba.htm") -> htmlResponse(
                    """<form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input name="hash" value="server-hash"><input name="ptua" value="123"><input type="hidden" name="chrenc" value="UTF-8"></form>"""
                )

                request.url.contains("futaba.php?guid=on") -> htmlResponse(
                    """<html><body>書き込みました。<a href="res/123456.htm">jump</a></body></html>"""
                )

                else -> error("Unexpected request: ${request.url}")
            }
        }

        try {
            val threadId = api.createThread(
                board = "https://www.2chan.net/b/",
                name = "name",
                email = "",
                subject = "subject",
                comment = "comment",
                password = "1234",
                attachment = null,
                textOnly = true
            )

            assertEquals("123456", threadId)
            assertEquals(2, requests.size)
            assertEquals(
                "https://www.2chan.net/b/futaba.htm",
                requests.last().header("Referer")
            )
        } finally {
            api.close()
        }
    }

    @Test
    fun replyToThread_reusesCachedPostingConfig_andReturnsThisNo() = runBlocking {
        val requests = mutableListOf<FakeRequest>()
        var postingConfigFetchCount = 0
        val api = createApi { request ->
            requests += request
            when {
                request.encodedPath.endsWith("/futaba.htm") -> {
                    postingConfigFetchCount += 1
                    htmlResponse("""<form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input name="hash" value="server-hash"><input name="ptua" value="123"><input type="hidden" name="chrenc" value="UTF-8"></form>""")
                }

                request.url.contains("futaba.php?guid=on") && request.header("Referer") == "https://www.2chan.net/b/futaba.htm" ->
                    htmlResponse("""<html><body><meta http-equiv="refresh" content="0;URL=res/777.htm"></body></html>""")

                request.encodedPath.endsWith("/res/777.htm") -> {
                    postingConfigFetchCount += 1
                    htmlResponse("""<form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input name="hash" value="server-hash"><input name="ptua" value="123"><input type="hidden" name="chrenc" value="UTF-8"></form>""")
                }

                request.url.contains("futaba.php?guid=on") && request.header("Referer") == "https://www.2chan.net/b/res/777.htm" ->
                    jsonResponse("""{"status":"ok","thisno":888}""")

                else -> error("Unexpected request: ${request.url} headers=${request.headers}")
            }
        }

        try {
            val createdThreadId = api.createThread(
                board = "https://www.2chan.net/b/",
                name = "",
                email = "",
                subject = "",
                comment = "create",
                password = "1234",
                attachment = null,
                textOnly = true
            )
            val thisNo = api.replyToThread(
                board = "https://www.2chan.net/b/",
                threadId = "777",
                name = "",
                email = "",
                subject = "",
                comment = "reply",
                password = "1234",
                attachment = null,
                textOnly = true
            )

            assertEquals("777", createdThreadId)
            assertEquals("888", thisNo)
            assertEquals(2, postingConfigFetchCount)
        } finally {
            api.close()
        }
    }

    @Test
    fun replyToThread_refetchesDynamicPostingHash() = runBlocking {
        var postingConfigFetchCount = 0
        val api = createApi { request ->
            when {
                request.encodedPath.endsWith("/res/777.htm") -> {
                    postingConfigFetchCount += 1
                    htmlResponse(
                        """
                            <form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input type="hidden" name="chrenc" value="UTF-8">
                            <input type="hidden" name="hash" value="server-hash-$postingConfigFetchCount">
                            <input type="hidden" name="ptua" value="server-ptua-$postingConfigFetchCount"></form>
                        """.trimIndent()
                    )
                }

                request.url.contains("futaba.php?guid=on") &&
                    request.header("Referer") == "https://www.2chan.net/b/res/777.htm" ->
                    jsonResponse("""{"status":"ok","thisno":888}""")

                else -> error("Unexpected request: ${request.url} headers=${request.headers}")
            }
        }

        try {
            api.replyToThread(
                board = "https://www.2chan.net/b/",
                threadId = "777",
                name = "",
                email = "",
                subject = "",
                comment = "reply1",
                password = "1234",
                attachment = null,
                textOnly = true
            )
            api.replyToThread(
                board = "https://www.2chan.net/b/",
                threadId = "777",
                name = "",
                email = "",
                subject = "",
                comment = "reply2",
                password = "1234",
                attachment = null,
                textOnly = true
            )

            assertEquals(2, postingConfigFetchCount)
        } finally {
            api.close()
        }
    }

    @Test
    fun createThread_includesHttpStatusAndSummaryWhenServerReturnsFailureStatus() = runBlocking {
        val api = createApi { request ->
            when {
                request.encodedPath.endsWith("/futaba.htm") ->
                    htmlResponse("""<form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input name="hash" value="server-hash"><input name="ptua" value="123"><input type="hidden" name="chrenc" value="UTF-8"></form>""")

                request.url.contains("futaba.php?guid=on") ->
                    htmlResponse(
                        body = """
                            サーバーが混雑しています
                            しばらくしてからやり直してください
                        """.trimIndent(),
                        status = 500
                    )

                else -> error("Unexpected request: ${request.url}")
            }
        }

        try {
            val error = assertFailsWith<NetworkException> {
                api.createThread(
                    board = "https://www.2chan.net/b/",
                    name = "",
                    email = "",
                    subject = "",
                    comment = "comment",
                    password = "1234",
                    attachment = null,
                    textOnly = true
                )
            }

            assertTrue(error.message!!.contains("HTTP 500"))
            assertTrue(error.message!!.contains("サーバーが混雑しています"))
        } finally {
            api.close()
        }
    }

    @Test
    fun replyToThread_throwsParsedServerErrorFromSuccessfulHttpResponse() = runBlocking {
        val api = createApi { request ->
            when {
                request.encodedPath.endsWith("/res/777.htm") ->
                    htmlResponse("""<form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input name="hash" value="server-hash"><input name="ptua" value="123"><input type="hidden" name="chrenc" value="UTF-8"></form>""")

                request.url.contains("futaba.php?guid=on") ->
                    htmlResponse("""<html><body><b>規制中です</b></body></html>""")

                else -> error("Unexpected request: ${request.url}")
            }
        }

        try {
            val error = assertFailsWith<NetworkException> {
                api.replyToThread(
                    board = "https://www.2chan.net/b/",
                    threadId = "777",
                    name = "",
                    email = "",
                    subject = "",
                    comment = "reply",
                    password = "1234",
                    attachment = null,
                    textOnly = true
                )
            }

            assertTrue(error.message!!.contains("返信に失敗しました"))
            assertTrue(error.message!!.contains("規制中"))
        } finally {
            api.close()
        }
    }

    @Test
    fun replyToThread_appendsCookieRecoveryGuidanceWhenCookieResetLooksRequired() = runBlocking {
        val api = createApi { request ->
            when {
                request.encodedPath.endsWith("/res/777.htm") ->
                    htmlResponse("""<form id="fm"><input name="resto" value="777"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="mode" value="regist"><input name="hash" value="server-hash"><input name="ptua" value="123"><input type="hidden" name="chrenc" value="UTF-8"></form>""")

                request.url.contains("futaba.php?guid=on") ->
                    htmlResponse("""posttime の期限切れです""")

                else -> error("Unexpected request: ${request.url}")
            }
        }

        try {
            val error = assertFailsWith<NetworkException> {
                api.replyToThread(
                    board = "https://www.2chan.net/b/",
                    threadId = "777",
                    name = "",
                    email = "",
                    subject = "",
                    comment = "reply",
                    password = "1234",
                    attachment = null,
                    textOnly = true
                )
            }

            assertTrue(error.message!!.contains("posttime の期限切れです"))
            assertTrue(error.message!!.contains("今回の投稿試行で投稿用 Cookie が保存された可能性"))
            assertTrue(error.message!!.contains("Cookie を保持したままもう一度投稿"))
        } finally {
            api.close()
        }
    }

    @Test
    fun requestDeletion_sendsExpectedFormParametersAndReferer() = runBlocking {
        lateinit var capturedRequest: FakeRequest
        val api = createApi { request ->
            capturedRequest = request
            htmlResponse("ok")
        }

        try {
            api.requestDeletion(
                board = "https://may.2chan.net/b/",
                threadId = "777",
                postId = "123",
                reasonCode = "110"
            )

            val form = decodeFormBody(capturedRequest)
            assertEquals("https://may.2chan.net/del.php", capturedRequest.url)
            assertEquals("https://may.2chan.net/b/res/777.htm", capturedRequest.header("Referer"))
            assertEquals("post", form["mode"])
            assertEquals("b", form["b"])
            assertEquals("123", form["d"])
            assertEquals("110", form["reason"])
            assertEquals("ajax", form["responsemode"])
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchCatalogSetup_sendsExpectedFormParametersAndReferer() = runBlocking {
        lateinit var capturedRequest: FakeRequest
        val api = createApi { request ->
            capturedRequest = request
            htmlResponse("ok")
        }

        try {
            api.fetchCatalogSetup("https://may.2chan.net/b/")

            val form = decodeFormBody(capturedRequest)
            assertEquals("https://may.2chan.net/b/futaba.php?mode=catset", capturedRequest.url)
            assertEquals("https://may.2chan.net/b/futaba.php?mode=catset", capturedRequest.header("Referer"))
            assertEquals(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36",
                capturedRequest.header("User-Agent")
            )
            assertEquals("catset", form["mode"])
            assertEquals("5", form["cx"])
            assertEquals("60", form["cy"])
            assertEquals("16", form["cl"])
            assertEquals("0", form["cm"])
            assertEquals("0", form["ci"])
            assertEquals("on", form["vh"])
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchCatalogSetup_usesConfiguredFetchRows() = runBlocking {
        lateinit var capturedRequest: FakeRequest
        val api = createApi { request ->
            capturedRequest = request
            htmlResponse("ok")
        }

        try {
            api.fetchCatalogSetup(
                board = "https://may.2chan.net/b/",
                settings = CatalogFetchSettings(rows = 100)
            )

            val form = decodeFormBody(capturedRequest)
            assertEquals("5", form["cx"])
            assertEquals("100", form["cy"])
            assertEquals("16", form["cl"])
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchCatalogSetup_acceptsLegacyCompatibilityLayoutFor3000Threads() = runBlocking {
        lateinit var capturedRequest: FakeRequest
        val api = createApi { request ->
            capturedRequest = request
            htmlResponse("ok")
        }

        try {
            api.fetchCatalogSetup(
                board = "https://may.2chan.net/b/",
                settings = CatalogFetchSettings(columns = 120, rows = 25, titleLines = 256)
            )

            val form = decodeFormBody(capturedRequest)
            assertEquals("120", form["cx"])
            assertEquals("25", form["cy"])
            assertEquals("256", form["cl"])
            assertEquals("on", form["vh"])
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchCatalog_retriesRetryableServerFailureOnce() = runBlocking {
        var requestCount = 0
        val api = createApi {
            requestCount += 1
            if (requestCount == 1) {
                htmlResponse("server error", status = 500)
            } else {
                htmlResponse("<html>catalog</html>")
            }
        }

        try {
            val html = api.fetchCatalog("https://may.2chan.net/b/", CatalogMode.Catalog)

            assertEquals("<html>catalog</html>", html)
            assertEquals(2, requestCount)
        } finally {
            api.close()
        }
    }

    @Test
    fun fetchThreadHead_doesNotRetryHelperServerFailure() = runBlocking {
        var requestCount = 0
        val api = createApi {
            requestCount += 1
            htmlResponse("server error", status = 500)
        }

        try {
            assertFailsWith<NetworkException> {
                api.fetchThreadHead("https://may.2chan.net/b/", "123", maxLines = 16)
            }

            assertEquals(1, requestCount)
        } finally {
            api.close()
        }
    }

    @Test
    fun deleteByUser_sendsCompatibleDeletionFormFields() = runBlocking {
        lateinit var capturedRequest: FakeRequest
        val api = createApi { request ->
            capturedRequest = request
            htmlResponse("ok")
        }

        try {
            api.deleteByUser(
                board = "https://may.2chan.net/img/",
                threadId = "555",
                postId = "321",
                password = "pass1234",
                imageOnly = true
            )

            val form = decodeFormBody(capturedRequest)
            assertEquals("https://may.2chan.net/img/futaba.php?guid=on", capturedRequest.url)
            assertEquals("https://may.2chan.net/img/res/555.htm", capturedRequest.header("Referer"))
            assertEquals("on", form["guid"])
            assertEquals("321", form["delete"])
            assertEquals("delete", form["321"])
            assertEquals("ajax", form["responsemode"])
            assertEquals("pass1234", form["pwd"])
            assertEquals("on", form["onlyimgdel"])
            assertEquals("usrdel", form["mode"])
        } finally {
            api.close()
        }
    }

    @Test
    fun deleteByUser_includesSummaryWhenServerReturnsFailureStatus() = runBlocking {
        val api = createApi { request ->
            htmlResponse(
                body = "削除できませんでした\n時間を置いてください",
                status = 400
            )
        }

        try {
            val error = assertFailsWith<NetworkException> {
                api.deleteByUser(
                    board = "https://may.2chan.net/img/",
                    threadId = "555",
                    postId = "321",
                    password = "pass1234",
                    imageOnly = false
                )
            }

            assertTrue(error.message!!.contains("HTTP 400"))
            assertTrue(error.message!!.contains("削除できませんでした"))
        } finally {
            api.close()
        }
    }

    @Test
    fun deleteByUser_reportsRejectionReturnedWithHttp200() = runBlocking {
        // Previously any 200 counted as a successful deletion.
        val api = createApi { _ -> htmlResponse("削除キーが違います") }

        try {
            val error = assertFailsWith<NetworkException> {
                api.deleteByUser(
                    board = "https://may.2chan.net/b/",
                    threadId = "555",
                    postId = "321",
                    password = "wrong",
                    imageOnly = false
                )
            }

            assertTrue(error.message!!.contains("本人削除に失敗しました"), error.message)
            assertTrue(error.message!!.contains("削除キーが違います"), error.message)
        } finally {
            api.close()
        }
    }

    @Test
    fun requestDeletion_reportsRejectionAndAcceptsEmptyBody() = runBlocking {
        var body = "<html><body><font color=red>既に依頼済みです</font></body></html>"
        val api = createApi { _ -> htmlResponse(body) }

        try {
            val error = assertFailsWith<NetworkException> {
                api.requestDeletion("https://may.2chan.net/b/", "777", "123", "110")
            }
            assertTrue(error.message!!.contains("既に依頼済みです"), error.message)

            body = ""
            api.requestDeletion("https://may.2chan.net/b/", "777", "123", "110")
        } finally {
            api.close()
        }
    }

    @Test
    fun deletionResponsesReturnTheServersAnswerAndFailuresCarryItLikeTheOriginalShowsIt() = runBlocking {
        // M87: ふたったー風 shows the server's answer as it came; the other modes keep their messages.
        var body = "<html><body>ok</body></html>"
        var status = 200
        val api = createApi { _ -> htmlResponse(body, status = status) }

        try {
            assertEquals(body, api.requestDeletionResponse("https://may.2chan.net/b/", "777", "123", "110"))
            body = "<html><body>削除しました</body></html>"
            assertEquals(body, api.deleteByUserResponse("https://may.2chan.net/b/", "777", "123", "pass1234", false))

            body = "<html><body>削除キーが違います</body></html>"
            val refused = assertFailsWith<NetworkException> {
                api.deleteByUserResponse("https://may.2chan.net/b/", "777", "123", "wrong", false)
            }
            assertEquals(body, refused.serverBody)
            assertTrue(refused.message!!.contains("本人削除に失敗しました"), refused.message)

            body = "x\nsecond line"
            status = 500
            val serverError = assertFailsWith<NetworkException> {
                api.requestDeletionResponse("https://may.2chan.net/b/", "777", "123", "110")
            }
            assertEquals(body, serverError.serverBody)
            assertEquals(500, serverError.statusCode)
            // The message is the same first line as before.
            assertTrue(serverError.message!!.endsWith("(HTTP 500: x)"), serverError.message)
        } finally {
            api.close()
        }
    }

    /** An action that may have been applied is never told as a plain failure, which invites sending it again. */
    @Test
    fun anActionThatMayHaveBeenAppliedIsToldAsUnknown() = runBlocking {
        var answer: FakeHttpScope.() -> FakeResponse = { htmlResponse("") }
        val api = createApi { _ -> answer() }
        val actions = mapOf<String, suspend () -> Unit>(
            "del" to { api.requestDeletion("https://may.2chan.net/b/", "777", "123", "110") },
            "own deletion" to { api.deleteByUser("https://may.2chan.net/b/", "777", "123", "pass1234", false) },
            "vote" to { api.voteSaidane("https://may.2chan.net/b/", "777", "123") },
        )
        val endings = listOf<Triple<String, FakeHttpScope.() -> FakeResponse, Boolean>>(
            Triple("302", { htmlResponse("", status = 302) }, true),
            Triple("500", { htmlResponse("", status = 500) }, true),
            Triple("504", { htmlResponse("", status = 504) }, true),
            Triple("read timed out", { throw java.net.SocketTimeoutException("Read timed out") }, true),
            Triple("cut", { throw java.io.IOException("unexpected end of stream") }, true),
            Triple("403", { htmlResponse("", status = 403) }, false),
            Triple("404", { htmlResponse("", status = 404) }, false),
            Triple("no address", { throw java.net.UnknownHostException("may.2chan.net") }, false),
            Triple("no connection", { throw java.net.ConnectException("refused") }, false),
            Triple("connect timed out", { throw java.net.SocketTimeoutException("Connect timed out") }, false),
        )
        try {
            actions.forEach { (action, run) ->
                endings.forEach { (ending, response, unknown) ->
                    answer = response
                    val message = assertFailsWith<NetworkException>("$action, $ending") { run() }.message.orEmpty()
                    assertEquals(unknown, HTTP_BOARD_API_ACTION_RESULT_UNCONFIRMED in message, "$action, $ending: $message")
                }
            }
        } finally {
            api.close()
        }
    }

    @Test
    fun voteSaidane_acceptsNumericResponseBody() = runBlocking {
        lateinit var capturedRequest: FakeRequest
        val api = createApi { request ->
            capturedRequest = request
            htmlResponse("2")
        }

        try {
            api.voteSaidane(
                board = "https://may.2chan.net/b/",
                threadId = "777",
                postId = "123"
            )

            assertEquals("https://may.2chan.net/sd.php?b.123", capturedRequest.url)
            assertEquals("https://may.2chan.net/b/res/777.htm", capturedRequest.header("Referer"))
        } finally {
            api.close()
        }
    }

    @Test
    fun voteSaidaneResponse_returnsTheCountTheServerSent() = runBlocking {
        for (body in listOf("2", " 0\n")) {
            val api = createApi { _ -> htmlResponse(body) }
            try {
                assertEquals(body.trim(), api.voteSaidaneResponse("https://may.2chan.net/b/", "777", "123"))
            } finally {
                api.close()
            }
        }
    }

    @Test
    fun voteSaidane_rejectsNonNumericResponseBody() = runBlocking {
        val api = createApi { _ ->
            htmlResponse("error")
        }

        try {
            val error = assertFailsWith<NetworkException> {
                api.voteSaidane(
                    board = "https://may.2chan.net/b/",
                    threadId = "777",
                    postId = "123"
                )
            }

            assertTrue(error.message!!.contains("そうだね投票に失敗しました"))
            assertTrue(error.message!!.contains("error"))
        } finally {
            api.close()
        }
    }

    private fun createApi(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse): HttpBoardApi {
        val fake = FakeHttp(HttpStack.OkHttp, handler = handler).also { fakes += it }
        return HttpBoardApi(fake.http)
    }

    private fun decodeFormBody(request: FakeRequest): Parameters {
        return parseQueryString(request.bodyText)
    }

    private fun FakeHttpScope.htmlResponse(
        body: String,
        status: Int = 200
    ): FakeResponse = respond(
        body = body,
        status = status,
        headers = mapOf("Content-Type" to "text/html; charset=UTF-8")
    )

    private fun FakeHttpScope.jsonResponse(
        body: String,
        status: Int = 200
    ): FakeResponse = respond(
        body = body,
        status = status,
        headers = mapOf("Content-Type" to "application/json; charset=UTF-8")
    )
}
