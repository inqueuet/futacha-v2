package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.CONNECT_TIMEOUT_MS
import com.valoser.futacha.shared.network.MainThreadSafeResponseCloseInterceptor
import com.valoser.futacha.shared.network.SOCKET_TIMEOUT_MS
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

private const val IDLE_CONNECTION_KEEP_ALIVE_SECONDS = 30L

/**
 * The app's one root [OkHttpClient] (design 10-4 step 3): every use is a `newBuilder()` of it, so they share its
 * connection pool. OkHttp never follows redirects nor replays a request on its own; the Futaba hop interceptor does
 * what is needed. Timeouts are the Futaba client's (15 s connect, 45 s read and write); the 75 s request timeout is
 * counted per hop by [FutabaHopInterceptor], not by OkHttp's call timeout, which would span all hops.
 */
fun createRootOkHttpClient(): OkHttpClient = rootOkHttpBuilder().build()

internal fun rootOkHttpBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
    // See IDLE_CONNECTION_KEEP_ALIVE_SECONDS in HttpClientFactory: OkHttp does not probe an idle socket before a GET.
    .connectionPool(ConnectionPool(5, IDLE_CONNECTION_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS))
    .addInterceptor(MainThreadSafeResponseCloseInterceptor)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(SOCKET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .writeTimeout(SOCKET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .callTimeout(0, TimeUnit.MILLISECONDS)

/** The Futaba use of [root]: the hop interceptor with the cookie jar. */
fun OkHttpClient.Builder.futabaUse(cookies: CookieStore?): OkHttpClient.Builder =
    addInterceptor(FutabaHopInterceptor(cookies))

/**
 * The image use of [root]: its own dispatcher (16 requests, 8 per host, as before: sharing Futaba's would count
 * both against one per-host limit), OkHttp's connection-failure retry (Coil-owned retries otherwise), the image
 * timeouts (15 s connect and socket, 90 s per hop) and the hop interceptor in image mode.
 */
fun OkHttpClient.Builder.imageUse(cookies: CookieStore?): OkHttpClient.Builder =
    dispatcher(imageDispatcher())
        .retryOnConnectionFailure(true)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(15_000, TimeUnit.MILLISECONDS)
        .writeTimeout(15_000, TimeUnit.MILLISECONDS)
        .addInterceptor(FutabaHopInterceptor(cookies, images = true))

internal fun imageDispatcher(): Dispatcher = Dispatcher().apply {
    maxRequests = 16
    maxRequestsPerHost = 8
}
