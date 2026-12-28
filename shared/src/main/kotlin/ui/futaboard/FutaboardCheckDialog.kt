package com.valoser.futacha.shared.ui.futaboard

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.valoser.futacha.shared.network.futaboard.FUTABOARD_CHECK_PAGE_URL
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked
import com.valoser.futacha.shared.ui.web.WebViewCookieBridge
import com.valoser.futacha.shared.web.FutachaWebViews

/**
 * ふたボード's check of the person, shown over any mode when a write was refused for it. On the check page the person
 * passes it and says so ([onAnswer] true: the write is sent once more, with the cookie the page left in the WebView); on
 * a post's own del page they press the site's del there, and true means it is done. Closing it any other way is a no,
 * and nothing is sent.
 */
@Composable
internal fun FutaboardCheckDialog(page: String, onAnswer: (Boolean) -> Unit) {
    val delPage = page != FUTABOARD_CHECK_PAGE_URL
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text("ふたボードの認証") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (delPage) "下のページで認証し、ページの中の「del」を押してください。"
                    else "書き込みには、ふたボードの認証が要ります。下のページで「認証する」を押し、終わったら「認証が終わった」を押すと、送信を続けます。"
                )
                FutaboardPage(page, paused = !LocalFutachaAppUnlocked.current, Modifier.fillMaxWidth().heightIn(min = 280.dp, max = 420.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }, modifier = Modifier.testTag("futaboard-check-done")) {
                Text(if (delPage) "delを送った" else "認証が終わった")
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }, modifier = Modifier.testTag("futaboard-check-cancel")) { Text("やめる") }
        }
    ) }
}

/** Whether the check window goes to [url]: a page of ふたボード over https, and nothing else. */
internal fun isFutaboardCheckPage(url: String?): Boolean =
    url != null && url.startsWith("https://", ignoreCase = true) && isFutaboardUrl(url)

/**
 * [page] with its scripts, in the app's WebView and as the WebView's own browser (the same the write is then sent as).
 * The page itself never leaves ふたボード; the check's frame is another site's and loads inside it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun FutaboardPage(page: String, paused: Boolean, modifier: Modifier) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    // A dead renderer's view cannot be used again: the page is made anew, not without end.
    var generation by remember { mutableIntStateOf(0) }
    key(generation) {
        AndroidView<View>(modifier = modifier.testTag("futaboard-check-page"), factory = { context ->
            FutachaWebViews.createOrNull(context)?.apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                WebViewCookieBridge.acceptCookies(this)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                        request?.isForMainFrame != false && !isFutaboardCheckPage(request?.url?.toString())

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        val dead = view ?: return true
                        (dead.parent as? ViewGroup)?.removeView(dead)
                        FutachaWebViews.destroy(dead)
                        if (webView === dead) webView = null
                        if (generation < MAX_REBUILDS) generation += 1
                        return true
                    }
                }
                webView = this
                loadUrl(page)
            } ?: TextView(context).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.GRAY)
                text = NO_WEB_VIEW_MESSAGE
            }
        })
    }
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val pausedNow = paused || !state.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(webView, pausedNow) { webView?.let { if (pausedNow) it.onPause() else it.onResume() } }
    DisposableEffect(Unit) {
        onDispose {
            webView?.let { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                FutachaWebViews.destroy(view)
            }
            webView = null
        }
    }
}

private const val MAX_REBUILDS = 2
private const val NO_WEB_VIEW_MESSAGE = "この端末では、ふたボードの認証ページをアプリの中に表示できません（Android System WebView が使えません）"
