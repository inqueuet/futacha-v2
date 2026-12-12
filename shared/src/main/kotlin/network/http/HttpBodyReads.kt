package com.valoser.futacha.shared.network.http

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * The port's counterpart of Ktor's `channel.readAvailable` for callers that stream a body chunk by chunk (10-7c):
 * up to [length] bytes, -1 at the end. The blocking read runs on IO; when the caller is cancelled (also by a
 * `withTimeoutOrNull` idle limit around this call) the body is closed, which ends the blocked read on either stack.
 * A body cut off mid-way is an IOException (OkHttpFutachaHttp).
 */
suspend fun HttpResponseView.readBodyChunk(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): Int {
    val source = body
    return coroutineScope {
        val pending = async(Dispatchers.IO) { runCatching { source.read(buffer, offset, length) } }
        val result = try {
            pending.await()
        } catch (e: CancellationException) {
            val _ = runCatching { source.close() }
            throw e
        }
        result.getOrThrow()
    }
}

/** Ends the body early (Ktor: `channel.cancel()`); never fails. */
fun HttpResponseView.cancelBody() {
    val _ = runCatching { body.close() }
}

/**
 * The whole-request time limit ran out (10-7c): the hop watch's [HopTimeoutException] (Ktor's
 * HttpRequestTimeoutException until 10-9). Callers say 「タイムアウト」 for it.
 */
fun isHttpRequestTimeout(error: Throwable): Boolean = error is HopTimeoutException

/** How Ktor's `HttpStatusCode.toString()` printed a status ("404 Not Found"), for messages that showed it. */
fun httpStatusText(code: Int): String = "$code ${HTTP_STATUS_DESCRIPTIONS[code] ?: "Unknown Status Code"}"

/** Ktor 3.6.2's status descriptions, word for word (11-D1c). */
private val HTTP_STATUS_DESCRIPTIONS: Map<Int, String> = mapOf(
    100 to "Continue",
    101 to "Switching Protocols",
    102 to "Processing",
    200 to "OK",
    201 to "Created",
    202 to "Accepted",
    203 to "Non-Authoritative Information",
    204 to "No Content",
    205 to "Reset Content",
    206 to "Partial Content",
    207 to "Multi-Status",
    300 to "Multiple Choices",
    301 to "Moved Permanently",
    302 to "Found",
    303 to "See Other",
    304 to "Not Modified",
    305 to "Use Proxy",
    306 to "Switch Proxy",
    307 to "Temporary Redirect",
    308 to "Permanent Redirect",
    400 to "Bad Request",
    401 to "Unauthorized",
    402 to "Payment Required",
    403 to "Forbidden",
    404 to "Not Found",
    405 to "Method Not Allowed",
    406 to "Not Acceptable",
    407 to "Proxy Authentication Required",
    408 to "Request Timeout",
    409 to "Conflict",
    410 to "Gone",
    411 to "Length Required",
    412 to "Precondition Failed",
    413 to "Payload Too Large",
    414 to "Request-URI Too Long",
    415 to "Unsupported Media Type",
    416 to "Requested Range Not Satisfiable",
    417 to "Expectation Failed",
    422 to "Unprocessable Entity",
    423 to "Locked",
    424 to "Failed Dependency",
    425 to "Too Early",
    426 to "Upgrade Required",
    428 to "Precondition Required",
    429 to "Too Many Requests",
    431 to "Request Header Fields Too Large",
    500 to "Internal Server Error",
    501 to "Not Implemented",
    502 to "Bad Gateway",
    503 to "Service Unavailable",
    504 to "Gateway Timeout",
    505 to "HTTP Version Not Supported",
    506 to "Variant Also Negotiates",
    507 to "Insufficient Storage",
)

/**
 * [base] with the query parameters appended exactly as Ktor's `HttpRequestBuilder.parameter` did (10-7c): the same
 * encoding, in order; null values are skipped.
 */
fun urlWithQuery(base: String, vararg parameters: Pair<String, Any?>): String =
    com.valoser.futacha.shared.network.url.URLBuilder(base).apply {
        parameters.forEach { (name, value) -> if (value != null) this.parameters.append(name, value.toString()) }
    }.buildString()

/** A 2xx status (Ktor's `HttpStatusCode.isSuccess()`). */
val HttpResponseView.isSuccess: Boolean get() = status in 200..299

/** A GET through the port (10-7c; Ktor's `prepareGet(url) { headers }.execute { }`). */
suspend fun <T> FutachaHttp.get(
    url: String,
    headers: List<Pair<String, String>> = emptyList(),
    retry: RetryOwner = RetryOwner.Client,
    timeouts: HttpTimeouts? = null,
    block: suspend (HttpResponseView) -> T,
): T = execute(HttpRequestSpec(HttpMethodName.GET, url, headers, timeouts = timeouts, retry = retry), block)
