package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.ImageRedirectRejectedException
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.network.http.imageUse
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * The image transport of the app (10-4; 10-9 OkHttp only): the image use of [root] with the hop interceptor in image
 * mode (the image request policy on every hop, cookies, identity, 15 s connect and socket, 90 s per hop).
 */
fun createAndroidImageTransport(
    cookies: PersistentCookieStorage,
    root: okhttp3.OkHttpClient,
): FutachaImageTransport = root.newBuilder().imageUse(cookies).build().let { okHttp ->
    FutachaImageTransport(OkHttpFutachaHttp(okHttp), okHttp)
}

/** A refused image request or a TLS failure is final; other I/O failures (timeouts included) may be retried. */
internal fun isRetryableImageConnectionFailure(error: Throwable): Boolean =
    when (error) {
        is SSLException, is ImageRedirectRejectedException -> false
        else -> error is IOException
    }
