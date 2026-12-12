package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.network.http.rootOkHttpBuilder
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The OpenAI use of the root OkHttp setup (10-6): its own pool (OkHttp's default, as the Ktor engine had), no
 * cookies, no redirects, no replay, 15 s connect and 120 s read/write. The 120 s request timeout is the call timeout of [createOpenAiFutachaHttp].
 */
internal fun OkHttpClient.Builder.openAiUse(): OkHttpClient.Builder =
    connectionPool(ConnectionPool())
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(120_000, TimeUnit.MILLISECONDS)
        .writeTimeout(120_000, TimeUnit.MILLISECONDS)

/**
 * OpenAI through the app's port (10-7): the OpenAI use of the root setup, with the 120 s request limit as OkHttp's
 * call timeout (one hop: OpenAI redirects are not followed).
 */
fun createOpenAiFutachaHttp(
    root: OkHttpClient.Builder = rootOkHttpBuilder(),
): com.valoser.futacha.shared.network.http.FutachaHttp = com.valoser.futacha.shared.network.http.OkHttpFutachaHttp(
    root.openAiUse().callTimeout(120_000, TimeUnit.MILLISECONDS).build()
)

@Volatile private var sharedOpenAiHttpInstance: com.valoser.futacha.shared.network.http.FutachaHttp? = null
private val sharedOpenAiHttpLock = Any()

/** The process's one OpenAI port, made on first use and never closed (OkHttp needs no closing). */
fun sharedOpenAiHttp(): com.valoser.futacha.shared.network.http.FutachaHttp =
    sharedOpenAiHttpInstance ?: synchronized(sharedOpenAiHttpLock) {
        sharedOpenAiHttpInstance ?: createOpenAiFutachaHttp().also { sharedOpenAiHttpInstance = it }
    }
