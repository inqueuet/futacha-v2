package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.lruMap
import com.valoser.futacha.shared.network.http.MimeType
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal class HttpBoardApiThreadSafeLruCache<K, V>(private val maxSize: Int) {
    private val mutex = Mutex()
    private val cache = lruMap<K, V>(maxSize)

    suspend fun get(key: K): V? = mutex.withLock { cache[key] }

    suspend fun put(key: K, value: V): V? = mutex.withLock { cache.put(key, value) }

    suspend fun clear() = mutex.withLock {
        cache.clear()
    }

    suspend fun size(): Int = mutex.withLock {
        cache.size
    }
}

internal class HttpBoardApiPostingRuntime(maxCacheSize: Int) {
    val cache = HttpBoardApiThreadSafeLruCache<String, HttpBoardApiPostingConfig>(maxCacheSize)
    val locksGuard = Mutex()
    val locks = mutableMapOf<String, HttpBoardApiPostingConfigLockEntry>()
}

internal data class HttpBoardApiPostingConfigLockEntry(
    val mutex: Mutex,
    var holders: Int = 0
)

internal fun shouldRetryHttpBoardApiRequest(error: Exception): Boolean {
    var current: Throwable? = error
    while (current != null) {
        when (current) {
            is CancellationException -> return false
            // Timeouts (the hop watch's HopTimeoutException, socket timeouts) are IOExceptions too.
            is IOException -> return true
            is NetworkException -> {
                val status = current.statusCode
                if (status != null && (status == 429 || status >= 500)) {
                    return true
                }
            }
        }
        current = current.cause
    }
    return false
}

internal fun resolveHttpBoardApiRefererBaseFromThreadUrl(threadUrl: String): String? {
    return runCatching {
        if (!threadUrl.contains("://")) return null
        val parsed = Url(threadUrl)
        if (parsed.host.isBlank()) return null
        val segments = parsed.encodedPath.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return null
        val baseSegments = segments.dropLast(1)
        val path = if (baseSegments.isEmpty()) "" else "/" + baseSegments.joinToString("/")
        buildString {
            append(parsed.protocol.name)
            append("://")
            append(parsed.host)
            if (parsed.port != parsed.protocol.defaultPort) {
                append(":${parsed.port}")
            }
            append(path.trimEnd('/'))
            append("/")
        }
    }.getOrNull()
}

internal fun shouldAttachHttpBoardApiImage(imageFile: ByteArray?, textOnly: Boolean): Boolean {
    return !textOnly && imageFile != null && imageFile.isNotEmpty()
}

internal fun sanitizeHttpBoardApiUploadFileName(original: String?, defaultFileName: String): String {
    if (original.isNullOrBlank()) return defaultFileName
    val trimmed = original.trim()
    val sanitized = buildString(trimmed.length) {
        for (ch in trimmed) {
            when {
                ch.isLetterOrDigit() -> append(ch)
                ch == '.' || ch == '-' || ch == '_' -> append(ch)
                ch.isWhitespace() -> append('_')
                else -> append('_')
            }
        }
    }
    return sanitized.ifBlank { defaultFileName }
}

internal fun guessHttpBoardApiMediaContentType(
    fileName: String,
    webpContentType: MimeType,
    webmContentType: MimeType,
    bmpContentType: MimeType,
    mp4ContentType: MimeType
): MimeType {
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return when (extension) {
        "jpg", "jpeg", "jpe" -> MimeType.Jpeg
        "png" -> MimeType.Png
        "gif" -> MimeType.Gif
        "bmp" -> bmpContentType
        "webp" -> webpContentType
        "webm" -> webmContentType
        "mp4" -> mp4ContentType
        else -> MimeType.OctetStream
    }
}

internal suspend fun getOrLoadHttpBoardApiPostingConfig(
    board: String,
    runtime: HttpBoardApiPostingRuntime,
    fallbackChrencValue: String,
    logTag: String,
    fetchPostingConfig: suspend () -> HttpBoardApiPostingConfig
): HttpBoardApiPostingConfig {
    return getOrLoadHttpBoardApiPostingConfig(
        board = board,
        cache = runtime.cache,
        locksGuard = runtime.locksGuard,
        locks = runtime.locks,
        fallbackChrencValue = fallbackChrencValue,
        logTag = logTag,
        fetchPostingConfig = fetchPostingConfig
    )
}
