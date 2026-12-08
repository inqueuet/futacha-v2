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
fun httpStatusText(code: Int): String = com.valoser.futacha.shared.network.web.HttpStatusCode.fromValue(code).toString()

/**
 * [base] with the query parameters appended exactly as Ktor's `HttpRequestBuilder.parameter` did (10-7c): the same
 * encoding, in order; null values are skipped.
 */
fun urlWithQuery(base: String, vararg parameters: Pair<String, Any?>): String =
    com.valoser.futacha.shared.network.web.URLBuilder(base).apply {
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
