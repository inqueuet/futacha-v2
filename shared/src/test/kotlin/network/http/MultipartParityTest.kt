package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * 10-4: the OkHttp port writes the same multipart and form bytes Ktor wrote (fixed values since 10-9) (a post with a Shift_JIS comment
 * and an attachment), so switching the stack does not change what Futaba receives.
 */
class MultipartParityTest {
    private val sjis = "本文ｱ".toByteArray(charset("Shift_JIS"))
    private val parts = listOf(
        MultipartPart.Text("mode", "regist"),
        MultipartPart.Text("name", "名前", listOf("Content-Type" to "text/plain; charset=US-ASCII")),
        MultipartPart.Binary("com", sjis, listOf("Content-Type" to "text/plain; charset=Shift_JIS")),
        MultipartPart.Binary(
            "upfile", ByteArray(300) { it.toByte() },
            listOf("Content-Disposition" to "filename=\"a.png\"", "Content-Type" to "image/png"),
        ),
        MultipartPart.Text("a b", ""),
    )

    private fun sent(stack: HttpStack, body: HttpBodySpec) = runBlocking {
        FakeHttp(stack) { respond("ok") }.use { f ->
            f.http.execute(HttpRequestSpec(HttpMethodName.POST, "https://may.2chan.net/b/futaba.php", body = body)) { it.status }
            f.requests.single()
        }
    }

    /** 10-9: Ktor is gone; the OkHttp bytes are pinned to the encoder that reproduced Ktor's (proven equal until 10-8). */
    @Test fun okHttpMultipartBytesEqualKtors() {
        val ok = sent(HttpStack.OkHttp, HttpBodySpec.Multipart(parts))
        assertEquals("multipart/form-data; boundary=futachaTestBoundary", ok.header("content-type"))
        assertContentEquals(encodeKtorMultipart(parts, "futachaTestBoundary"), ok.body)
    }

    /** 10-9: the form bytes and Content-Type Ktor sent, as fixed values. */
    @Test fun okHttpFormBytesEqualKtors() {
        val fields = listOf("com" to "本文 a+b*~&=", "pwd" to "", "mode" to "usrdel")
        val ok = sent(HttpStack.OkHttp, HttpBodySpec.Form(fields))
        assertEquals("com=%E6%9C%AC%E6%96%87+a%2Bb%2A~%26%3D&pwd=&mode=usrdel", ok.body.decodeToString())
        assertEquals("application/x-www-form-urlencoded; charset=UTF-8", ok.header("content-type"))
    }
}
