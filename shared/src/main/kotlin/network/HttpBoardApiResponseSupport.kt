package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.withinTimeFromTheCall
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.readResponseBody
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.http.HttpResponseView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext

private const val HTTP_BOARD_API_RESPONSE_READ_IDLE_TIMEOUT_MILLIS = 10_000L
private const val BOUNDED_HTTP_RESPONSE_READ_BUFFER_BYTES = 16 * 1024
private const val BOUNDED_HTTP_RESPONSE_MAX_ZERO_READ_RETRIES = 80
private const val BOUNDED_HTTP_RESPONSE_ZERO_READ_BACKOFF_MILLIS = 25L
private const val BOUNDED_HTTP_RESPONSE_TOTAL_TIMEOUT_MILLIS = 30_000L

/**
 * A response body read chunk by chunk, so the bounded readers below run on the app's port
 * ([HttpResponseView], 10-7; Ktor's HttpResponse until 10-9). [read] returns -1 at the end, null when no byte came within the idle time.
 */
internal interface BoundedBodyReader {
    val contentLength: Long?
    val contentType: String?
    suspend fun read(buffer: ByteArray, idleMillis: Long): Int?
    fun cancel()
}

/**
 * The port's body is a blocking source: each read runs on IO, and a read that outlasts the idle time (or whose caller
 * is cancelled or out of budget) is ended by cancelling the response, which fails the blocked read.
 */
private class ViewBodyReader(private val response: HttpResponseView) : BoundedBodyReader {
    private val source by lazy { response.body }
    override val contentLength: Long? get() = response.contentLength ?: response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    override val contentType: String? get() = response.headers[HttpHeaders.ContentType]
    override suspend fun read(buffer: ByteArray, idleMillis: Long): Int? = coroutineScope {
        val src = source
        val pending = async(Dispatchers.IO) { runCatching { src.read(buffer, 0, buffer.size) } }
        val result = try {
            withTimeoutOrNull(idleMillis) { pending.await() }
        } catch (e: CancellationException) {
            close()
            throw e
        }
        if (result == null) {
            close()
            null
        } else {
            result.getOrElse { failure -> throw failure }
        }
    }
    private fun close() = response.cancel()
    override fun cancel() = close()
}

internal fun HttpResponseView.boundedReader(): BoundedBodyReader = ViewBodyReader(this)

/**
 * Which answers' bodies a read of a [HttpResponseView] takes. No default: every read says it (a 503's short body passed
 * the network-information check as a host name, as no one looked at the status before reading).
 */
internal sealed interface BodyStatuses {
    /** The body of a 2xx answer only: any other status is [HttpStatusException] before a byte is read. */
    data object SuccessOnly : BodyStatuses

    /** Any status: the caller reads a failure's body on purpose and looks at the status itself ([reason] says why). */
    class AnyStatus(val reason: String) : BodyStatuses
}

/** An answer whose status the read did not take ([BodyStatuses.SuccessOnly]). An [IOException], like a failed read. */
class HttpStatusException(val status: Int) : IOException("HTTP $status")

private fun HttpResponseView.takenBy(statuses: BodyStatuses) {
    when (statuses) {
        BodyStatuses.SuccessOnly -> if (status !in 200..299) throw HttpStatusException(status)
        is BodyStatuses.AnyStatus -> Unit
    }
}

/**
 * Shared bounded body reader for non-BoardApi HTTP features.
 *
 * Checking Content-Length alone is insufficient because the header is optional
 * and can be incorrect. Keep every compatibility/search response bounded while
 * it is being consumed so a malformed endpoint cannot allocate an unbounded
 * ByteArray before the caller gets a chance to validate it.
 */
internal suspend fun readBoundedHttpResponseBytes(
    response: HttpResponseView,
    statuses: BodyStatuses,
    maxBytes: Int,
    totalTimeoutMillis: Long = BOUNDED_HTTP_RESPONSE_TOTAL_TIMEOUT_MILLIS
): ByteArray {
    response.takenBy(statuses)
    return readBoundedHttpResponseBytes(response.boundedReader(), maxBytes, totalTimeoutMillis)
}

