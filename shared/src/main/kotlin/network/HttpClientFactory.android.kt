package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import com.valoser.futacha.shared.network.http.attributeOrNull
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.network.http.futabaUse
import com.valoser.futacha.shared.network.http.putAttribute
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.BufferedSource
import android.os.Looper
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext

// FIX: タイムアウト設定を定数化して管理しやすく
internal const val REQUEST_TIMEOUT_MS = 75_000L
internal const val CONNECT_TIMEOUT_MS = 15_000L
internal const val SOCKET_TIMEOUT_MS = 45_000L

/**
 * The Futaba stack of the app (10-4; 10-9 OkHttp only): the Futaba use of [root] ([FutabaHopInterceptor] doing the
 * per-hop work: redirects, the URL checks, cookies, browser identity, read retries) seen through the app's port.
 */
class FutabaHttpClients internal constructor(
    val http: FutachaHttp,
    /** The official pre-submit browser registered for this stack (Android with a context), else null. */
    internal val postingBrowser: PostingBrowser?,
) {
    /** The Futaba board API on [http] (10-7b), with the posting browser; the stack is the app's, never closed here. */
    fun boardApi(): HttpBoardApi = HttpBoardApi(http, postingBrowser) {}

    init {
        postingBrowser?.let { http.putAttribute(PostingBrowserAttribute, it) }
    }
}

/**
 * 10-7c: the board API over a port a screen holds: the port's posting browser when one is bound. The port is the
 * app's (or the caller's) and is not closed by [HttpBoardApi.close].
 */
fun futabaBoardApiOver(http: FutachaHttp): HttpBoardApi =
    HttpBoardApi(http, http.attributeOrNull(PostingBrowserAttribute)) {}

fun createFutabaHttpClients(
    platformContext: android.content.Context?,
    cookies: PersistentCookieStorage,
    root: OkHttpClient,
): FutabaHttpClients {
    val okHttp = root.newBuilder().futabaUse(cookies).build()
    val browser = platformContext?.applicationContext?.let { context ->
        AndroidPostingBrowser(context).also { FutabaBrowserIdentity.register(it) }
    }
    return FutabaHttpClients(OkHttpFutachaHttp(okHttp), browser)
}

/**
 * Moves a response body's close off Android's main thread. It began as the KTOR-9773 workaround (Ktor's OkHttp engine
 * closed bodies from a completion handler on the main thread); 10-9 keeps it after Ktor: Coil (coil-network-okhttp)
 * and the port's cancellation path can still close a body from a coroutine cancelled on the main thread, and
 * Conscrypt may do TLS I/O in close(), which would throw NetworkOnMainThreadException there. Every OkHttpClient of the
 * app gets it from the root builder.
 */
object MainThreadSafeResponseCloseInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        val response = chain.proceed(chain.request())
        return response.newBuilder()
            .body(MainThreadSafeResponseBody(response.body))
            .build()
    }
}

/**
 * Defers only [ResponseBody.close] when it is invoked on Android's main thread.
 * Reads continue to use OkHttp's original source and therefore keep their normal
 * cancellation and back-pressure behaviour.
 */
internal class MainThreadSafeResponseBody(
    private val delegate: ResponseBody,
    private val isMainThread: () -> Boolean = {
        Looper.getMainLooper()?.thread === Thread.currentThread()
    },
    private val dispatchClose: (() -> Unit) -> Unit = { close ->
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable(close))
    }
) : ResponseBody() {
    private val closeRequested = AtomicBoolean(false)

    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun source(): BufferedSource = delegate.source()

    override fun close() {
        if (!closeRequested.compareAndSet(false, true)) return

        if (isMainThread()) {
            dispatchClose(::closeDelegate)
        } else {
            closeDelegate()
        }
    }

    private fun closeDelegate() {
        runCatching { delegate.close() }
            .onFailure { error ->
                Logger.e(
                    "MainThreadSafeResponseBody",
                    "Failed to close OkHttp response body",
                    error
                )
            }
    }
}

/**
 * A board API on its own Futaba client (no posting browser): the old `createRemoteBoardRepository()` default. Its
 * cookies live in memory only, as the Ktor client's AcceptAllCookiesStorage did (10-9: OkHttp's own jar, which OkHttp
 * applies at every hop the hop interceptor sends).
 */
fun createStandaloneHttpBoardApi(): HttpBoardApi = HttpBoardApi(
    OkHttpFutachaHttp(createRootOkHttpClient().newBuilder().futabaUse(null).cookieJar(MemoryCookieJar()).build()),
    null,
) {}

private class MemoryCookieJar : okhttp3.CookieJar {
    private val cookies = mutableListOf<okhttp3.Cookie>()

    @Synchronized
    override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
        for (cookie in cookies) {
            this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            this.cookies += cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt < now }
        return cookies.filter { it.matches(url) }
    }
}
