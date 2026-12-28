package com.valoser.futacha.shared.ui.web

import android.webkit.CookieManager
import android.webkit.WebView
import com.valoser.futacha.shared.network.cookie.WebViewSetCookie
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The only place that touches Android's process-wide [CookieManager] (a structural test fails any other use). What goes
 * in is already a whole Set-Cookie value with its protecting attributes ([WebViewSetCookie], made only by
 * [com.valoser.futacha.shared.network.cookie.webViewSetCookies]); what comes out is the raw `name=value` header, which
 * only [com.valoser.futacha.shared.network.cookie.webViewCookiesToStore] reads.
 *
 * Nothing here waits on the disk: a set cookie is in the WebView's store when its callback comes, so a page loads with it
 * then, and the WebView writes its store out by itself. `CookieManager.flush()` is never called (it blocks the calling
 * thread on I/O, and it ran on the UI thread after the last cookie was set, also after the screen had gone).
 */
internal object WebViewCookieBridge {
    /** The calls the bridge makes on the cookie store: Android's, or a test's. */
    internal interface Store {
        fun setAcceptCookie(webView: WebView)
        fun setCookie(url: String, value: String, whenSet: () -> Unit)
        fun getCookie(url: String): String?
        fun removeAllCookies(whenDone: () -> Unit)
    }

    private object Android : Store {
        override fun setAcceptCookie(webView: WebView) {
            val manager = CookieManager.getInstance()
            manager.setAcceptCookie(true)
            // Off: a page's frames from other sites (trackers, ads) keep nothing of their own in the store.
            manager.setAcceptThirdPartyCookies(webView, false)
        }

        override fun setCookie(url: String, value: String, whenSet: () -> Unit) {
            CookieManager.getInstance().setCookie(url, value) { whenSet() }
        }

        override fun getCookie(url: String): String? = CookieManager.getInstance().getCookie(url)

        override fun removeAllCookies(whenDone: () -> Unit) {
            CookieManager.getInstance().removeAllCookies { whenDone() }
        }
    }

    /** The store Android gives (for [AndroidWebViewCookies]). */
    internal val android: Store get() = Android

    /** Lets [webView] keep the cookies its pages set (a search site's own; never another site's in its frames). */
    fun acceptCookies(webView: WebView, store: Store = Android) = store.setAcceptCookie(webView)

    /** The `name=value` header a request to [url] would carry: no attribute is in it. */
    fun requestHeaderFor(url: String, store: Store = Android): String? = store.getCookie(url)

    /**
     * Sets [cookies] for [url], then calls [whenSet] once, on the thread the store answers on (the calling thread's
     * looper for Android's), after the last is set; at once when there are none. Returns without waiting.
     */
    fun put(url: String, cookies: List<WebViewSetCookie>, store: Store = Android, whenSet: () -> Unit) {
        if (cookies.isEmpty()) {
            whenSet()
            return
        }
        val remaining = AtomicInteger(cookies.size)
        val called = AtomicBoolean(false)
        cookies.forEach { cookie ->
            store.setCookie(url, cookie.header) {
                if (remaining.decrementAndGet() == 0 && called.compareAndSet(false, true)) whenSet()
            }
        }
    }

    /** The expired Set-Cookie values that remove [name] of [domain] and [path], set for the host only or for the domain. */
    internal fun removalsOf(domain: String, path: String, name: String): Pair<String, List<String>> {
        val host = domain.trimStart('.')
        val cookiePath = path.ifBlank { "/" }
        val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=$cookiePath; Secure"
        return "https://$host$cookiePath" to listOf(expired, "$expired; Domain=$host")
    }
}

/**
 * Android's WebView cookie store as [com.valoser.futacha.shared.repository.WebViewCookies]. The calls run on the main
 * thread (a callback of CookieManager comes on the calling thread's looper) and return when the store called back;
 * the caller's own thread only waits, suspended.
 */
internal class AndroidWebViewCookies(
    private val store: WebViewCookieBridge.Store = WebViewCookieBridge.android,
    private val main: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Main,
) : com.valoser.futacha.shared.repository.WebViewCookies {
    override suspend fun removeAll() = kotlinx.coroutines.withContext(main) {
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { done -> store.removeAllCookies { done.resumeWith(Result.success(Unit)) } }
    }

    override suspend fun remove(domain: String, path: String, name: String) = kotlinx.coroutines.withContext(main) {
        val (url, removals) = WebViewCookieBridge.removalsOf(domain, path, name)
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { done ->
            WebViewCookieBridge.put(url, removals.map(::WebViewSetCookie), store) { done.resumeWith(Result.success(Unit)) }
        }
    }

    override suspend fun requestHeaderFor(url: String): String? =
        kotlinx.coroutines.withContext(main) { WebViewCookieBridge.requestHeaderFor(url, store) }
}

/** Android's WebView cookie store for the app's [com.valoser.futacha.shared.repository.CookieRepository]. */
fun androidWebViewCookies(): com.valoser.futacha.shared.repository.WebViewCookies = AndroidWebViewCookies()
