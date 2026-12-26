@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.media.source.OriginalMediaSource
import com.valoser.futacha.shared.service.MediaSaveSource
import com.valoser.futacha.shared.service.OriginalMediaSaveFailure
import com.valoser.futacha.shared.service.withOriginalMediaSaveSourceOrElse
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.model.FileType
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.hasEpochDurationExceeded
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.describeUrlForLog
import com.valoser.futacha.shared.network.describeFailureForLog
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.HttpTimeouts
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.http.cancelBody
import com.valoser.futacha.shared.network.http.httpStatusText
import com.valoser.futacha.shared.network.http.isHttpRequestTimeout
import com.valoser.futacha.shared.network.http.readBodyChunk
import com.valoser.futacha.shared.network.http.MimeType
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock

internal data class ThreadSaveHtmlFetchRequest(
    val boardUrl: String,
    val threadId: String,
    val threadHtmlFetchTimeoutMillis: Long,
    val maxThreadHtmlBytes: Long,
    val streamReadBufferBytes: Int,
    val maxZeroReadRetries: Int,
    val zeroReadBackoffMillis: Long,
    val readIdleTimeoutMillis: Long
)

internal data class ThreadSaveMediaDownloadRequest(
    val url: String,
    val target: ThreadSaveStorageTarget,
    val boardPath: String,
    val requestType: ThreadSaveMediaRequestType,
    val postId: String,
    val startedAtMillis: Long,
    val mediaRequestTimeoutMillis: Long,
    val maxFileSizeBytes: Long,
    val maxSaveDurationMs: Long,
    val streamReadBufferBytes: Int,
    val maxZeroReadRetries: Int,
    val zeroReadBackoffMillis: Long,
    val readIdleTimeoutMillis: Long,
    val writeTimeoutMillis: Long,
    val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    val withMediaWriteLock: suspend (String, suspend () -> Long) -> Long,
    val useResponseMediaType: Boolean = false
)

internal data class ThreadSaveResponseStreamRequest(
    val binaryTarget: ThreadSaveBinaryWriteTarget,
    val startedAtMillis: Long,
    val streamReadBufferBytes: Int,
    val maxFileSizeBytes: Long,
    val maxZeroReadRetries: Int,
    val zeroReadBackoffMillis: Long,
    val readIdleTimeoutMillis: Long,
    val writeTimeoutMillis: Long,
    val maxSaveDurationMs: Long,
    val nowMillis: () -> Long,
    /**
     * A file is there already (an earlier save of this picture): the new one is written beside it and swapped in only
     * once whole, so a failed fetch keeps the earlier file (it used to be deleted first, and again on failure).
     */
    val replaceExisting: Boolean = false
)

/** What a streamed picture wrote: its size, and the path relative to its location when that is not the asked one. */
internal class ThreadSaveStreamedMedia(val bytes: Long, val writtenRelativePath: String?)

