package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.url.decodeURLPart
import com.valoser.futacha.shared.util.FUTABA_COMPAT_MEDIA_EXTENSIONS

/**
 * [url] is the request's OkHttp URL (11-D1c; it was Ktor's reading of `url.toString()`, which gives the same scheme,
 * host and encoded path for a URL OkHttp has already canonicalized). [method] as sent; only `GET` and `HEAD` pass.
 */
internal fun isAllowedImageRequest(method: String, url: okhttp3.HttpUrl): Boolean {
    if (method != "GET" && method != "HEAD") return false
    if (url.scheme !in setOf("http", "https") || url.host.isBlank()) return false
    // All network media formats accepted by the parser/viewer use static media
    // paths. Keep signed query strings untouched. A script followed by a fake
    // image suffix/path must not enter the reconnecting client either.
    val path = runCatching { url.encodedPath.decodeURLPart().lowercase() }.getOrElse { return false }
    if ('%' in path || '\\' in path || path.split('/').any { segment ->
            segment.contains(".php") || segment.contains(".cgi") || segment == ".."
        }) return false
    return path.substringAfterLast('.', "") in FUTABA_COMPAT_MEDIA_EXTENSIONS
}
