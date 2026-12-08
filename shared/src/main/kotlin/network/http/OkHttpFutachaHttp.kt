package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.AmbiguousRequestUrlException
import com.valoser.futacha.shared.network.currentCookieTransaction
import com.valoser.futacha.shared.network.isAmbiguousRequestUrl
import com.valoser.futacha.shared.network.web.URLBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [FutachaHttp] over an [OkHttpClient] (Phase 10 design 10-4 step 8). The client is expected to carry
 * [FutabaHopInterceptor] (redirects, cookies, identity, retries). The call is enqueued (never run on the caller's
 * thread), cancelling the coroutine cancels it, and the response is closed on IO, also after a cancellation.
 *
 * Headers Ktor added on its own are added here too, so the wire stays the same (FutabaWireFormatPinTest):
 * `Accept: * / *` and `User-Agent: ktor-client` when the caller set none (Futaba hops get the WebView's).
 */
class OkHttpFutachaHttp(
    /** The OkHttpClient behind this port (10-9: Coil's network over the same client, coil-network-okhttp). */
    val client: OkHttpClient,
    /** The multipart boundary; replaceable so tests can compare bytes. */
    private val boundary: () -> String = ::ktorLikeBoundary,
) : FutachaHttp {
    private val timeoutVariants = ConcurrentHashMap<Pair<Long?, Long?>, OkHttpClient>()

    override suspend fun <T> execute(request: HttpRequestSpec, block: suspend (HttpResponseView) -> T): T {
        if (isAmbiguousRequestUrl(URLBuilder(request.url))) {
            throw AmbiguousRequestUrlException("Refused an ambiguous request URL")
        }
        var okRequest = toOkHttp(request, currentCookieTransaction())
        var call: Call
        var response: Response
        while (true) {
            call = clientFor(request.timeouts).newCall(okRequest)
            try {
                response = call.await()
                break
            } catch (pending: HopRetryPendingException) {
                // The pause before an automatic retry is waited out here, cancellable, not on an OkHttp thread (audit 27).
                delay(pending.delayMillis)
                okRequest = pending.resumed
            }
        }
        val view = OkHttpResponseView(response)
        // A read blocked in the body (a silent server) is not interrupted by the coroutine's cancellation: cancel the
        // call and close the body as soon as the coroutine is cancelled, so the read fails at once (as Ktor's engine
        // did). The body's close is moved off the main thread by MainThreadSafeResponseCloseInterceptor.
        @OptIn(InternalCoroutinesApi::class)
        val onCancel = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
            if (cause is CancellationException) {
                call.cancel()
                val _ = runCatching { response.close() }
            }
        }
        try {
            return block(view)
        } finally {
            onCancel?.dispose()
            withContext(NonCancellable + Dispatchers.IO) { response.close() }
        }
    }

    /** One client per connect/socket override, built once (newBuilder() shares the pool and dispatcher). */
    private fun clientFor(timeouts: HttpTimeouts?): OkHttpClient {
        val key = timeouts?.connectMillis to timeouts?.socketMillis
        if (key.first == null && key.second == null) return client
        return timeoutVariants.getOrPut(key) {
            client.newBuilder().apply {
                key.first?.let { connectTimeout(it, TimeUnit.MILLISECONDS) }
                key.second?.let {
                    readTimeout(it, TimeUnit.MILLISECONDS)
                    writeTimeout(it, TimeUnit.MILLISECONDS)
                }
            }.build()
        }
    }

    private fun toOkHttp(spec: HttpRequestSpec, coroutineTransaction: Long?): Request {
        val builder = Request.Builder().url(spec.url)
        spec.headers.forEach { (name, value) -> builder.addHeader(name, value) }
        if (spec.headers.none { it.first.equals("Accept", ignoreCase = true) }) builder.header("Accept", "*/*")
        if (spec.headers.none { it.first.equals("User-Agent", ignoreCase = true) }) builder.header("User-Agent", "ktor-client")
        val body = spec.body?.let(::toRequestBody)
        val method = spec.method.name
        builder.method(method, body ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody(null) else null)
        (spec.cookieTransaction ?: coroutineTransaction)?.let { builder.tag(CookieTransactionTag::class.java, CookieTransactionTag(it)) }
        builder.tag(
            HopRequestOptions::class.java,
            HopRequestOptions(
                callerRetries = spec.retry == RetryOwner.Caller,
                hopTimeoutMillis = spec.timeouts?.requestMillis,
                retryWaitsInCaller = true,
            ),
        )
        return builder.build()
    }

    private fun toRequestBody(body: HttpBodySpec): RequestBody = when (body) {
        is HttpBodySpec.Text -> {
            val type = body.contentType.toMediaTypeOrNull()
            body.text.toByteArray(type?.charset() ?: Charsets.UTF_8).toRequestBody(type)
        }
        is HttpBodySpec.Bytes -> body.bytes.toRequestBody(body.contentType?.toMediaTypeOrNull())
        is HttpBodySpec.Form -> encodeKtorForm(body.fields).toRequestBody(FORM_CONTENT_TYPE.toMediaTypeOrNull())
        is HttpBodySpec.Multipart -> {
            val b = boundary()
            encodeKtorMultipart(body.parts, b).toRequestBody("multipart/form-data; boundary=$b".toMediaTypeOrNull())
        }
        is HttpBodySpec.Stream -> object : RequestBody() {
            override fun contentType(): MediaType? = body.contentType?.toMediaTypeOrNull()
            override fun contentLength(): Long = body.length ?: -1L
            override fun writeTo(sink: BufferedSink) {
                body.open().use { sink.writeAll(it) }
            }
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { val _ = runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }
    })
}

