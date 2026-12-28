package com.valoser.futacha.shared.media.source

import com.valoser.futacha.shared.network.http.retryAfterMillis
import coil3.network.HttpException
import coil3.network.NetworkHeaders
import coil3.network.NetworkResponse
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpTimeouts
import com.valoser.futacha.shared.network.http.readBodyChunk
import com.valoser.futacha.shared.media.transport.isRetryableImageConnectionFailure
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okio.BufferedSink
import okio.IOException
import kotlin.random.Random

private class OriginalMediaRejectedResponse(message: String) : IOException(message)
private class OriginalMediaIncompleteResponse : IOException("Original media response is incomplete")
private class OriginalMediaWriteFailure(cause: IOException) : IOException("Cannot write the original media file", cause)

/**
 * The original-media download over the app's port (10-7c; was KtorOriginalMediaDownloader). [transport] is the image
 * stack with the image request policy (`createKtorOriginalMediaDownloader` builds today's restricted media-only clone);
 * [onClose] releases it.
 */
class HttpOriginalMediaDownloader(
    private val transport: FutachaHttp,
    private val maxBytes: Long,
    private val waitBeforeRetry: suspend (Int, Throwable) -> Unit = { retry, failure ->
        val serverDelay = retryAfterMillis(
            (failure as? HttpException)?.response?.headers?.get(HttpHeaders.RetryAfter),
            kotlin.time.Clock.System.now().toEpochMilliseconds(),
            capMillis = 90_000,
        )
        delay(maxOf(serverDelay ?: 0, (1000L shl retry) + Random.nextLong(1000)))
    },
    private val onClose: () -> Unit = {},
) : OriginalMediaDownloader, AutoCloseable {
    init { require(maxBytes > 0) }

    override suspend fun download(request: OriginalMediaRequest, sink: BufferedSink): OriginalMediaInfo =
        download(request, sink) {}

    override suspend fun download(request: OriginalMediaRequest, sink: BufferedSink, onHeaders: (OriginalMediaInfo) -> Unit): OriginalMediaInfo {
        // One sequential transfer fills the shared prefix. Independent Range requests
        // could mix revisions or fetch the same bytes twice and are not accepted here.
        require(request.headers.keys.none { it.equals(HttpHeaders.Range, ignoreCase = true) })
        return transport.execute(HttpRequestSpec(
            HttpMethodName.GET,
            request.url,
            headers = request.headers.toList().filterNot { (name, _) -> name.equals(HttpHeaders.AcceptEncoding, ignoreCase = true) } +
                (HttpHeaders.AcceptEncoding to "identity"),
            // Shared with streaming saves: large originals may take longer than
            // the image client's total timeout. Connect/idle limits stay bounded.
            timeouts = HttpTimeouts(requestMillis = 15 * 60_000L),
        )) { response ->
            if (response.status != 200) {
                val headers = NetworkHeaders.Builder().apply {
                    response.headers.names.forEach { name -> set(name, response.headers.values(name)) }
                }.build()
                throw HttpException(NetworkResponse(code = response.status, headers = headers))
            }
            val encoding = response.headers[HttpHeaders.ContentEncoding]
            if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                throw OriginalMediaRejectedResponse("Encoded original media response is not supported")
            }
            val lengthHeader = response.headers[HttpHeaders.ContentLength]
            val declaredLength = lengthHeader?.toLongOrNull()
            if (lengthHeader != null && (declaredLength == null || declaredLength !in 1..maxBytes)) {
                throw OriginalMediaRejectedResponse("Original media Content-Length is invalid or exceeds the limit")
            }
            val requestLimit = request.downloadLimitBytes ?: Long.MAX_VALUE
            if (declaredLength != null && declaredLength > requestLimit) throw OriginalMediaOverLimit()
            val info = OriginalMediaInfo(
                mimeType = response.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim(),
                sizeBytes = declaredLength ?: -1L,
                etag = response.headers[HttpHeaders.ETag],
                resolvedUrl = response.finalUrl,
                cacheable = response.headers.values(HttpHeaders.CacheControl)
                    .flatMap { it.split(',') }.none { it.trim().equals("no-store", ignoreCase = true) }
            )
            onHeaders(info)
            var received = 0L
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                // Reads that give nothing are waited through and end with a failure (they went round until cancelled).
                val count = com.valoser.futacha.shared.util.readWaitingThroughEmptyReads { response.readBodyChunk(buffer) }
                if (count < 0) break
                if (count > maxBytes - received) throw OriginalMediaRejectedResponse("Original media exceeds the size limit")
                if (count > requestLimit - received) throw OriginalMediaOverLimit()
                try { sink.write(buffer, 0, count); sink.emit() }
                catch (failure: IOException) { throw OriginalMediaWriteFailure(failure) }
                received += count
            }
            if (received == 0L || (declaredLength != null && declaredLength != received)) {
                throw OriginalMediaIncompleteResponse()
            }
            info.copy(sizeBytes = received)
        }
    }

    override suspend fun retryAfter(retry: Int, failure: Throwable): Boolean {
        if (failure is CancellationException) return false
        val retryable = when (failure) {
            is OriginalMediaRejectedResponse, is OriginalMediaWriteFailure, is OriginalMediaNotCached, is OriginalMediaOverLimit -> false
            is OriginalMediaIncompleteResponse -> true
            is HttpException -> failure.response.code in setOf(500, 502, 503, 504)
            else -> isRetryableImageConnectionFailure(failure)
        }
        if (retryable) waitBeforeRetry(retry, failure)
        return retryable
    }

    override fun close() { onClose() }
}
