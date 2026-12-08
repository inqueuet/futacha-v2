package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class PostingAttachmentCapabilitiesTest {
    private fun form(extensions: String) = """<form id="fm"><input name="resto" value="123"><input name="mode" value="regist"><input name="chrenc" value="UTF-8"><input name="hash" value="server-hash"><input name="ptua" value="1"><input name="email"><textarea name="com"></textarea><input name="pwd"><input name="upfile"><input name="MAX_FILE_SIZE" value="1000"><span>添付可能：$extensions</span></form>"""

    @Test fun webpAllowedByTheUiCanBeSubmittedFromReplyAndThreadCreation(): Unit = runBlocking {
        for (create in listOf(false, true)) {
            var posts = 0
            var wire = ""
            val fake = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.method == "GET") respond(form("GIF JPG PNG WEBM MP4"))
                else {
                    posts++
                    wire = request.bodyText
                    respond("""{"status":"ok","thisno":124,"thread":124}""",
                        headers = mapOf("Content-Type" to "application/json"))
                }
            }
            try {
                val api = HttpBoardApi(fake.http)
                assertTrue("webp" in api.fetchPostingCapabilities("https://may.2chan.net/b/", if (create) null else "123").supportedExtensions)
                if (create) api.createThread("https://may.2chan.net/b/", "", "", "", "draft", "key", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(byteArrayOf(1), "image.WEBP")), false)
                else api.replyToThread("https://may.2chan.net/b/", "123", "", "", "", "draft", "key", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(byteArrayOf(1), "image.WEBP")), false)
                assertEquals(1, posts)
                assertTrue(wire.contains("image/webp"), wire)
                assertTrue(wire.contains("image.WEBP"), wire)
            } finally { fake.close() }
        }
    }

    @Test fun unadvertisedVideoAndSizeLimitsRemainEnforced(): Unit = runBlocking {
        for ((board, extension, size) in listOf(
            Triple("https://img.2chan.net/b/", "webp", 1),
            Triple("https://may.2chan.net/b/", "mp4", 1),
            Triple("https://may.2chan.net/b/", "webp", 1001))) {
            var posts = 0
            val fake = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.method == "POST") posts++
                respond(form("GIF JPG PNG"))
            }
            try {
                val api = HttpBoardApi(fake.http)
                val capabilities = api.fetchPostingCapabilities(board, "123")
                if (size == 1) assertFalse(extension in capabilities.supportedExtensions)
                else assertEquals(1000, capabilities.maxFileSizeBytes)
                assertFailsWith<NetworkException> {
                    api.replyToThread(board, "123", "", "", "", "draft", "key", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(ByteArray(size), "image.$extension")), false)
                }
                assertEquals(0, posts)
            } finally { fake.close() }
        }
    }
}
