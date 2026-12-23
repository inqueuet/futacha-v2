package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.site.stableCompatHash
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompatUpsUploadTest {
    @Test
    fun validationMessagesMatchReference() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { error("network must not be reached") }
        try {
            assertEquals(
                "ファイルの準備に失敗しました",
                uploadCompatUps(
                    client.http,
                    com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(), "empty.png")),
                    "",
                    "248600",
                    "test",
                    publishDelayMillis = 0L
                ).exceptionOrNull()?.message
            )
            assertEquals(
                "削除キーがありません",
                uploadCompatUps(
                    client.http,
                    com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "image.png")),
                    "",
                    "",
                    "test",
                    publishDelayMillis = 0L
                ).exceptionOrNull()?.message
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun uploaderAndIndexFailuresKeepTheReferenceHeadlines() = runBlocking {
        suspend fun failureFor(
            uploadBody: String = "ok",
            indexStatus: Int = 200,
            indexBody: String = "missing"
        ): String? {
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                        when (request.encodedPath) {
                            "/up2/up.php" -> respond(uploadBody, 200, emptyMap())
                            "/up2/up.htm" -> respond(indexBody, indexStatus, emptyMap())
                            else -> error("unexpected URL: ${request.url}")
                        }
            }
            return try {
                uploadCompatUps(
                    client.http,
                    com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "image.png")),
                    "",
                    "248600",
                    "test",
                    publishDelayMillis = 0L
                ).exceptionOrNull()?.message
            } finally {
                client.close()
            }
        }

        assertEquals(
            "アップローダーからエラーが返されました\n拒否されました",
            failureFor("<font color=red size=5><b>拒否されました<br><br>")
        )
        // After an accepted POST the message also says the file may be there (audit 49: no blind re-upload).
        assertEquals(
            "トップページが取得できませんでした\nHTTP status 503 error\n$TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED",
            failureFor(indexStatus = 503)
        )
        assertEquals(
            "アップロードしたファイルが見つかりません\n$TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED",
            failureFor()
        )
    }

    @Test
    fun multipartUploadIsPublishedAndGeneratedFileNameIsReadFromIndex() = runBlocking {
        val fileName = "test.png"
        val now = 123456789L
        val token = stableCompatHash("$fileName:$now:7")
        val client = FakeHttp(HttpStack.OkHttp) { request ->
                    when (request.encodedPath) {
                        "/up2/up.php" -> {
                            // Multipart bodies are bytes on the wire: read the parts back with OkHttp's reader.
                            val parts = readMultipartParts(request)
                            // Text form items are the parts without a filename (Ktor's FormItem).
                            val formValues = parts.filter { "filename=" !in it.disposition }
                                .associate { it.name to it.bytes.decodeToString() }
                            val binary = parts.single { it.name == "up" }
                            val commentPart = parts.single { it.name == "com" }
                            val commentBytes = commentPart.bytes
                            assertEquals("reg", formValues["mode"])
                            assertEquals("delete-key", formValues["pass"])
                            // The uploader is Shift_JIS; the comment must not be sent as UTF-8.
                            assertContentEquals(
                                TextEncoding.encodeToShiftJis("コメント $token" + "test"),
                                commentBytes
                            )
                            assertEquals(
                                "コメント $token" + "test",
                                TextEncoding.decodeToString(commentBytes, "text/plain; charset=Shift_JIS")
                            )
                            assertTrue(
                                listOf(binary.disposition)
                                    .any { it.contains("test.png") },
                                "binary headers: ${binary.disposition}"
                            )
                            respond("ok", 200, emptyMap())
                        }
                        "/up2/up.htm" -> respond(
                            "<tr><td><a href=\"src/fu12345.png\">fu12345.png</a></td><td>$token</td></tr>" +
                                "<tr><td><a href=\"src/fu99999.png\">fu99999.png</a></td></tr>",
                            200,
                            mapOf("Content-Type" to "text/html")
                        )
                        else -> error("unexpected あぷ小 URL: ${request.url}")
                    }
        }

        try {
            val result = uploadCompatUps(
                client = client.http,
                attachment = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData("PNGDATA".encodeToByteArray(), fileName)),
                comment = "コメント",
                deleteKey = "delete-key",
                appVersion = "test",
                nowEpochMillis = now,
                publishDelayMillis = 0L,
                tokenNonce = 7L
            )
            assertEquals("fu12345.png", result.getOrThrow())
        } finally {
            client.close()
        }
    }

    /**
     * A POST whose answer is lost (the connection cut, a server error, an unreadable answer) may have left the file, and is
     * told so; one refused before anything was sent, or refused by the uploader (4xx), is a plain failure.
     */
    @Test
    fun aLostAnswerToTheUploadIsToldAsPerhapsTaken() = runBlocking {
        suspend fun uploadWith(answer: suspend com.valoser.futacha.shared.network.http.testing.FakeHttpScope.() -> com.valoser.futacha.shared.network.http.testing.FakeResponse): Throwable? {
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.encodedPath == "/up2/up.php") answer() else respond("<tr></tr>", 200, emptyMap())
            }
            return try {
                uploadCompatUps(client.http, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "a.png")), "", "key", "",
                    publishDelayMillis = 0L).exceptionOrNull()
            } finally { client.close() }
        }
        for ((name, answer) in listOf<Pair<String, suspend com.valoser.futacha.shared.network.http.testing.FakeHttpScope.() -> com.valoser.futacha.shared.network.http.testing.FakeResponse>>(
            "cut" to { com.valoser.futacha.shared.network.http.testing.FakeResponse.Failure(java.io.IOException("connection reset")) },
            "server error" to { respond("", 503, emptyMap()) },
            // Accepted, but not in the index afterwards (the index answers with no row of this upload).
            "not found after" to { respond("ok", 200, emptyMap()) },
        )) {
            val error = uploadWith(answer)
            assertTrue(error is UpsUploadResultUnknown, "$name: $error")
            assertTrue(error.message.orEmpty().endsWith(TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED), "$name: ${error.message}")
        }
        for ((name, answer) in listOf<Pair<String, suspend com.valoser.futacha.shared.network.http.testing.FakeHttpScope.() -> com.valoser.futacha.shared.network.http.testing.FakeResponse>>(
            "not sent" to { com.valoser.futacha.shared.network.http.testing.FakeResponse.Failure(com.valoser.futacha.shared.network.RequestNotSentException("blocked")) },
            "refused" to { respond("", 403, emptyMap()) },
        )) {
            val error = uploadWith(answer)
            assertTrue(error != null && error !is UpsUploadResultUnknown, "$name: $error")
        }
    }

    /** Audit 49: a slow publish is read again from the index; the file is never posted twice. */
    @Test
    fun aSlowPublishIsFoundOnALaterIndexReadWithOnePost() = runBlocking {
        val fileName = "slow.png"
        val now = 222L
        val token = stableCompatHash("$fileName:$now:9")
        var posts = 0
        var indexReads = 0
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            when (request.encodedPath) {
                "/up2/up.php" -> { posts++; respond("ok", 200, emptyMap()) }
                "/up2/up.htm" -> {
                    indexReads++
                    if (indexReads == 1) respond("<tr><td>not yet</td></tr>", 200, emptyMap())
                    else respond("<tr><td><a href=\"src/fu55555.png\">fu55555.png</a></td><td>$token</td></tr>", 200, emptyMap())
                }
                else -> error("unexpected URL: ${request.url}")
            }
        }
        try {
            val result = uploadCompatUps(client.http, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), fileName)), "", "key", "", nowEpochMillis = now, publishDelayMillis = 0L, tokenNonce = 9L)
            assertEquals("fu55555.png", result.getOrThrow())
            assertEquals(1, posts)
            assertEquals(2, indexReads)
        } finally {
            client.close()
        }
    }

    /** Audit 50: two uploads of the same name in the same millisecond carry different tokens. */
    @Test
    fun theSameNameAndTimeGiveDifferentTokens() = runBlocking {
        val comments = mutableListOf<String>()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            when (request.encodedPath) {
                "/up2/up.php" -> {
                    comments += TextEncoding.decodeToString(readMultipartParts(request).single { it.name == "com" }.bytes, "text/plain; charset=Shift_JIS")
                    respond("ok", 200, emptyMap())
                }
                else -> respond("missing", 200, emptyMap())
            }
        }
        try {
            repeat(2) { uploadCompatUps(client.http, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "same.png")), "", "key", "", nowEpochMillis = 5L, publishDelayMillis = 0L) }
            assertEquals(2, comments.size)
            assertTrue(comments[0] != comments[1], "$comments")
        } finally {
            client.close()
        }
    }

    private class WirePart(val name: String, val disposition: String, val bytes: ByteArray)

    private fun readMultipartParts(request: com.valoser.futacha.shared.network.http.testing.FakeRequest): List<WirePart> {
        val type = request.header("Content-Type") ?: error("expected multipart request body: no Content-Type")
        val boundary = type.substringAfter("boundary=", "").trim('"')
        check(type.startsWith("multipart/") && boundary.isNotEmpty()) { "expected multipart request body: $type" }
        val reader = okhttp3.MultipartReader(okio.Buffer().write(request.body), boundary)
        val parts = mutableListOf<WirePart>()
        while (true) {
            val part = reader.nextPart() ?: break
            val disposition = part.headers["Content-Disposition"].orEmpty()
            val name = Regex("""name="([^"]*)"""").find(disposition)?.groupValues?.get(1).orEmpty()
            parts += WirePart(name, disposition, part.body.readByteArray())
        }
        return parts
    }
}
