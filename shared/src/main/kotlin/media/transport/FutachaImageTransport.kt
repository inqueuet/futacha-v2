package com.valoser.futacha.shared.media.transport


import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.media.source.createOriginalMediaSession
import com.valoser.futacha.shared.network.BoardApi
import com.valoser.futacha.shared.network.http.ImageRedirectRejectedException
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.network.http.imageUse
import java.io.IOException
import javax.net.ssl.SSLException
import com.valoser.futacha.shared.media.transport.FutachaImageTransport
import com.valoser.futacha.shared.network.PersistentCookieStorage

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
