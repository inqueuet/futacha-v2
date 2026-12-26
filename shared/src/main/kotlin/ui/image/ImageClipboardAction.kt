package com.valoser.futacha.shared.ui.image


import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.media.source.OriginalMediaInvalidated
import com.valoser.futacha.shared.media.source.OriginalMediaNotCached
import com.valoser.futacha.shared.media.source.OriginalMediaRequest
import com.valoser.futacha.shared.media.source.originalMediaSourceOrNull
import com.valoser.futacha.shared.network.readBoundedHttpResponseBytes
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.concurrent.Volatile

internal const val IMAGE_COPY_FAILED_MESSAGE = "画像をコピーできませんでした"

/**
 * A picture that stops arriving for [timeoutMillis] is reported as [IMAGE_COPY_FAILED_MESSAGE], not as a cancellation
 * (the caller rethrows those without a message); one that keeps arriving over a slow line is waited for.
 */
internal suspend fun copyImageUrlToClipboard(
    client: FutachaHttp,
    url: String,
    writeImage: suspend (ByteArray) -> Unit = ::copyImageBytesToClipboard,
    timeoutMillis: Long = 30_000L
) {
    withSilenceLimitOrNull(timeoutMillis) { fetchAndWriteImage(client, url, writeImage) } ?: error(IMAGE_COPY_FAILED_MESSAGE)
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
                requireNotNull(lease.readWhole(maximum)) { "コピーする画像が大きすぎます" }
            }
        } catch (_: OriginalMediaNotCached) {
            null
        } catch (_: OriginalMediaInvalidated) {
            null // The cache was cleared meanwhile: fetched as one not cached.
        }
    }
    val bytes = cached ?: client.execute(HttpRequestSpec(HttpMethodName.GET, url)) { response ->
        check(response.status in 200..299) { "画像を取得できませんでした" }
        readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, maximum)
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
    return extension !in com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_VIDEO_EXTENSIONS
}

/** "画像をコピー" for a mode's image actions; null when there is no client. One copy runs at a time. */
@androidx.compose.runtime.Composable
internal fun rememberImageCopyAction(client: FutachaHttp?, onMessage: (String) -> Unit): ((String) -> Unit)? {
    // Asked for by a person: it goes on when the picture's screen is left on a slow line.
    val scope = com.valoser.futacha.shared.ui.rememberLastingWork()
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
            } else message("画像をコピーしています。お待ちください")
        }
    }
}

/** Puts copied images on the system clipboard as a FileProvider URI (cache/clipboard_images/, one file kept). */
object AndroidImageClipboard {
    @Volatile
    internal var appContext: Context? = null

    /** Called in Application.onCreate. */
    fun install(context: Context) { appContext = context.applicationContext ?: context }

    internal const val DIRECTORY = "clipboard_images"

    /**
     * Writes [bytes] as the only file in the directory and returns it. The new file is written first and the
     * earlier ones are deleted only after that (audit 61: a failed write, e.g. a full disk, left the clipboard
     * pointing at a deleted file).
     */
    internal fun writeClipboardFile(
        cacheDir: File,
        bytes: ByteArray,
        write: (File, ByteArray) -> Unit = { file, data -> file.writeBytes(data) }
    ): File {
        require(bytes.isNotEmpty() && bytes.size <= 32 * 1024 * 1024) { "コピーする画像が大きすぎます" }
        val format = detectCompatPostImageFormat(bytes)
        // GIF is copied as the file itself (image/gif), so the animation is kept (Phase 9 follow-up).
        val extension = format.extension ?: error("画像ではないためコピーできません")
        val directory = File(cacheDir, DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs()) error("画像の一時保存先を作成できませんでした")
        val file = File(directory, "${UUID.randomUUID()}.$extension")
        try {
            write(file, bytes)
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
        directory.listFiles()?.forEach { if (it != file) it.delete() }
        return file
    }

    /** One copy at a time: the file write, the clip and the cleanup of one copy never interleave with another. */
    internal val copyLock = Mutex()

    internal fun mimeTypeFor(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; "jpg", "jpeg" -> "image/jpeg"
        else -> "image/*"
    }
}

internal suspend fun copyImageBytesToClipboard(bytes: ByteArray) = AndroidImageClipboard.copyLock.withLock {
    val context = checkNotNull(AndroidImageClipboard.appContext) { "画像のコピーはこの環境では利用できません" }
    val file = withContext(Dispatchers.IO) { AndroidImageClipboard.writeClipboardFile(context.cacheDir, bytes) }
    val uri = com.valoser.futacha.shared.ui.toshiaki.futachaShareUri(context, file)
    val clip = ClipData("image", arrayOf(AndroidImageClipboard.mimeTypeFor(file)), ClipData.Item(uri))
    withContext(Dispatchers.Main) {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: error("クリップボードを使えません")
        manager.setPrimaryClip(clip)
    }
}