internal suspend fun fetchThreadSaveHtml(
    httpClient: FutachaHttp,
    request: ThreadSaveHtmlFetchRequest
): Result<String> = withContext(AppDispatchers.io) {
    try {
        val html = withSilenceLimitOrNull(request.threadHtmlFetchTimeoutMillis) {
            val threadUrl = BoardUrlResolver.resolveThreadUrl(request.boardUrl, request.threadId)
            // Streamed so the size limit applies while the page is received.
            httpClient.execute(HttpRequestSpec(
                HttpMethodName.GET,
                threadUrl,
                headers = listOf(HttpHeaders.Referrer to BoardUrlResolver.resolveBoardBaseUrl(request.boardUrl)),
            )) { response ->
                if (response.status == 404 || response.status == 410) {
                    throw ThreadSaveThreadGoneException(httpStatusText(response.status))
                }
                if (response.status !in 200..299) {
                    throw Exception("Fetch thread HTML failed: ${httpStatusText(response.status)}")
                }
                if (isPartialMediaResponse(response.status, response.headers["Content-Range"])) {
                    throw IllegalStateException("Fetch thread HTML returned only part of the page (HTTP ${response.status})")
                }
                val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (contentLength != null && contentLength > request.maxThreadHtmlBytes) {
                    throw IllegalStateException("Thread HTML is too large: ${contentLength / 1024}KB")
                }
                val bodyBytes = readThreadSaveResponseBytesWithLimit(
                    response = response,
                    maxBytes = request.maxThreadHtmlBytes.toInt(),
                    streamReadBufferBytes = request.streamReadBufferBytes,
                    maxZeroReadRetries = request.maxZeroReadRetries,
                    zeroReadBackoffMillis = request.zeroReadBackoffMillis,
                    readIdleTimeoutMillis = request.readIdleTimeoutMillis
                )
                TextEncoding.decodeToString(bodyBytes, response.headers[HttpHeaders.ContentType])
            }
        } ?: throw IllegalStateException(
            "Fetch thread HTML timed out after ${request.threadHtmlFetchTimeoutMillis}ms"
        )
        Result.success(html)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}

internal suspend fun readThreadSaveResponseBytesWithLimit(
    response: HttpResponseView,
    maxBytes: Int,
    streamReadBufferBytes: Int,
    maxZeroReadRetries: Int,
    zeroReadBackoffMillis: Long,
    readIdleTimeoutMillis: Long
): ByteArray {
    return readThreadSaveChannelBytes(
        readChunk = { buffer -> response.readBodyChunk(buffer, 0, buffer.size) },
        cancel = { response.cancelBody() },
        config = ThreadSaveChannelReadConfig(
            maxBytes = maxBytes,
            streamReadBufferBytes = streamReadBufferBytes,
            maxZeroReadRetries = maxZeroReadRetries,
            zeroReadBackoffMillis = zeroReadBackoffMillis,
            readIdleTimeoutMillis = readIdleTimeoutMillis,
            stalledMessage = "Thread HTML read stalled",
            oversizeMessage = { "Thread HTML is too large" },
            bufferExpandFailureMessage = "Failed to expand thread HTML buffer safely"
        )
    )
}

internal suspend fun streamThreadSaveSourceToStorage(
    source: MediaSaveSource,
    fileSystem: FileSystem,
    request: ThreadSaveResponseStreamRequest
): ThreadSaveStreamedMedia {
    // Nothing is removed before the write: a name known to be free is written in place, any other is replaced beside
    // it (a failed lookup read as "free" made this removal take the file that was there).
    val buffer = ByteArray(request.streamReadBufferBytes)
    var totalBytesRead = 0L
    var zeroReadCount = 0
    var readLoopCount = 0L

    // What went wrong on the way to the sink (the source, a limit, the size): anything else is the destination's failure.
    var beforeTheSink: Throwable? = null
    val written = try { writeThreadSaveBinaryStream(
        fileSystem = fileSystem,
        target = request.binaryTarget,
        writeTimeoutMillis = request.writeTimeoutMillis,
        replaceExisting = request.replaceExisting
    ) { sink ->
        try { while (true) {
            coroutineContext.ensureActive()
            val read = withTimeoutOrNull(request.readIdleTimeoutMillis) {
                source.read(buffer)
            } ?: throw IllegalStateException("Save aborted: media stream stalled")

            if (read == -1) break
            if (read == 0) {
                zeroReadCount += 1
                if (zeroReadCount >= request.maxZeroReadRetries) {
                    throw IllegalStateException("Save aborted: media stream stalled")
                }
                delay(request.zeroReadBackoffMillis)
                continue
            }

            zeroReadCount = 0
            val requiredSize = totalBytesRead + read
            if (requiredSize > request.maxFileSizeBytes) {
                throw ThreadSaveMediaDownloadFailure(
                    message = "Actual file size exceeds limit: ${requiredSize / 1024}KB",
                    retryable = false
                )
            }
            if (hasEpochDurationExceeded(
                    request.nowMillis(),
                    request.startedAtMillis,
                    request.maxSaveDurationMs
                )
            ) {
                throw IllegalStateException("Save aborted: exceeded time limit during download")
            }

            try { sink.write(buffer, 0, read) } catch (cancelled: CancellationException) { throw cancelled }
            catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { throw ThreadSaveMediaWriteFailure(failure) } // any failure of the write
            totalBytesRead = requiredSize

            readLoopCount += 1
            if (readLoopCount % 32L == 0L) {
                yield()
            }
        }
        // Inside the write, so a replacement that turns out empty or short is dropped, never swapped in.
        check(totalBytesRead > 0L) { "Downloaded media file is empty" }
        check(source.declaredSize <= 0 || totalBytesRead == source.declaredSize) { "Downloaded media file is incomplete" }
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // noted and thrown on
            if (failure !is ThreadSaveMediaWriteFailure) beforeTheSink = failure
            throw failure
        }
    } } catch (cancelled: CancellationException) { throw cancelled }
    catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // sorted by where it came from, and thrown on
        beforeTheSink?.let { throw failure }
        throw failure as? ThreadSaveMediaWriteFailure ?: ThreadSaveMediaWriteFailure(failure)
    }
    if (totalBytesRead <= 0L) {
        throw IllegalStateException("Downloaded media file is empty")
    }

    if (source.declaredSize > 0 && totalBytesRead != source.declaredSize) {
        throw IllegalStateException("Downloaded media file is incomplete")
    }
    return ThreadSaveStreamedMedia(totalBytesRead, written)
}

