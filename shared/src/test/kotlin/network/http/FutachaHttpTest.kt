package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.http.testing.BothStacksTest
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The `FutachaHttp` port (Phase 10 design 10-3), run on every stack FakeHttp has. */
class FutachaHttpTest(stack: HttpStack) : BothStacksTest(stack) {
    private fun get(url: String, vararg headers: Pair<String, String>) =
        HttpRequestSpec(HttpMethodName.GET, url, headers = headers.toList())

    @Test fun statusHeadersAndBody() = runBlocking {
        FakeHttp(stack) { respond("hello", status = 201, headers = mapOf("X-T" to "1")) }.use { f ->
            val result = f.http.execute(get("https://example.com/a", "X-Q" to "q")) { r ->
                assertEquals(201, r.status)
                assertEquals("1", r.headers["x-t"])
                assertEquals(listOf("1"), r.headers.values("X-T"))
                assertEquals("https://example.com/a", r.finalUrl)
                r.readBytesCapped(100).decodeToString()
            }
            assertEquals("hello", result)
            assertEquals("q", f.requests.single().header("x-q"))
        }
    }

    @Test fun bodyOverTheCapIsAnIOException() {
        FakeHttp(stack) { respondStream(Buffer().write(ByteArray(200_000))) }.use { f ->
            val e = assertFailsWith<ResponseTooLargeException> {
                runBlocking { f.http.execute(get("https://example.com/big")) { it.readBytesCapped(100_000) } }
            }
            assertIs<IOException>(e)
            assertEquals(100_000, e.limit)
        }
    }

    @Test fun bodyExactlyAtTheCapIsRead() = runBlocking {
        val big = ByteArray(150_000) { it.toByte() }
        FakeHttp(stack) { respondStream(Buffer().write(big)) }.use { f ->
            val sink = Buffer()
            val n = f.http.execute(get("https://example.com/big")) { it.copyToCapped(sink, big.size.toLong()) }
            assertEquals(big.size.toLong(), n)
            assertContentEquals(big, sink.readByteArray())
        }
    }

    @Test fun declaredLengthOverTheCapFailsBeforeReading() {
        FakeHttp(stack) { respond(ByteArray(10), headers = mapOf("Content-Length" to "10")) }.use { f ->
            assertFailsWith<ResponseTooLargeException> {
                runBlocking { f.http.execute(get("https://example.com/")) { it.readBytesCapped(5) } }
            }
        }
    }

    @Test fun bodyCutOffIsAnIOExceptionNotACancellation() {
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
            // assertFailsWith<IOException> also rules out a CancellationException (not an IOException).
            assertFailsWith<IOException> {
                runBlocking { f.http.execute(get("https://example.com/cut")) { it.readBytesCapped(1_000) } }
            }
        }
    }

    /**
     * The 10-4 flake: on Ktor, a cut that came before the reader was waiting read as a clean (empty) end. Here the
     * cut always comes first, so this fails every time without the closed-cause check.
     */
    @Test fun bodyCutBeforeTheReaderStartsIsStillAnIOException() {
        val cut = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("cut")
            override fun timeout() = Timeout.NONE
            override fun close() {}
        }
        FakeHttp(stack) { respondStream(cut) }.use { f ->
            assertFailsWith<IOException> {
                runBlocking {
                    f.http.execute(get("https://example.com/cut")) {
                        Thread.sleep(300)
                        it.readBytesCapped(1_000)
                    }
                }
            }
        }
    }

    @Test fun anExceptionFromTheBlockPassesThrough() {
        FakeHttp(stack) { respond("x") }.use { f ->
            val e = assertFailsWith<IllegalStateException> {
                runBlocking { f.http.execute(get("https://example.com/")) { error("caller") } }
            }
            assertEquals("caller", e.message)
        }
    }

    @Test fun theBodyNeedNotBeRead() = runBlocking {
        FakeHttp(stack) { respondStream(Buffer().write(ByteArray(500_000))) }.use { f ->
            assertEquals(200, f.http.execute(get("https://example.com/")) { it.status })
            // The next request on the same client still works.
            assertEquals(200, f.http.execute(get("https://example.com/")) { it.status })
        }
    }

    @Test fun formBodyIsSentInOrder() = runBlocking {
        FakeHttp(stack) { respond("ok") }.use { f ->
            f.http.execute(
                HttpRequestSpec(
                    HttpMethodName.POST, "https://example.com/p",
                    body = HttpBodySpec.Form(listOf("b" to "2", "a" to "x y")),
                )
            ) { it.status }
            val r = f.requests.single()
            assertEquals("POST", r.method)
            assertEquals("b=2&a=x+y", r.bodyText)
            assertTrue(r.header("content-type").orEmpty().startsWith("application/x-www-form-urlencoded"))
        }
    }

    @Test fun multipartCarriesEachPartsHeadersAndBytes() = runBlocking {
        val sjis = byteArrayOf(0x82.toByte(), 0xA0.toByte())
        FakeHttp(stack) { respond("ok") }.use { f ->
            f.http.execute(
                HttpRequestSpec(
                    HttpMethodName.POST, "https://example.com/p",
                    body = HttpBodySpec.Multipart(
                        listOf(
                            MultipartPart.Text("mode", "regist", listOf("Content-Type" to "text/plain; charset=US-ASCII")),
                            MultipartPart.Binary("com", sjis, listOf("Content-Type" to "text/plain; charset=Shift_JIS")),
                            MultipartPart.Binary(
                                "upfile", byteArrayOf(1, 2, 3),
                                listOf("Content-Disposition" to "filename=\"a.png\"", "Content-Type" to "image/png"),
                            ),
                        )
                    ),
                )
            ) { it.status }
            val r = f.requests.single()
            assertTrue(r.header("content-type").orEmpty().startsWith("multipart/form-data"))
            val text = r.body.toString(Charsets.ISO_8859_1)
            assertTrue("name=\"mode\"" in text && "regist" in text)
            assertTrue("name=\"com\"" in text && "charset=Shift_JIS" in text)
            assertTrue(String(sjis, Charsets.ISO_8859_1) in text)
            assertTrue("name=\"upfile\"" in text && "filename=\"a.png\"" in text && "image/png" in text)
            assertTrue(text.indexOf("name=\"mode\"") < text.indexOf("name=\"com\""))
            assertTrue(text.indexOf("name=\"com\"") < text.indexOf("name=\"upfile\""))
        }
    }

    @Test fun headRequestHasNoBody() = runBlocking {
        FakeHttp(stack) { respond(ByteArray(0)) }.use { f ->
            f.http.execute(HttpRequestSpec(HttpMethodName.HEAD, "https://example.com/")) { r ->
                assertNull(r.contentLength?.takeIf { it > 0 })
            }
            assertEquals("HEAD", f.requests.single().method)
        }
    }
}
