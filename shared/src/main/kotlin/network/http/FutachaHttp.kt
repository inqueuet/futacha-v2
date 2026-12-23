package com.valoser.futacha.shared.network.http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource
import okio.Sink
import java.io.IOException

/**
 * The app's own HTTP port (Phase 10 design 10-3). Neither Ktor nor OkHttp types appear here, so callers do not
 * depend on the stack behind it: [OkHttpFutachaHttp] (10-4; the only one since Ktor was removed in 10-9).
 *
 * The response body can only be read inside [execute]'s block. When the block ends (normally, by an exception or by
 * cancellation) the response is closed off the main thread, on IO and not cancellable.
 */
interface FutachaHttp {
    suspend fun <T> execute(request: HttpRequestSpec, block: suspend (HttpResponseView) -> T): T
}

enum class HttpMethodName { GET, HEAD, POST, PUT, DELETE, OPTIONS }

/** Who retries a failed read: the client's automatic retry (GET/HEAD/OPTIONS only), or the caller itself. */
enum class RetryOwner {
    Client,

    /** The caller retries on its own ; the client must not. */
    Caller,
}

/** Per-request timeout overrides (for example a large file); null keeps the client's value. */
data class HttpTimeouts(
    val requestMillis: Long? = null,
    val connectMillis: Long? = null,
    val socketMillis: Long? = null,
)

data class HttpRequestSpec(
    val method: HttpMethodName,
    val url: String,
    val headers: List<Pair<String, String>> = emptyList(),
    val body: HttpBodySpec? = null,
    val timeouts: HttpTimeouts? = null,
    val retry: RetryOwner = RetryOwner.Client,
    /**
     * The cookie transaction the request belongs to (`PersistentCookieStorage.commitOnSuccess` and friends). The Ktor
     * implementation still takes it from the coroutine context; the OkHttp one (10-4) carries this value as a tag.
     */
    val cookieTransaction: Long? = null,
)

sealed class HttpBodySpec {
    abstract val contentType: String?

    class Text(val text: String, override val contentType: String = "text/plain; charset=UTF-8") : HttpBodySpec()

    class Bytes(val bytes: ByteArray, override val contentType: String? = null) : HttpBodySpec()

    /** application/x-www-form-urlencoded, in the given order. */
    class Form(val fields: List<Pair<String, String>>) : HttpBodySpec() {
        override val contentType: String get() = "application/x-www-form-urlencoded"
    }

    /** multipart/form-data, in the given order (a post with an attachment). */
    class Multipart(val parts: List<MultipartPart>) : HttpBodySpec() {
        override val contentType: String get() = "multipart/form-data"
    }

    /** A file streamed from [open]; [length] when known. */
    class Stream(
        val length: Long?,
        override val contentType: String?,
        val open: () -> okio.Source,
    ) : HttpBodySpec()
}

/**
 * One part of a multipart body. [headers] are the part's own headers (for example `Content-Type` of a Shift_JIS text
 * field, or `Content-Disposition: filename="…"` of a file); the `name` goes into the part's Content-Disposition.
 */
sealed class MultipartPart {
    abstract val name: String
    abstract val headers: List<Pair<String, String>>

    class Text(
        override val name: String,
        val value: String,
        override val headers: List<Pair<String, String>> = emptyList(),
    ) : MultipartPart()

    class Binary(
        override val name: String,
        val bytes: ByteArray,
        override val headers: List<Pair<String, String>> = emptyList(),
    ) : MultipartPart()
}

/** Response headers, case-insensitive. */
interface HttpHeadersView {
    operator fun get(name: String): String?
    fun values(name: String): List<String>
    val names: Set<String>
}

interface HttpResponseView {
    val status: Int
    val headers: HttpHeadersView

    /** The URL of the last hop (after the redirects the client followed). */
    val finalUrl: String

    /** Null when unknown. */
    val contentLength: Long?

    /** Read it only inside [FutachaHttp.execute]'s block. Never closed by a reader: [cancel] ends it early. */
    val body: BufferedSource

    /**
     * Ends the response early, from any thread, at once: the call is cancelled, its connection shut, and a read blocked
     * in [body] fails. Never blocks and never fails. A reader closed the body from its own thread instead (the main one
     * at times, where a TLS close may write) while another thread was blocked reading it (ResponseCancelArchitectureTest).
     */
    fun cancel()
}

/** The body is larger than the caller allows. An [IOException], like any other failed read. */
class ResponseTooLargeException(val limit: Long) : IOException("Response body exceeds $limit bytes")

internal const val FUTACHA_HTTP_READ_CHUNK_BYTES = 64L * 1024L

/**
 * Reads the whole body, failing with [ResponseTooLargeException] past [max] bytes. Reads on IO and checks for
 * cancellation every 64 KB. A body cut off mid-way is an [IOException] (never a CancellationException).
 */
suspend fun HttpResponseView.readBytesCapped(max: Long): ByteArray {
    val buffer = Buffer()
    copyToCapped(buffer, max)
    return buffer.readByteArray()
}

/** Copies the body into [sink] (not closed) with the same rules as [readBytesCapped]; returns the bytes copied. */
suspend fun HttpResponseView.copyToCapped(sink: Sink, max: Long): Long {
    require(max >= 0) { "max must not be negative" }
    contentLength?.let { if (it > max) throw ResponseTooLargeException(max) }
    val source = body
    return withContext(Dispatchers.IO) {
        val chunk = Buffer()
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = try {
                source.read(chunk, FUTACHA_HTTP_READ_CHUNK_BYTES)
            } catch (e: IOException) {
                // The body closed because the caller was cancelled (OkHttpFutachaHttp) is a cancellation, not a failure.
                currentCoroutineContext().ensureActive()
                throw e
            } catch (e: Exception) {
                // A stack that reports a cut body as something else (Ktor: a cancellation of the channel) must
                // still look like a failed read to the caller.
                if (e is kotlinx.coroutines.CancellationException) currentCoroutineContext().ensureActive()
                throw IOException("Response body read failed", e)
            }
            if (read == -1L) break
            total += read
            if (total > max) throw ResponseTooLargeException(max)
            sink.write(chunk, read)
        }
        sink.flush()
        total
    }
}
