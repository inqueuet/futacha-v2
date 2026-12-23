package com.valoser.futacha.shared.ui.image

import androidx.core.graphics.scale
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaDataSource
import android.os.Build
import android.os.SystemClock
import com.valoser.futacha.shared.network.AmbiguousRequestUrlException
import com.valoser.futacha.shared.network.isAmbiguousRequestUrl
import com.valoser.futacha.shared.network.url.URLBuilder
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The first frame of a remote video, read by [MediaMetadataRetriever] through a bounded random-access data source. The retriever reads only the
 * ranges it needs, where Coil's network fetcher + VideoFrameDecoder would download the whole file into the disk cache
 * first: an あぷ小 video of tens of MB for one thumbnail (audit 2026-11-17 M4). As iOS's AVFoundation path does.
 */
internal class AndroidRemoteVideoFrameFetcher(
    private val url: String,
    private val options: Options,
    private val client: OkHttpClient,
) : Fetcher {
    override suspend fun fetch(): FetchResult = remoteVideoFramePermits.withPermit {
        check(options.networkCachePolicy.readEnabled) { "Network access is disabled" }
        var owned: Bitmap? = null
        val source = RemoteVideoRangeSource(url, client)
        try {
            val bitmap = kotlinx.coroutines.coroutineScope {
                // A cancel closes the source at once, which cancels the range in flight; the blocking read then ends.
                val closeOnCancel = launch { try { kotlinx.coroutines.awaitCancellation() } finally { source.close() } }
                try {
                    withContext(Dispatchers.IO) { readFirstFrame(source, options).also { owned = it } }
                } finally {
                    closeOnCancel.cancel()
                }
            } ?: error("No frame could be read from $url")
            currentCoroutineContext().ensureActive()
            ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.NETWORK).also { owned = null }
        } finally { owned?.recycle() }
    }

    /** [client] is the app's image OkHttpClient: the URL guard, cookies, identity and the image policy on every hop. */
    class Factory(private val client: OkHttpClient) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val raw = data.toString()
            return if (isRemoteVideoThumbnailUrl(raw)) AndroidRemoteVideoFrameFetcher(raw, options, client) else null
        }
    }
}

private val remoteVideoFramePermits = Semaphore(2)
private val REMOTE_VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "webm")

/** An http(s) URL whose path ends in a video extension. */
internal fun isRemoteVideoThumbnailUrl(raw: String): Boolean {
    val lower = raw.trim().lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    val path = lower.substringBefore('#').substringBefore('?')
    return path.substringAfterLast('/').substringAfterLast('.', "") in REMOTE_VIDEO_EXTENSIONS
}

private fun readFirstFrame(source: RemoteVideoRangeSource, options: Options): Bitmap? {
    val retriever = MediaMetadataRetriever()
    var frame: Bitmap? = null
    try {
        retriever.setDataSource(source)
        val width = options.size.width.pxOrElse { 512 }.coerceIn(1, 2048)
        val height = options.size.height.pxOrElse { 512 }.coerceIn(1, 2048)
        val decoded = if (Build.VERSION.SDK_INT >= 27) {
            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height)
        } else retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        frame = decoded
        val image = decoded ?: return null
        if (image.width <= width && image.height <= height) return image.also { frame = null }
        val scale = minOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val scaled = image.scale(
            (image.width * scale).toInt().coerceAtLeast(1), (image.height * scale).toInt().coerceAtLeast(1), filter = true
        )
        if (scaled !== image) image.recycle()
        frame = null
        return scaled
    } catch (e: Exception) {
        return null
    } finally {
        frame?.recycle()
        val _ = runCatching { retriever.release() }
        source.close()
    }
}

