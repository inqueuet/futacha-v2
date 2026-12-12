package com.valoser.futacha.shared.ui.toshiaki

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ToshiakiReverseImageSearchWebView(
    initialUrl: String?,
    initialHtml: String?,
    baseUrl: String?,
    initialCookies: List<ToshiakiBrowserCookie>,
    navigationCommand: ToshiakiBrowserNavigationCommand?,
    modifier: Modifier,
    onStateChanged: (ToshiakiBrowserState) -> Unit,
    onLinkLongPressed: (String) -> Unit,
    onCookiesChanged: (url: String, cookieHeader: String?) -> Unit,
    /** Paused by the caller as well, e.g. while the app lock covers the screen (audit2 S13-01). */
    paused: Boolean = false
) {
    val currentCallback by rememberUpdatedState(onStateChanged)
    val currentLinkLongPressCallback by rememberUpdatedState(onLinkLongPressed)
    val currentCookiesChangedCallback by rememberUpdatedState(onCookiesChanged)
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Bumped when the WebView renderer dies; the dead view cannot be reused, so
    // the AndroidView below is rebuilt and resumes at the last page.
    var generation by remember { mutableIntStateOf(0) }
    val lastUrl = remember { arrayOfNulls<String>(1) }
    key(generation) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val restoreUrl = if (generation > 0) lastUrl[0] else null
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // SEC-02: no file:// or content:// page (assets stay readable); the default is true for content on every API.
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.userAgentString = TOSHIAKI_REVERSE_SEARCH_USER_AGENT
                val cookieManager = CookieManager.getInstance().apply { setAcceptCookie(true) }
                cookieManager.setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = !isCompatReverseSearchBrowserUrl(request?.url?.toString())

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        // Returning false (the default) kills the app process.
                        val dead = view ?: return true
                        (dead.parent as? ViewGroup)?.removeView(dead)
                        dead.destroy()
                        if (webView === dead) webView = null
                        currentCallback(ToshiakiBrowserState(currentUrl = lastUrl[0], loading = false, canGoBack = false, canGoForward = false))
                        // A page that kills the renderer again and again stays blank
                        // rather than rebuilding forever.
                        if (generation < MAX_RENDER_PROCESS_REBUILDS) generation += 1
                        return true
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        url?.takeIf(::isCompatReverseSearchBrowserUrl)?.let { lastUrl[0] = it }
                        currentCallback(view.toshiakiBrowserState(url, loading = true))
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        currentCallback(view.toshiakiBrowserState(url, loading = false))
                        url?.takeIf(::isCompatReverseSearchBrowserUrl)?.let { finishedUrl ->
                            currentCookiesChangedCallback(finishedUrl, cookieManager.getCookie(finishedUrl))
                        }
                    }
                }
                setOnLongClickListener {
                    hitTestResult.let { result ->
                        toshiakiReverseSearchLongPressedLink(result.type, result.extra)
                    }
                        ?.let(currentLinkLongPressCallback)
                        ?.let { true }
                        ?: false
                }
                fun loadInitialContent() {
                    if (initialHtml != null && baseUrl != null) {
                        loadDataWithBaseURL(baseUrl, initialHtml, "text/html", "UTF-8", null)
                    } else {
                        initialUrl?.let(::loadUrl)
                    }
                }
                val cookieUrl = initialUrl ?: baseUrl
                if (restoreUrl != null) {
                    // Cookies already live in the process-wide CookieManager.
                    loadUrl(restoreUrl)
                } else if (cookieUrl == null || initialCookies.isEmpty()) {
                    loadInitialContent()
                } else {
                    val remaining = AtomicInteger(initialCookies.size)
                    initialCookies.forEach { cookie ->
                        cookieManager.setCookie(cookieUrl, cookie.toAndroidSetCookieValue()) {
                            if (remaining.decrementAndGet() == 0) {
                                cookieManager.flush()
                                loadInitialContent()
                            }
                        }
                    }
                }
                webView = this
            }
        }
    )
    }
    LaunchedEffect(navigationCommand?.serial) {
        when (navigationCommand?.navigation) {
            ToshiakiBrowserNavigation.BACK -> webView?.takeIf(WebView::canGoBack)?.goBack()
            ToshiakiBrowserNavigation.FORWARD -> webView?.takeIf(WebView::canGoForward)?.goForward()
            null -> Unit
        }
    }
    // The page (a player's sound included) pauses while the app is in the background or the caller pauses it: the
    // WebView kept playing behind other apps and under the app lock (audit2 S13-01).
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var resumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> resumed = true
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val pausedNow = toshiakiWebViewPaused(resumed, paused)
    LaunchedEffect(webView, pausedNow) {
        webView?.let { view -> if (pausedNow) view.onPause() else view.onResume() }
    }
    DisposableEffect(Unit) {
        onDispose {
            webView?.stopLoading()
            webView?.webViewClient = WebViewClient()
            webView?.destroy()
            webView = null
        }
    }
}

/** Whether an embedded page is paused: the app is not in the foreground, or its caller pauses it. */
internal fun toshiakiWebViewPaused(appResumed: Boolean, pausedByCaller: Boolean): Boolean = !appResumed || pausedByCaller

fun toshiakiReverseSearchLongPressedLink(type: Int, extra: String?): String? =
    extra?.trim()?.takeIf {
        type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
    }

private fun WebView.toshiakiBrowserState(url: String?, loading: Boolean) = ToshiakiBrowserState(
    currentUrl = url,
    loading = loading,
    canGoBack = canGoBack(),
    canGoForward = canGoForward()
)

private fun ToshiakiBrowserCookie.toAndroidSetCookieValue(): String = buildString {
    append(name)
    append('=')
    append(value)
    append("; Path=")
    append(path.ifBlank { "/" })
    if (secure) append("; Secure")
}

private const val MAX_RENDER_PROCESS_REBUILDS = 2

private const val TOSHIAKI_REVERSE_SEARCH_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"
