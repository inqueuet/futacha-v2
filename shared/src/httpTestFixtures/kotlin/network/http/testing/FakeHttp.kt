package com.valoser.futacha.shared.network.http.testing

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Source
import okio.buffer
import java.io.Closeable
import java.io.IOException
import java.util.Collections

/** The HTTP stack a test runs on. 10-9: Ktor is gone; OkHttp is the only stack (kept as a name for the tests). */
enum class HttpStack {
    OkHttp;

    companion object {
        /** Stacks a [FakeHttp] can be built on. */
        val implemented: List<HttpStack> = listOf(OkHttp)
    }
}

/** One request the code under test sent, independent of the stack. Header names are lower-case. */
class FakeRequest(
    val method: String,
    val url: String,
    val headers: Map<String, List<String>>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers[name.lowercase()]?.firstOrNull()
    val bodyText: String get() = body.decodeToString()

    /** The URL parsed by OkHttp (10-9: the checks MockEngine tests made on `request.url`). */
    val httpUrl: okhttp3.HttpUrl get() = okhttp3.HttpUrl.Companion.run { url.toHttpUrl() }
    val host: String get() = httpUrl.host
    val encodedPath: String get() = httpUrl.encodedPath
    val encodedQuery: String? get() = httpUrl.encodedQuery
    fun queryParameter(name: String): String? = httpUrl.queryParameter(name)
    fun queryParameterValues(name: String): List<String?> = httpUrl.queryParameterValues(name)
}

sealed class FakeResponse {
    /** [headers] may repeat a name (several Set-Cookie). */
    class Body(val status: Int, val bytes: ByteArray, val headers: List<Pair<String, String>>) : FakeResponse()
    class Stream(val status: Int, val source: Source, val headers: List<Pair<String, String>>) : FakeResponse()
    class Failure(val error: IOException) : FakeResponse()
}

class FakeHttpScope internal constructor() {
    fun respond(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()): FakeResponse =
        respond(body.encodeToByteArray(), status, headers)

    fun respond(body: ByteArray, status: Int = 200, headers: Map<String, String> = emptyMap()): FakeResponse =
        FakeResponse.Body(status, body, headers.toList())

    /** A response whose headers may repeat a name (several Set-Cookie). */
    fun respondHeaders(body: String, status: Int, headers: List<Pair<String, String>>): FakeResponse =
        FakeResponse.Body(status, body.encodeToByteArray(), headers)

    fun respondError(status: Int): FakeResponse = FakeResponse.Body(status, ByteArray(0), emptyList())

    /** A connection failure: no response at all. */
    fun fail(error: IOException): FakeResponse = FakeResponse.Failure(error)

    /** A body read from [source] as the caller reads; a source that throws looks like a body cut off mid-way. */
    fun respondStream(source: Source, status: Int = 200, headers: Map<String, String> = emptyMap()): FakeResponse =
        FakeResponse.Stream(status, source, headers.toList())
}

/**
 * A stack-independent fake server that answers in-process (no socket), recording every request like MockEngine's
 * requestHistory. Phase 10 design 10-2. [http] is the `FutachaHttp` under test; the fake is the last application
 * interceptor of the root OkHttpClient with the use's setup (10-4). 10-9: the Ktor (MockEngine) side is gone.
 */
class FakeHttp(
    val stack: HttpStack = HttpStack.OkHttp,
    /** OkHttp only: the use's setup on the root builder (interceptors, dispatcher); the fake is added after it. */
    okHttp: OkHttpClient.Builder.() -> Unit = {},
    private val handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse,
) : Closeable {
    private val recorded = Collections.synchronizedList(mutableListOf<FakeRequest>())

    /**
     * OkHttp: the root builder with the use's setup, then the fake as the last application interceptor (design
     * 10-2): the app's own interceptors run in front of it, and it answers without calling `chain.proceed`.
     */
    val okHttpClient: OkHttpClient? =
        com.valoser.futacha.shared.network.http.createRootOkHttpClient().newBuilder().apply(okHttp)
            .addInterceptor(Interceptor { chain -> answer(chain.request()) })
            .build()

    private fun answer(request: Request): Response {
        val fake = request.toFake()
        recorded += fake
        val answer = runBlocking { FakeHttpScope().handler(fake) }
        fun build(status: Int, headers: List<Pair<String, String>>, body: ResponseBody) = Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(status).message("Fake")
            .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
            .body(body).build()
        return when (answer) {
            is FakeResponse.Body -> build(answer.status, answer.headers,
                answer.bytes.toResponseBody(answer.headers.firstOrNull { it.first.equals("Content-Type", true) }?.second?.toMediaTypeOrNull()))
            is FakeResponse.Stream -> build(answer.status, answer.headers, answer.source.buffer().asResponseBody(null, -1))
            is FakeResponse.Failure -> throw answer.error
        }
    }

    private fun Request.toFake(): FakeRequest {
        val map = linkedMapOf<String, MutableList<String>>()
        headers.forEach { (name, value) -> map.getOrPut(name.lowercase()) { mutableListOf() } += value }
        body?.contentType()?.let { type ->
            if ("content-type" !in map) map.getOrPut("content-type") { mutableListOf() } += type.toString()
        }
        val bytes = body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readByteArray() } ?: ByteArray(0)
        return FakeRequest(method, url.toString(), map, bytes)
    }

    val requests: List<FakeRequest> get() = synchronized(recorded) { recorded.toList() }

    /** The same fake seen through the app's own port (10-3). */
    val http: com.valoser.futacha.shared.network.http.FutachaHttp by lazy {
        com.valoser.futacha.shared.network.http.OkHttpFutachaHttp(okHttpClient!!) { "futachaTestBoundary" }
    }

    override fun close() {
        okHttpClient?.connectionPool?.evictAll()
    }
}
