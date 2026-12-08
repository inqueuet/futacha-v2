package com.valoser.futacha.shared.network.http.testing

import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.readBytesCapped
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FakeHttpTest(stack: HttpStack) : BothStacksTest(stack) {
    @Test fun recordsRequestsAndAnswers() = runBlocking {
        FakeHttp(stack) { r -> if (r.url.endsWith("/a")) respond("A", headers = mapOf("X-T" to "1")) else respondError(404) }.use { f ->
            val (status, text, xt) = f.http.get("https://example.com/a", listOf("X-Q" to "q")) {
                Triple(it.status, it.readBytesCapped(Long.MAX_VALUE).decodeToString(), it.headers["X-T"])
            }
            assertEquals(200, status)
            assertEquals("A", text)
            assertEquals("1", xt)
            assertEquals(404, f.http.get("https://example.com/b") { it.status })
            assertEquals(listOf("GET", "GET"), f.requests.map { it.method })
            assertEquals("https://example.com/a", f.requests[0].url)
            assertEquals("q", f.requests[0].header("x-q"))
        }
    }

    @Test fun recordsTheFormBodyAndItsContentType() = runBlocking {
        FakeHttp(stack) { respond("ok") }.use { f ->
            f.http.execute(HttpRequestSpec(HttpMethodName.POST, "https://example.com/p", body = HttpBodySpec.Form(listOf("com" to "x y")))) {}
            val r = f.requests.single()
            assertEquals("POST", r.method)
            assertEquals("com=x+y", r.bodyText)
            assertTrue(r.header("Content-Type").orEmpty().startsWith("application/x-www-form-urlencoded"))
        }
    }

    @Test fun failIsAConnectionFailure() {
        FakeHttp(stack) { fail(IOException("down")) }.use { f ->
            val e = assertFailsWith<IOException> { runBlocking { f.http.get("https://example.com/") {} } }
            assertEquals("down", e.message)
            assertEquals(1, f.requests.size)
        }
    }

    @Test fun streamedBodyIsReadWhole() = runBlocking {
        val big = ByteArray(200_000) { it.toByte() }
        FakeHttp(stack) { respondStream(Buffer().write(big)) }.use { f ->
            assertContentEquals(big, f.http.get("https://example.com/big") { it.readBytesCapped(Long.MAX_VALUE) })
        }
    }

    @Test fun streamedBodyCutOffFailsTheRead() {
        val cut = object : Source {
            private var sent = false
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (sent) throw IOException("cut")
                sent = true
                sink.writeUtf8("part")
                return 4
            }
            override fun timeout() = Timeout.NONE
            override fun close() {}
        }
        FakeHttp(stack) { respondStream(cut) }.use { f ->
            assertFailsWith<Exception> { runBlocking { f.http.get("https://example.com/cut") { it.readBytesCapped(Long.MAX_VALUE) } } }
        }
    }
}