internal suspend fun downloadAndStoreThreadSaveMedia(
    httpClient: FutachaHttp,
    fileSystem: FileSystem,
    logTag: String,
    request: ThreadSaveMediaDownloadRequest,
    originalMediaSource: OriginalMediaSource? = null
): Result<ThreadSaveLocalFileInfo> = withContext(AppDispatchers.io) {
    try {
        Result.success(
            withThreadSaveMediaSource(httpClient, request, originalMediaSource) { source ->
                val contentLength = source.declaredSize
                if (contentLength > request.maxFileSizeBytes) {
                    throw ThreadSaveMediaDownloadFailure(
                        message = "File too large: ${contentLength / 1024}KB " +
                            "(max: ${request.maxFileSizeBytes / 1024}KB)",
                        retryable = false
                    )
                }

                val extension = if (request.useResponseMediaType) {
                    resolveNewsSavedMediaExtension(request.url, source.contentType).orEmpty()
                } else {
                    (getThreadSaveExtensionFromUrl(request.url)
                        ?: getThreadSaveExtensionFromContentType(source.contentType)).lowercase()
                }
                if (!isThreadSaveSupportedExtension(extension)) {
                    throw ThreadSaveMediaDownloadFailure(
                        message = "Unsupported file type: $extension",
                        retryable = false
                    )
                }

                val fileType = resolveThreadSaveFileType(request.requestType, extension)
                val fileName = resolveThreadSaveFileName(
                    url = request.url,
                    extension = extension,
                    postId = request.postId,
                    timestampMillis = request.nowMillis(),
                    replaceExtension = request.useResponseMediaType
                )
                val relativePath = buildThreadSaveRelativePath(request.boardPath, fileType, fileName)

                if (hasEpochDurationExceeded(
                        request.nowMillis(),
                        request.startedAtMillis,
                        request.maxSaveDurationMs
                    )
                ) {
                    throw IllegalStateException("Save aborted: exceeded time limit during download")
                }

                var savedRelativePath = relativePath
                val totalBytesRead = request.withMediaWriteLock(relativePath) {
                    val binaryTarget = resolveThreadSaveBinaryWriteTarget(request.target, relativePath)
                    val replaceExisting = threadSaveBinaryTargetExists(fileSystem, binaryTarget)
                    var completed = false
                    try {
                        val streamed = streamThreadSaveSourceToStorage(
                            source = source,
                            fileSystem = fileSystem,
                            request = ThreadSaveResponseStreamRequest(
                                binaryTarget = binaryTarget,
                                startedAtMillis = request.startedAtMillis,
                                streamReadBufferBytes = request.streamReadBufferBytes,
                                maxFileSizeBytes = request.maxFileSizeBytes,
                                maxZeroReadRetries = request.maxZeroReadRetries,
                                zeroReadBackoffMillis = request.zeroReadBackoffMillis,
                                readIdleTimeoutMillis = request.readIdleTimeoutMillis,
                                writeTimeoutMillis = request.writeTimeoutMillis,
                                maxSaveDurationMs = request.maxSaveDurationMs,
                                nowMillis = request.nowMillis,
                                replaceExisting = replaceExisting
                            )
                        )
                        completed = true
                        // A location that cannot swap in one step may keep the new file under a name of its own.
                        streamed.writtenRelativePath?.substringAfterLast('/')
                            ?.takeIf { it != relativePath.substringAfterLast('/') }
                            ?.let { name -> savedRelativePath = relativePath.substringBeforeLast('/', "").let { if (it.isEmpty()) name else "$it/$name" } }
                        streamed.bytes
                    } finally {
                        // Nothing is removed by name here: a replacement never touched the earlier file, and a failed
                        // in-place write removed the very file it made (another app may hold the name by now).
                        if (!completed) Logger.d("ThreadSave", "The write of $relativePath did not end")
                    }
                }

                ThreadSaveLocalFileInfo(
                    relativePath = savedRelativePath,
                    fileType = fileType,
                    byteSize = totalBytesRead
                )
            }
        )
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Logger.e(
            logTag,
            "Failed to download (${describeUrlForLog(request.url)}), type=${describeFailureForLog(t)}"
        )
        val notWritten = generateSequence(t) { it.cause }.take(8).firstOrNull { it is ThreadSaveMediaWriteFailure }
        Result.failure(if (notWritten != null) notWritten else if (t is OriginalMediaSaveFailure) {
            ThreadSaveMediaDownloadFailure(t.message ?: "Original media save failed", retryable = false, cause = t,
                httpStatus = threadSaveHttpStatusInCauses(t))
        } else t)
    }
}

