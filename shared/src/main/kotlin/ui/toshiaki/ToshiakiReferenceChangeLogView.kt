package com.valoser.futacha.shared.ui.toshiaki

import android.graphics.Color
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

@Composable
internal fun ToshiakiReferenceChangeLogView(
    html: String,
    modifier: Modifier,
    onLinkClicked: (String) -> Unit
) {
    val currentLinkCallback by rememberUpdatedState(onLinkClicked)
    var webView by remember { mutableStateOf<WebView?>(null) }
    // SEC-09: bumped when the WebView renderer dies; the dead view cannot be reused, so the AndroidView below is
    // rebuilt (as ToshiakiReverseImageSearchWebView does). Past the limit the plain-text fallback is shown.
    var generation by remember { mutableIntStateOf(0) }
    key(generation) {
    AndroidView<View>(
        modifier = modifier,
        factory = { context ->
            runCatching {
                check(generation <= MAX_RENDER_PROCESS_REBUILDS) { "WebView renderer keeps dying" }
                checkNotNull(com.valoser.futacha.shared.web.FutachaWebViews.createOrNull(context)) { "no WebView" }.apply {
                    setInitialScale(100)
                    isVerticalScrollBarEnabled = true
                    settings.javaScriptEnabled = false
                    // SEC-02: no file:// or content:// page (assets stay readable); the default is true for content on every API.
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.loadWithOverviewMode = false
                    settings.useWideViewPort = false
                    settings.builtInZoomControls = false
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean = intercept(request?.url?.toString())

                        @Deprecated("Deprecated in Android")
                        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                            intercept(url)

                        private fun intercept(url: String?): Boolean {
                            if (url?.startsWith("http://", true) == true ||
                                url?.startsWith("https://", true) == true
                            ) {
                                currentLinkCallback(url)
                                return true
                            }
                            return false
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            // Returning false (the default) kills the app process.
                            val dead = view ?: return true
                            (dead.parent as? ViewGroup)?.removeView(dead)
                            com.valoser.futacha.shared.web.FutachaWebViews.destroy(dead)
                            if (webView === dead) webView = null
                            if (generation <= MAX_RENDER_PROCESS_REBUILDS) generation += 1
                            return true
                        }
                    }
                    loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null)
                    webView = this
                }
            }.getOrElse {
                // Some valid API 26 devices and stripped emulator images have
                // no WebView provider.  Help, licence and change-log screens
                // must remain usable instead of crashing the whole process.
                TextView(context).apply {
                    setPadding(24, 16, 24, 16)
                    setTextColor(Color.BLACK)
                    setBackgroundColor(Color.WHITE)
                    textSize = 14f
                    isVerticalScrollBarEnabled = true
                    movementMethod = LinkMovementMethod.getInstance()
                    text = htmlFallbackText(html) { currentLinkCallback(it) }
                }
            }
        }
    )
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

private const val MAX_RENDER_PROCESS_REBUILDS = 2

private fun htmlFallbackText(
    html: String,
    onLinkClicked: (String) -> Unit
): CharSequence {
    val parsed = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
    val result = SpannableStringBuilder(parsed)
    result.getSpans(0, result.length, URLSpan::class.java).forEach { span ->
        val start = result.getSpanStart(span)
        val end = result.getSpanEnd(span)
        val flags = result.getSpanFlags(span)
        result.removeSpan(span)
        result.setSpan(
            object : ClickableSpan() {
                override fun onClick(widget: View) = onLinkClicked(span.url)
            },
            start,
            end,
            flags
        )
    }
    return result
}
