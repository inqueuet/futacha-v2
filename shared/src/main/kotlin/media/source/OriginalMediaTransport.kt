package com.valoser.futacha.shared.media.source

import com.valoser.futacha.shared.media.source.HttpOriginalMediaDownloader
import com.valoser.futacha.shared.media.source.OriginalMediaSession

/**
 * The original-media download over the app's image port (10-9): the image OkHttpClient already applies the image
 * request policy and timeouts on every hop, so the port is used as it is (no clone).
 */
fun createOriginalMediaDownloader(
    http: com.valoser.futacha.shared.network.http.FutachaHttp,
    maxBytes: Long,
    waitBeforeRetry: (suspend (Int, Throwable) -> Unit)? = null,
): HttpOriginalMediaDownloader =
    if (waitBeforeRetry == null) HttpOriginalMediaDownloader(http, maxBytes)
    else HttpOriginalMediaDownloader(http, maxBytes, waitBeforeRetry)

/** The shared original-media session over the app's image port (10-9). */
fun createOriginalMediaSession(
    http: com.valoser.futacha.shared.network.http.FutachaHttp,
    beforeOpenCache: suspend () -> Unit = {},
): OriginalMediaSession =
    com.valoser.futacha.shared.media.source.createOriginalMediaSession(
        openTransport = { maxBytes -> createOriginalMediaDownloader(http, maxBytes) },
        beforeOpenCache = beforeOpenCache,
    )
