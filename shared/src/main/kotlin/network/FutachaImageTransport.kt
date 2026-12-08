package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.media.FUTABA_COMPAT_MEDIA_EXTENSIONS
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.web.HttpMethod
import com.valoser.futacha.shared.network.web.Url
import com.valoser.futacha.shared.network.web.decodeURLPart

/**
 * Application-owned image transport (10-9: OkHttp only). It cannot be passed to BoardApi as a Futaba client.
 * [http] is the image port and [okHttp] the image OkHttpClient behind it (Coil's network, coil-network-okhttp): the
 * same cookies, identity, hop checks, pool and dispatcher.
 */
class FutachaImageTransport internal constructor(
    val http: FutachaHttp,
    internal val okHttp: okhttp3.OkHttpClient,
) {
    /** The original media is read through the image port as it is: the image use checks every hop (10-9). */
    val originalMediaSession = createOriginalMediaSession(http)
    fun close() {
        originalMediaSession.close()
    }
}

internal fun isAllowedImageRequest(method: HttpMethod, url: Url): Boolean {
    if (method != HttpMethod.Get && method != HttpMethod.Head) return false
    if (url.protocol.name !in setOf("http", "https") || url.host.isBlank()) return false
    // All network media formats accepted by the parser/viewer use static media
    // paths. Keep signed query strings untouched. A script followed by a fake
    // image suffix/path must not enter the reconnecting client either.
    val path = runCatching { url.encodedPath.decodeURLPart().lowercase() }.getOrElse { return false }
    if ('%' in path || '\\' in path || path.split('/').any { segment ->
            segment.contains(".php") || segment.contains(".cgi") || segment == ".."
        }) return false
    return path.substringAfterLast('.', "") in FUTABA_COMPAT_MEDIA_EXTENSIONS
}
