package com.valoser.futacha.shared.download

import com.valoser.futacha.shared.network.http.rootOkHttpBuilder
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The asset and model download use of the root OkHttp setup (10-6), with the values the Ktor engine had until 10-9: its own
 * pool, no cookies, redirects returned to [HttpAssetDownloader] (which checks each hop), OkHttp's connection-failure
 * retry as before (a GET), 30 s connect and read, no overall time limit. The size cap, Range resume and the partial
 * file stay with the downloader and the stores.
 */
internal fun OkHttpClient.Builder.assetDownloadUse(): OkHttpClient.Builder =
    connectionPool(ConnectionPool())
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        .connectTimeout(30_000, TimeUnit.MILLISECONDS)
        .readTimeout(30_000, TimeUnit.MILLISECONDS)
        .writeTimeout(30_000, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)

/** Asset and model downloads through the app's port (10-7): the same use of the root setup, no overall limit. */
fun createAssetDownloadFutachaHttp(
    root: OkHttpClient.Builder = rootOkHttpBuilder(),
): com.valoser.futacha.shared.network.http.FutachaHttp =
    com.valoser.futacha.shared.network.http.OkHttpFutachaHttp(root.assetDownloadUse().build())

@Volatile private var sharedAssetDownloadHttpInstance: com.valoser.futacha.shared.network.http.FutachaHttp? = null
private val sharedAssetDownloadHttpLock = Any()

/** The process's one asset download port, made on first use and never closed (OkHttp needs no closing). */
fun sharedAssetDownloadHttp(): com.valoser.futacha.shared.network.http.FutachaHttp =
    sharedAssetDownloadHttpInstance ?: synchronized(sharedAssetDownloadHttpLock) {
        sharedAssetDownloadHttpInstance ?: createAssetDownloadFutachaHttp().also { sharedAssetDownloadHttpInstance = it }
    }
