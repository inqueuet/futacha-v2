package com.valoser.futacha.shared.ui.toshiaki

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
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
import com.valoser.futacha.shared.network.cookie.WebViewSetCookie
import com.valoser.futacha.shared.ui.web.WebViewCookieBridge

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ToshiakiReverseImageSearchWebView(
    initialUrl: String?,
    initialHtml: String?,
    baseUrl: String?,
    initialCookies: List<WebViewSetCookie>,
    navigationCommand: ToshiakiBrowserNavigationCommand?,
    modifier: Modifier,
    onStateChanged: (ToshiakiBrowserState) -> Unit,
    onLinkLongPressed: (String) -> Unit,
    onCookiesChanged: (url: String, cookieHeader: String?) -> Unit,
    /**
     * Paused by the caller as well, e.g. while the app lock covers the screen (audit2 S13-01). No default: a caller that
     * left it out kept the page playing under the app lock.
     */
    paused: Boolean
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
    AndroidView<View>(
        modifier = modifier,
        factory = { context ->
            val restoreUrl = if (generation > 0) lastUrl[0] else null
            com.valoser.futacha.shared.web.FutachaWebViews.createOrNull(context)?.apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // SEC-02: no file:// or content:// page (assets stay readable); the default is true for content on every API.
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.userAgentString = TOSHIAKI_REVERSE_SEARCH_USER_AGENT
                WebViewCookieBridge.acceptCookies(this)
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
                        com.valoser.futacha.shared.web.FutachaWebViews.destroy(dead)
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
                            currentCookiesChangedCallback(finishedUrl, WebViewCookieBridge.requestHeaderFor(finishedUrl))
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
                    // The cookies are set later, on this thread: by then the screen may have gone and destroyed this
                    // view, or a dead renderer replaced it. Only the current view loads.
                    WebViewCookieBridge.put(cookieUrl, initialCookies) { if (webView === this) loadInitialContent() }
                }
                webView = this
            } ?: TextView(context).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.GRAY)
                text = NO_WEB_VIEW_MESSAGE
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
            webView?.let(com.valoser.futacha.shared.web.FutachaWebViews::destroy)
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

private const val MAX_RENDER_PROCESS_REBUILDS = 2
private const val NO_WEB_VIEW_MESSAGE = "この端末では、Webページをアプリの中に表示できません（Android System WebView が使えません）"

private const val TOSHIAKI_REVERSE_SEARCH_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"