private class OkHttpResponseView(private val response: Response) : HttpResponseView {
    override val status: Int get() = response.code
    override val headers: HttpHeadersView = object : HttpHeadersView {
        override fun get(name: String): String? = response.header(name)
        override fun values(name: String): List<String> = response.headers(name)
        override val names: Set<String> get() = response.headers.names()
    }
    override val finalUrl: String get() = response.request.url.toString()
    override val contentLength: Long? get() = response.header("Content-Length")?.toLongOrNull()
    override val body: BufferedSource get() = response.body.source()
}

internal const val FORM_CONTENT_TYPE = "application/x-www-form-urlencoded; charset=UTF-8"

/**
 * The form body Ktor's FormDataContent writes (pinned by FutabaWireFormatPinTest): UTF-8, unreserved characters
 * `A-Z a-z 0-9 - . _ ~` kept, space as `+`, everything else percent-encoded in upper case.
 */
internal fun encodeKtorForm(fields: List<Pair<String, String>>): ByteArray =
    fields.joinToString("&") { (k, v) -> "${formEncode(k)}=${formEncode(v)}" }.encodeToByteArray()

private fun formEncode(value: String): String = buildString {
    value.encodeToByteArray().forEach { byte ->
        val c = byte.toInt() and 0xff
        when {
            c == ' '.code -> append('+')
            c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code -> append(c.toChar())
            else -> append('%').append(HEX[c shr 4]).append(HEX[c and 0xf])
        }
    }
}

private val HEX = "0123456789ABCDEF".toCharArray()

/**
 * The multipart body Ktor's MultiPartFormDataContent writes for the same parts (compared byte for byte with it by
 * MultipartParityTest): `--boundary`, `Content-Disposition: form-data; name="…"` with the part's own
 * Content-Disposition values joined by `; `, the part's other headers, `Content-Length`, a blank line, the bytes
 * (a [MultipartPart.Text] as UTF-8), and `--boundary--` at the end.
 */
internal fun encodeKtorMultipart(parts: List<MultipartPart>, boundary: String): ByteArray {
    val out = Buffer()
    parts.forEach { part ->
        val bytes = when (part) {
            is MultipartPart.Text -> part.value.encodeToByteArray()
            is MultipartPart.Binary -> part.bytes
        }
        out.writeUtf8("--").writeUtf8(boundary).writeUtf8("\r\n")
        val disposition = listOf("form-data; name=${quoteName(part.name)}") +
            part.headers.filter { it.first.equals("Content-Disposition", true) }.map { it.second }
        out.writeUtf8("Content-Disposition: ").writeUtf8(disposition.joinToString("; ")).writeUtf8("\r\n")
        part.headers.filterNot { it.first.equals("Content-Disposition", true) }.forEach { (k, v) ->
            out.writeUtf8(k).writeUtf8(": ").writeUtf8(v).writeUtf8("\r\n")
        }
        out.writeUtf8("Content-Length: ").writeUtf8(bytes.size.toString()).writeUtf8("\r\n")
        out.writeUtf8("\r\n").write(bytes).writeUtf8("\r\n")
    }
    out.writeUtf8("--").writeUtf8(boundary).writeUtf8("--\r\n")
    return out.readByteArray()
}

private fun quoteName(value: String): String = buildString {
    append('"')
    value.forEach { c ->
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            else -> append(c)
        }
    }
    append('"')
}

private fun ktorLikeBoundary(): String = buildString {
    // Ktor's generateBoundary(): 32 random hex digits after a fixed prefix (any value works for the server).
    append("futacha")
    repeat(32) { append(HEX[kotlin.random.Random.nextInt(16)]) }
}

/**
 * The text of a response body as Ktor's `bodyAsText()` decodes it: by the Content-Type charset (Futaba pages are
 * Shift_JIS), UTF-8 without one or with an unknown one (pinned by FutabaWireFormatPinTest).
 */
fun decodeResponseText(bytes: ByteArray, contentType: String?): String {
    val name = contentType?.toMediaTypeOrNull()?.parameter("charset")
    val charset = name?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    return String(bytes, charset)
}
