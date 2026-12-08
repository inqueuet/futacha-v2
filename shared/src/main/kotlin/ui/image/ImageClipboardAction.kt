package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.media.source.OriginalMediaNotCached
import com.valoser.futacha.shared.media.source.OriginalMediaRequest
import com.valoser.futacha.shared.media.source.originalMediaSourceOrNull
import com.valoser.futacha.shared.network.readBoundedHttpResponseBytes
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue


internal const val IMAGE_COPY_FAILED_MESSAGE = "画像をコピーできませんでした"

/**
 * A timeout is reported as [IMAGE_COPY_FAILED_MESSAGE], not as a cancellation: withTimeout's
 * TimeoutCancellationException is a CancellationException and the caller rethrows those without a
 * message (audit 2).
 */
internal suspend fun copyImageUrlToClipboard(
    client: FutachaHttp,
    url: String,
    writeImage: suspend (ByteArray) -> Unit = ::copyImageBytesToClipboard,
    timeoutMillis: Long = 30_000L
) {
    withTimeoutOrNull(timeoutMillis) { fetchAndWriteImage(client, url, writeImage) } ?: error(IMAGE_COPY_FAILED_MESSAGE)
}

/**
 * The shared original cache is only read, never filled: its download allows up to 512 MB before the size is
 * known, so anything not cached yet is fetched here with the 32 MB bound enforced while reading (audit 3).
 */
private suspend fun fetchAndWriteImage(client: FutachaHttp, url: String, writeImage: suspend (ByteArray) -> Unit) {
    val maximum = 32 * 1024 * 1024
    val cached = client.originalMediaSourceOrNull()?.let { source ->
        try {
            source.acquire(OriginalMediaRequest(url, allowNetwork = false)).use { lease ->
                require(lease.info.sizeBytes in 1..maximum.toLong()) { "コピーする画像が大きすぎます" }
                lease.readAt(0L, lease.info.sizeBytes.toInt())
            }
        } catch (_: OriginalMediaNotCached) {
            null
        }
    }
    val bytes = cached ?: client.execute(HttpRequestSpec(HttpMethodName.GET, url)) { response ->
        check(response.status in 200..299) { "画像を取得できませんでした" }
        readBoundedHttpResponseBytes(response, maximum)
    }
    writeImage(bytes)
}

/**
 * Web (http/https) images only: videos are not copied. GIF is copied as the file (image/gif) so the
 * animation is kept (Phase 9 follow-up). A URL without an image extension (e.g. a news preview image) is
 * allowed; the bytes decide (audit 2): [AndroidImageClipboard.writeClipboardFile] refuses anything but
 * JPEG / PNG / WebP / GIF.
 */
internal fun isImageCopyTarget(url: String?): Boolean {
    // Only web images: the copy fetches over HTTP, and a local path would be sent to http://localhost/ (audit 1).
    val scheme = url?.substringBefore("://", "")?.lowercase()
    if (scheme != "http" && scheme != "https") return false
    val path = url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "")
    val extension = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return extension !in com.valoser.futacha.shared.ui.compat.COMPAT_UPS_VIDEO_EXTENSIONS
}

/** "画像をコピー" for a mode's image actions; null when there is no client. One copy runs at a time. */
@androidx.compose.runtime.Composable
internal fun rememberImageCopyAction(client: FutachaHttp?, onMessage: (String) -> Unit): ((String) -> Unit)? {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val message by androidx.compose.runtime.rememberUpdatedState(onMessage)
    val busy = androidx.compose.runtime.remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    if (client == null) return null
    return androidx.compose.runtime.remember(client, scope) {
        { url: String ->
            if (!isImageCopyTarget(url)) message("この画像はコピーできません")
            else if (busy.compareAndSet(false, true)) scope.launch {
                try {
                    copyImageUrlToClipboard(client, url)
                    message("画像をコピーしました")
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { message(e.message ?: IMAGE_COPY_FAILED_MESSAGE) }
                finally { busy.set(false) }
            }
        }
    }
}