/** Preserve the legacy request policy for thumbnails/videos and pre-network cache failures. */
private suspend fun <T> withThreadSaveMediaSource(
    httpClient: FutachaHttp,
    request: ThreadSaveMediaDownloadRequest,
    originalMediaSource: OriginalMediaSource?,
    block: suspend (MediaSaveSource) -> T
): T = withOriginalMediaSaveSourceOrElse(originalMediaSource, request.url, block) {
    // Streamed: the file goes to disk as it arrives instead of being buffered
    // whole first. A stalled connection fails after the former request timeout
    // without data; the overall limit stays the save's duration budget.
    try {
        httpClient.execute(HttpRequestSpec(
            HttpMethodName.GET,
            request.url,
            headers = listOf(HttpHeaders.Accept to "image/*,video/*;q=0.8,*/*;q=0.2"),
            timeouts = HttpTimeouts(
                requestMillis = request.maxSaveDurationMs,
                socketMillis = request.mediaRequestTimeoutMillis,
            ),
            // The saver retries each item itself (MAX_RETRIES); letting the
            // client's HttpRequestRetry retry too multiplied the attempts.
            retry = RetryOwner.Caller,
        )) { response ->
            if (response.status !in 200..299) {
                throw ThreadSaveMediaDownloadFailure(
                    message = "Download failed: ${httpStatusText(response.status)}",
                    retryable = isThreadSaveMediaHttpStatusRetryable(response.status),
                    httpStatus = response.status
                )
            }
            if (isPartialMediaResponse(response.status, response.headers["Content-Range"])) {
                // Only a part of the picture: not saved as if it were whole (asked again, as a dropped connection is).
                throw ThreadSaveMediaDownloadFailure(
                    message = "Download returned only part of the file (HTTP ${response.status})",
                    retryable = true,
                    httpStatus = response.status
                )
            }
            block(MediaSaveSource(
                contentType = response.headers[HttpHeaders.ContentType]?.let(MimeType::parseOrNull),
                declaredSize = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L,
                read = { response.readBodyChunk(it, 0, it.size) }
            ))
        }
    } catch (timeout: java.io.IOException) {
        if (!isHttpRequestTimeout(timeout)) throw timeout
        throw IllegalStateException("Download request timed out after ${request.mediaRequestTimeoutMillis}ms", timeout)
    }
}

/** The HTTP status behind a shared original-media failure (its downloader throws coil's HttpException), if any. */
internal fun threadSaveHttpStatusInCauses(error: Throwable): Int? {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 8) {
        if (current is coil3.network.HttpException) return current.response.code
        if (current is ThreadSaveMediaDownloadFailure && current.httpStatus != null) return current.httpStatus
        current = current.cause
        depth += 1
    }
    return null
}