/**
 * Random-access ranges rather than a native URL connection: every network read has a deadline and byte budget. Each
 * range is a GET through [client], the app's image OkHttpClient (2026-12-09: it was an HttpURLConnection before), so
 * the URL guard, cookies, identity and the image request policy apply to the first request and to every redirect hop.
 *
 * No lock is held across a read: the retriever reads from one thread, and [close] (which the fetch's cancel calls) cancels the
 * range in flight at once. The reads held the source's monitor for up to 5 s each, so a close after a cancelled
 * thumbnail waited for the network, and its place among the two allowed stayed taken.
 */
internal class RemoteVideoRangeSource(
    private val url: String,
    private val client: OkHttpClient,
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime,
) : MediaDataSource() {
    private val deadline = nowMillis() + 20_000
    private var totalRead = 0L
    @Volatile private var length = -1L
    @Volatile private var closed = false
    private var cachedAt = -1L
    @Volatile private var cached = ByteArray(0)
    private val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)

    private fun remainingMillis(): Int {
        if (closed) throw IOException("Video thumbnail cancelled")
        val left = deadline - nowMillis()
        if (left <= 0) throw IOException("Video thumbnail timed out")
        return minOf(left, 5_000).toInt()
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        remainingMillis()
        if (position < 0 || offset < 0 || size < 0 || offset > buffer.size - size) throw IOException("Invalid video range")
        if (size == 0) return 0
        if (length >= 0 && position >= length) return -1
        if (position < cachedAt || position >= cachedAt + cached.size) readRange(position)
        val start = (position - cachedAt).toInt()
        val count = minOf(size, cached.size - start)
        if (count <= 0) return -1
        cached.copyInto(buffer, offset, start, start + count)
        return count
    }

    private fun readRange(position: Long) {
        if (isAmbiguousRequestUrl(URLBuilder(url))) throw AmbiguousRequestUrlException("Refused an ambiguous request URL")
        val request = try {
            Request.Builder().url(url).get()
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=$position-${position + RANGE_BYTES - 1}")
                .build()
        } catch (e: IllegalArgumentException) {
            throw IOException("Invalid video URL", e)
        }
        val call = client.newCall(request)
        // The whole range (connect, redirect hops and body) ends within this read's share of the deadline.
        call.timeout().timeout(remainingMillis().toLong(), TimeUnit.MILLISECONDS)
        activeCall.set(call)
        // A close between the check above and the set: the call is cancelled here, as close would have.
        if (closed) call.cancel()
        try {
            readRangeOf(call, position)
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun readRangeOf(call: okhttp3.Call, position: Long) {
        call.execute().use { response ->
            val status = response.code
            if (status == 206) {
                val match = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty())
                    ?: throw IOException("Missing video content range")
                if (match.groupValues[1].toLong() != position) throw IOException("Wrong video range")
                length = match.groupValues[3].toLong()
            } else if (status == 200 && position == 0L) {
                length = response.body.contentLength()
            } else throw IOException("Video range unavailable")
            val bytes = ByteArray(RANGE_BYTES)
            var used = 0
            response.body.byteStream().use { input ->
                while (used < bytes.size) {
                    remainingMillis()
                    val read = input.read(bytes, used, minOf(8192, bytes.size - used))
                    if (read < 0) break
                    if (read == 0) continue
                    used += read
                    totalRead += read
                    if (totalRead > 16L * 1024 * 1024) throw IOException("Video thumbnail byte limit exceeded")
                }
            }
            cachedAt = position
            cached = bytes.copyOf(used)
        }
    }

    override fun getSize(): Long {
        if (length < 0 && cachedAt < 0) readRange(0)
        return length
    }

    /** Takes no lock and waits for nothing: the range in flight is cancelled, and its reader ends with an IOException. */
    override fun close() {
        closed = true
        activeCall.getAndSet(null)?.cancel()
        cached = ByteArray(0)
    }
}

private const val RANGE_BYTES = 262_144
private val CONTENT_RANGE = Regex("""bytes (\p{Nd}+)-(\p{Nd}+)/(\p{Nd}+)""")
