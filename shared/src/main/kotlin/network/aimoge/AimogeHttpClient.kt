package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.rootOkHttpBuilder
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

internal const val AIMOGE_REQUEST_TIMEOUT_MS = 30_000L
internal const val AIMOGE_CONNECT_TIMEOUT_MS = 15_000L
internal const val AIMOGE_SOCKET_TIMEOUT_MS = 30_000L

/** Set once by the Application, so the clients made by screens (given no version) also send it. */
object AimogeAppVersion {
    @Volatile
    var value: String = ""
}

/** The app's own name and version, never a browser's. */
fun aimogeUserAgent(appVersion: String): String =
    "futacha/${appVersion.ifBlank { AimogeAppVersion.value }.ifBlank { "unknown" }}"

/**
 * The client for あいもげ only: no cookies, no redirects followed (a 3xx is a failure), no replayed requests. The
 * Futaba client keeps its cookies and is never used for あいもげ.
 */
/**
 * The あいもげ use of the root OkHttp setup (design 10-5): its own connection pool (OkHttp's default, as before), no
 * cookies, no redirects, no replay, 15 s connect and 30 s read/write, and the app's own User-Agent. The 30 s request
 * timeout is the call timeout of [createAimogeFutachaHttp] (one hop: あいもげ redirects are not followed).
 */
fun OkHttpClient.Builder.aimogeUse(appVersion: String): OkHttpClient.Builder =
    connectionPool(ConnectionPool())
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(AIMOGE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(AIMOGE_SOCKET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(AIMOGE_SOCKET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .addInterceptor(AimogeIdentityInterceptor(aimogeUserAgent(appVersion)))

/** Sets the User-Agent to `futacha/<version>` on every request, over the stack's own (`okhttp/5.x`, `ktor-client`). */
internal class AimogeIdentityInterceptor(private val userAgent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain) =
        chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
}

/**
 * The あいもげ use for an attachment's upload (the signed PUT) only: the same setup without the 30 s call timeout, so a
 * large video on a slow uplink is not cut off while it is still moving; the 30 s read/write limits per step stay
 * (audit 2026-12-08 S05-01). See [AimogeSharedClient.uploadHttp].
 */
fun createAimogeUploadFutachaHttp(
    appVersion: String,
    root: OkHttpClient.Builder = rootOkHttpBuilder(),
): com.valoser.futacha.shared.network.http.FutachaHttp = com.valoser.futacha.shared.network.http.OkHttpFutachaHttp(
    root.aimogeUse(appVersion).callTimeout(0, TimeUnit.MILLISECONDS).build()
)

/** See [AimogeSharedClient.http]. */
fun createAimogeFutachaHttp(
    appVersion: String,
    root: OkHttpClient.Builder = rootOkHttpBuilder(),
): com.valoser.futacha.shared.network.http.FutachaHttp = com.valoser.futacha.shared.network.http.OkHttpFutachaHttp(
    root.aimogeUse(appVersion).callTimeout(AIMOGE_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
)