internal suspend fun readBoundedHttpResponseBytes(
    response: BoundedBodyReader,
    maxBytes: Int,
    totalTimeoutMillis: Long = BOUNDED_HTTP_RESPONSE_TOTAL_TIMEOUT_MILLIS
): ByteArray = readHttpBoardApiResponseBytesWithLimit(
    response = response,
    maxBytes = maxBytes,
    responseReadBufferBytes = minOf(BOUNDED_HTTP_RESPONSE_READ_BUFFER_BYTES, maxBytes.coerceAtLeast(1)),
    maxZeroReadRetries = BOUNDED_HTTP_RESPONSE_MAX_ZERO_READ_RETRIES,
    zeroReadBackoffMillis = BOUNDED_HTTP_RESPONSE_ZERO_READ_BACKOFF_MILLIS,
    responseTotalTimeoutMillis = totalTimeoutMillis
)

/**
 * The first [maxBytes] of a body (fewer when it ends earlier), and the rest is not received: for a read that needs only
 * the start of a file (an image's header) and asks for it with `Range: bytes=0-…`. A server that ignores the Range and
 * answers 200 with the whole file gives the same start as a 206, never a refusal for its size. What is taken from the
 * network is at most [maxBytes] plus one read buffer, and the connection is closed after it
 * (`HeadOnlyRangeReadArchitectureTest` keeps every ranged head read on this reader).
 */
internal suspend fun readHttpResponsePrefixBytes(
    response: HttpResponseView,
    statuses: BodyStatuses,
    maxBytes: Int,
    totalTimeoutMillis: Long = BOUNDED_HTTP_RESPONSE_TOTAL_TIMEOUT_MILLIS
): ByteArray {
    response.takenBy(statuses)
    return readHttpBoardApiResponseHeadBytesWithLimit(
        response = response.boundedReader(),
        maxLines = 0,
        maxBytes = maxBytes,
        responseReadBufferBytes = minOf(BOUNDED_HTTP_RESPONSE_READ_BUFFER_BYTES, maxBytes.coerceAtLeast(1)),
        maxZeroReadRetries = BOUNDED_HTTP_RESPONSE_MAX_ZERO_READ_RETRIES,
        zeroReadBackoffMillis = BOUNDED_HTTP_RESPONSE_ZERO_READ_BACKOFF_MILLIS,
        responseTotalTimeoutMillis = totalTimeoutMillis,
        truncateAtMaxBytes = true
    )
}

internal suspend fun readBoundedHttpResponseText(
    response: HttpResponseView,
    statuses: BodyStatuses,
    maxBytes: Int,
    totalTimeoutMillis: Long = BOUNDED_HTTP_RESPONSE_TOTAL_TIMEOUT_MILLIS
): String {
    response.takenBy(statuses)
    return readBoundedHttpResponseText(response.boundedReader(), maxBytes, totalTimeoutMillis)
}

internal suspend fun readBoundedHttpResponseText(
    response: BoundedBodyReader,
    maxBytes: Int,
    totalTimeoutMillis: Long = BOUNDED_HTTP_RESPONSE_TOTAL_TIMEOUT_MILLIS
): String {
    val bytes = readBoundedHttpResponseBytes(response, maxBytes, totalTimeoutMillis)
    return withContext(AppDispatchers.parsing) {
        TextEncoding.decodeToString(bytes, response.contentType)
    }
}

