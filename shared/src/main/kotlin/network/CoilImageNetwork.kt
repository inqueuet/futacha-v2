package com.valoser.futacha.shared.network

import coil3.network.NetworkClient
import coil3.network.okhttp.asNetworkClient
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.ImageRedirectRejectedException
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Coil's network client for the screens' image loaders (10-7c moved it out of ui/; 10-8 moved Coil to OkHttp; 10-9
 * Coil is always coil-network-okhttp). [close] releases what was made only for this loader.
 */
class CoilImageNetwork(
    val networkClient: NetworkClient,
    private val owned: AutoCloseable?,
    /** The OkHttpClient behind [networkClient], for fetchers that read ranges themselves (a remote video's first frame). */
    internal val okHttpClient: OkHttpClient? = null,
) : AutoCloseable {
    override fun close() { owned?.close() }
}

/**
 * Coil over the app's image transport: coil-network-okhttp over the transport's image OkHttpClient (the same cookies,
 * identity, hop checks, pool and dispatcher). Without a transport, an image-only clone of the OkHttpClient behind
 * [http] ([imageOnlyOkHttpClient]), as the loader made from the screens' client before.
 */
fun coilImageNetwork(transport: FutachaImageTransport?, http: FutachaHttp?): CoilImageNetwork? =
    transport?.let { CoilImageNetwork(it.okHttp.asNetworkClient(), null, it.okHttp) }
        ?: (http as? OkHttpFutachaHttp)?.let { imageOnlyOkHttpClient(it.client).let { client -> CoilImageNetwork(client.asNetworkClient(), null, client) } }

/** Coil over the client behind [http] as it is (a host that gives no loader, e.g. tests); null without one. */
fun coilNetworkClientOver(http: FutachaHttp): NetworkClient? = (http as? OkHttpFutachaHttp)?.client?.asNetworkClient()

/** The image-only OkHttpClient over the client behind [http], for a remote video's first frame; null without one. */
internal fun imageOkHttpClientOver(http: FutachaHttp): OkHttpClient? = (http as? OkHttpFutachaHttp)?.client?.let(::imageOnlyOkHttpClient)

/**
 * 10-9: an image-only clone of a Futaba OkHttpClient for Coil when the host gives no image transport (the Ktor
 * `configureImageRequests()` clone before): the first request must pass the image request policy, with the image
 * timeouts (15 s connect and socket, 90 s for the call). Redirect hops stay the client's hop interceptor's, as on the
 * Ktor facade, whose policy plugin only saw the first send.
 */
internal fun imageOnlyOkHttpClient(client: OkHttpClient): OkHttpClient = client.newBuilder()
    .apply {
        interceptors().add(0, Interceptor { chain ->
            val request = chain.request()
            if (!isAllowedImageRequest(com.valoser.futacha.shared.network.web.HttpMethod.parse(request.method), com.valoser.futacha.shared.network.web.Url(request.url.toString()))) throw ImageRedirectRejectedException()
            chain.proceed(request)
        })
    }
    .connectTimeout(15_000, TimeUnit.MILLISECONDS)
    .readTimeout(15_000, TimeUnit.MILLISECONDS)
    .writeTimeout(15_000, TimeUnit.MILLISECONDS)
    .callTimeout(90_000, TimeUnit.MILLISECONDS)
    .build()