internal suspend fun readHttpBoardApiResponseBodyAsString(
    response: HttpResponseView,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String = readHttpBoardApiResponseBodyAsString(response.boundedReader(), maxBytes, responseReadBufferBytes, maxZeroReadRetries, zeroReadBackoffMillis, responseTotalTimeoutMillis)

internal suspend fun readHttpBoardApiResponseBodyAsString(
    response: BoundedBodyReader,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String {
    val bytes = readHttpBoardApiResponseBytesWithLimit(
        response = response,
        maxBytes = maxBytes,
        responseReadBufferBytes = responseReadBufferBytes,
        maxZeroReadRetries = maxZeroReadRetries,
        zeroReadBackoffMillis = zeroReadBackoffMillis,
        responseTotalTimeoutMillis = responseTotalTimeoutMillis
    )
    return withContext(AppDispatchers.parsing) {
        TextEncoding.decodeToString(bytes, response.contentType)
    }
}

internal suspend fun readHttpBoardApiResponseHeadAsString(
    response: HttpResponseView,
    maxLines: Int,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String = readHttpBoardApiResponseHeadAsString(response.boundedReader(), maxLines, maxBytes, responseReadBufferBytes, maxZeroReadRetries, zeroReadBackoffMillis, responseTotalTimeoutMillis)

internal suspend fun readHttpBoardApiResponseHeadAsString(
    response: BoundedBodyReader,
    maxLines: Int,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String {
    val bytes = readHttpBoardApiResponseHeadBytesWithLimit(
        response = response,
        maxLines = maxLines,
        maxBytes = maxBytes,
        responseReadBufferBytes = responseReadBufferBytes,
        maxZeroReadRetries = maxZeroReadRetries,
        zeroReadBackoffMillis = zeroReadBackoffMillis,
        responseTotalTimeoutMillis = responseTotalTimeoutMillis
    )
    return withContext(AppDispatchers.parsing) {
        TextEncoding.decodeToString(bytes, response.contentType).trimEnd('\n', '\r')
    }
}

internal suspend fun readHttpBoardApiResponseBytesWithLimit(
    response: BoundedBodyReader,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): ByteArray {
    require(maxBytes > 0) { "maxBytes must be positive" }
    require(responseReadBufferBytes > 0) { "responseReadBufferBytes must be positive" }
    require(maxZeroReadRetries > 0) { "maxZeroReadRetries must be positive" }
    require(responseTotalTimeoutMillis > 0L) { "responseTotalTimeoutMillis must be positive" }
    val contentLength = response.contentLength
    if (contentLength != null && contentLength > maxBytes) {
        throw NetworkException("Response size exceeds maximum allowed ($maxBytes bytes)")
    }
    // withTimeoutOrNull returns null only for its own deadline. A plain
    // withTimeout reported this internal budget as TimeoutCancellationException,
    // which callers rethrow as a cancellation of their own work (spinners
    // that never stop, a search that silently ends). The time counts from the call and runs on the IO threads' clock
    // (withinTimeFromTheCall).
    return withinTimeFromTheCall(AppDispatchers.io, responseTotalTimeoutMillis) {
        val buffer = ByteArray(responseReadBufferBytes)
        var output = ByteArray(
            initialHttpBoardApiResponseBodyBufferSize(
                contentLength = contentLength,
                maxBytes = maxBytes,
                fallbackBufferBytes = responseReadBufferBytes
            )
        )
        var totalBytes = 0
        var zeroReadCount = 0
        var readLoopCount = 0L
        var fullyConsumed = false
        try {
            while (true) {
                coroutineContext.ensureActive()
                val read = response.read(buffer, httpBoardApiResponseReadIdleTimeout(responseTotalTimeoutMillis)) ?: throw httpBoardApiResponseReadStalled("body")
                if (read == -1) {
                    fullyConsumed = true
                    break
                }
                if (read == 0) {
                    zeroReadCount += 1
                    if (zeroReadCount >= maxZeroReadRetries) {
                        throw httpBoardApiResponseReadStalled("body")
                    }
                    delay(zeroReadBackoffMillis)
                    continue
                }

                zeroReadCount = 0
                if (read > maxBytes - totalBytes) {
                    throw NetworkException("Response size exceeds maximum allowed ($maxBytes bytes)")
                }
                val requiredSize = totalBytes + read
                if (requiredSize > output.size) {
                    val newSize = grownHttpBoardApiResponseBufferSize(
                        contentLength = contentLength,
                        currentSize = output.size,
                        requiredSize = requiredSize,
                        maxBytes = maxBytes,
                        minimumGrowthSize = responseReadBufferBytes
                    )
                    if (newSize < requiredSize) {
                        throw NetworkException("Failed to expand response buffer safely")
                    }
                    output = output.copyOf(newSize)
                }
                buffer.copyInto(output, destinationOffset = totalBytes, startIndex = 0, endIndex = read)
                totalBytes = requiredSize
                readLoopCount += 1
                if (readLoopCount % 32L == 0L) {
                    yield()
                }
            }
            if (totalBytes == output.size) {
                output
            } else {
                output.copyOf(totalBytes)
            }
        } finally {
            if (!fullyConsumed) {
                response.cancel()
            }
        }
    } ?: throw httpBoardApiResponseReadTimeout("body", responseTotalTimeoutMillis)
}

/**
 * The read budget expired: a network failure (retryable like other I/O
 * errors), not a cancellation of the caller.
 */
internal fun httpBoardApiResponseReadStalled(part: String): NetworkException {
    val message = "Response $part read stalled"
    return NetworkException(message, cause = IOException(message))
}

internal fun httpBoardApiResponseReadTimeout(part: String, timeoutMillis: Long): NetworkException {
    val message = "Response $part read timed out after $timeoutMillis ms"
    return NetworkException(message, cause = IOException(message))
}

internal suspend fun readHttpBoardApiResponseHeadBytesWithLimit(
    response: BoundedBodyReader,
    maxLines: Int,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long,
    /** Return the first [maxBytes] instead of failing when the head is longer. */
    truncateAtMaxBytes: Boolean = false
): ByteArray {
    require(maxBytes > 0) { "maxBytes must be positive" }
    require(responseReadBufferBytes > 0) { "responseReadBufferBytes must be positive" }
    require(maxZeroReadRetries > 0) { "maxZeroReadRetries must be positive" }
    require(responseTotalTimeoutMillis > 0L) { "responseTotalTimeoutMillis must be positive" }
    if (maxLines <= 0 && !truncateAtMaxBytes) {
        return readHttpBoardApiResponseBytesWithLimit(
            response = response,
            maxBytes = maxBytes,
            responseReadBufferBytes = responseReadBufferBytes,
            maxZeroReadRetries = maxZeroReadRetries,
            zeroReadBackoffMillis = zeroReadBackoffMillis,
            responseTotalTimeoutMillis = responseTotalTimeoutMillis
        )
    }
    val effectiveMaxLines = if (maxLines <= 0) Int.MAX_VALUE else maxLines
    // The time counts from the call and runs on the IO threads' clock (withinTimeFromTheCall).
    return withinTimeFromTheCall(AppDispatchers.io, responseTotalTimeoutMillis) {
        val buffer = ByteArray(responseReadBufferBytes)
        var output = ByteArray(minOf(responseReadBufferBytes, maxBytes))
        var totalBytes = 0
        var lineCount = 0
        var zeroReadCount = 0
        var readLoopCount = 0L
        var fullyConsumed = false
        try {
            reading@ while (true) {
                coroutineContext.ensureActive()
                val read = response.read(buffer, httpBoardApiResponseReadIdleTimeout(responseTotalTimeoutMillis)) ?: throw httpBoardApiResponseReadStalled("head")
                if (read == -1) {
                    fullyConsumed = true
                    break
                }
                if (read == 0) {
                    zeroReadCount += 1
                    if (zeroReadCount >= maxZeroReadRetries) {
                        throw httpBoardApiResponseReadStalled("head")
                    }
                    delay(zeroReadBackoffMillis)
                    continue
                }

                zeroReadCount = 0
                var writeCount = read
                for (i in 0 until read) {
                    if (buffer[i] == '\n'.code.toByte()) {
                        lineCount += 1
                        if (lineCount >= effectiveMaxLines) {
                            writeCount = i + 1
                            break
                        }
                    }
                }
                var reachedByteLimit = false
                if (writeCount > maxBytes - totalBytes) {
                    if (!truncateAtMaxBytes) {
                        throw NetworkException("Response size exceeds maximum allowed ($maxBytes bytes)")
                    }
                    writeCount = maxBytes - totalBytes
                    reachedByteLimit = true
                }
                val requiredSize = totalBytes + writeCount
                if (requiredSize > output.size) {
                    val newSize = nextHttpBoardApiResponseBufferSize(
                        currentSize = output.size,
                        requiredSize = requiredSize,
                        maxBytes = maxBytes,
                        minimumGrowthSize = responseReadBufferBytes
                    )
                    if (newSize < requiredSize) {
                        throw NetworkException("Failed to expand response head buffer safely")
                    }
                    output = output.copyOf(newSize)
                }
                buffer.copyInto(output, destinationOffset = totalBytes, startIndex = 0, endIndex = writeCount)
                totalBytes = requiredSize
                if (lineCount >= effectiveMaxLines || reachedByteLimit) break@reading
                readLoopCount += 1
                if (readLoopCount % 32L == 0L) {
                    yield()
                }
            }
            if (totalBytes == output.size) {
                output
            } else {
                output.copyOf(totalBytes)
            }
        } finally {
            if (!fullyConsumed) {
                response.cancel()
            }
        }
    } ?: throw httpBoardApiResponseReadTimeout("head", responseTotalTimeoutMillis)
}

/**
 * The first array of a body whose length the server said: that length, but never more than
 * [OUTSIDE_SAID_LENGTH_FIRST_ARRAY_BYTES] before any byte came (an array sized from a length the outside said is made
 * only through this, SaidLengthArrayArchitectureTest). A server that said 20 MiB had 20 MiB made at once, before it
 * sent anything, for every request in flight. Once the first array is filled by bytes that came, it grows once to the
 * said length ([grownHttpBoardApiResponseBufferSize]): an honest body still needs about its own length (and the first
 * array), and a server must send 1 MiB before the rest is made.
 */
internal fun initialHttpBoardApiResponseBodyBufferSize(
    contentLength: Long?,
    maxBytes: Int,
    fallbackBufferBytes: Int
): Int {
    val fallback = minOf(
        fallbackBufferBytes.coerceAtLeast(1),
        maxBytes.coerceAtLeast(1)
    )
    val knownLength = contentLength ?: return fallback
    return if (knownLength in 0..maxBytes.toLong()) {
        minOf(knownLength, OUTSIDE_SAID_LENGTH_FIRST_ARRAY_BYTES.toLong()).toInt()
    } else {
        fallback
    }
}

/**
 * The next size of a body's array that [requiredSize] no longer fits: the said length once, when it fits there (the first
 * array filled by bytes that came), else doubling as [nextHttpBoardApiResponseBufferSize] does (a body longer than it said).
 */
internal fun grownHttpBoardApiResponseBufferSize(
    contentLength: Long?,
    currentSize: Int,
    requiredSize: Int,
    maxBytes: Int,
    minimumGrowthSize: Int,
): Int {
    val said = contentLength?.takeIf { it in requiredSize.toLong()..maxBytes.toLong() && it > currentSize }
    return said?.toInt() ?: nextHttpBoardApiResponseBufferSize(currentSize, requiredSize, maxBytes, minimumGrowthSize)
}

/** The most an array sized from a length the outside said may be before the bytes come. */
internal const val OUTSIDE_SAID_LENGTH_FIRST_ARRAY_BYTES = 1024 * 1024

internal fun nextHttpBoardApiResponseBufferSize(
    currentSize: Int,
    requiredSize: Int,
    maxBytes: Int,
    minimumGrowthSize: Int
): Int {
    if (requiredSize <= currentSize) return currentSize
    var newSize = if (currentSize > 0) {
        currentSize
    } else {
        minOf(minimumGrowthSize.coerceAtLeast(1), maxBytes.coerceAtLeast(1))
    }
    while (newSize < requiredSize) {
        val doubled = (newSize.toLong() * 2L)
            .coerceAtMost(maxBytes.toLong())
            .toInt()
        if (doubled <= newSize) break
        newSize = doubled
    }
    return newSize
}

private fun httpBoardApiResponseReadIdleTimeout(responseTotalTimeoutMillis: Long): Long {
    return HTTP_BOARD_API_RESPONSE_READ_IDLE_TIMEOUT_MILLIS
        .coerceAtMost(responseTotalTimeoutMillis)
        .coerceAtLeast(1L)
}

internal suspend fun readSmallHttpBoardApiResponseSummary(
    response: HttpResponseView,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String? = readSmallHttpBoardApiResponseSummary(response.boundedReader(), responseReadBufferBytes, maxZeroReadRetries, zeroReadBackoffMillis, responseTotalTimeoutMillis)

internal suspend fun readSmallHttpBoardApiResponseSummary(
    response: BoundedBodyReader,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String? {
    val decoded = readSmallHttpBoardApiResponseBody(
        response = response,
        responseReadBufferBytes = responseReadBufferBytes,
        maxZeroReadRetries = maxZeroReadRetries,
        zeroReadBackoffMillis = zeroReadBackoffMillis,
        responseTotalTimeoutMillis = responseTotalTimeoutMillis
    ) ?: return null
    return summarizeSmallHttpBoardApiResponseBody(decoded)
}

/** The first non-blank line of a small response, cut to 160 characters (what the refusal messages show). */
internal fun summarizeSmallHttpBoardApiResponseBody(decoded: String): String? =
    decoded
        .trim()
        .lineSequence()
        .firstOrNull { it.isNotBlank() }
        ?.cutText(160)

/** The decoded body of a small response (at most 64 KiB), or null when it cannot be read. */
internal suspend fun readSmallHttpBoardApiResponseBody(
    response: HttpResponseView,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String? = readSmallHttpBoardApiResponseBody(response.boundedReader(), responseReadBufferBytes, maxZeroReadRetries, zeroReadBackoffMillis, responseTotalTimeoutMillis)

internal suspend fun readSmallHttpBoardApiResponseBody(
    response: BoundedBodyReader,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String? {
    return try {
        readSmallHttpBoardApiResponseBodyOrThrow(
            response = response,
            responseReadBufferBytes = responseReadBufferBytes,
            maxZeroReadRetries = maxZeroReadRetries,
            zeroReadBackoffMillis = zeroReadBackoffMillis,
            responseTotalTimeoutMillis = responseTotalTimeoutMillis
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

/**
 * The decoded body of a small response (at most 64 KiB). A body that cannot be read (cut off,
 * larger, undecodable) throws instead of looking empty: the answer to a deletion or a vote the
 * server may already have applied must not read as "no text" when it is unknown (L83).
 */
internal suspend fun readSmallHttpBoardApiResponseBodyOrThrow(
    response: HttpResponseView,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String = readSmallHttpBoardApiResponseBodyOrThrow(response.boundedReader(), responseReadBufferBytes, maxZeroReadRetries, zeroReadBackoffMillis, responseTotalTimeoutMillis)

internal suspend fun readSmallHttpBoardApiResponseBodyOrThrow(
    response: BoundedBodyReader,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String {
    val bytes = readHttpBoardApiResponseBytesWithLimit(
        response = response,
        maxBytes = 64 * 1024,
        responseReadBufferBytes = responseReadBufferBytes,
        maxZeroReadRetries = maxZeroReadRetries,
        zeroReadBackoffMillis = zeroReadBackoffMillis,
        responseTotalTimeoutMillis = responseTotalTimeoutMillis
    )
    return TextEncoding.decodeToString(bytes, response.contentType)
}

/** The first [maxBytes] of a body (fewer when it ends earlier), decoded; the rest is not received. */
internal suspend fun readHttpBoardApiResponsePrefixAsString(
    response: HttpResponseView,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String = readHttpBoardApiResponsePrefixAsString(response.boundedReader(), maxBytes, responseReadBufferBytes, maxZeroReadRetries, zeroReadBackoffMillis, responseTotalTimeoutMillis)

internal suspend fun readHttpBoardApiResponsePrefixAsString(
    response: BoundedBodyReader,
    maxBytes: Int,
    responseReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    responseTotalTimeoutMillis: Long
): String {
    val bytes = readHttpBoardApiResponseHeadBytesWithLimit(
        response = response,
        maxLines = 0,
        maxBytes = maxBytes,
        responseReadBufferBytes = responseReadBufferBytes,
        maxZeroReadRetries = maxZeroReadRetries,
        zeroReadBackoffMillis = zeroReadBackoffMillis,
        responseTotalTimeoutMillis = responseTotalTimeoutMillis,
        truncateAtMaxBytes = true
    )
    // A cut inside a multi-byte character would make strict UTF-8 detection
    // fail and decode the whole prefix as Shift_JIS. Cut at the last line
    // break instead (0x0A is never part of a UTF-8 or Shift_JIS character).
    val lastNewline = if (bytes.size >= maxBytes) bytes.lastIndexOf('\n'.code.toByte()) else -1
    val complete = if (lastNewline >= 0) bytes.copyOf(lastNewline + 1) else bytes
    return withContext(AppDispatchers.parsing) {
        TextEncoding.decodeToString(complete, response.contentType)
    }
}
