package com.valoser.futacha

import com.valoser.futacha.shared.util.readBytesWithin
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.os.Build
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Toast
import android.webkit.WebResourceRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelHtml
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

// A thread page is fetched up to 20 MiB of Shift_JIS and saved as UTF-8, where a Japanese letter takes 3 bytes instead
// of 2: a saved page can be up to half as large again. At 21 MiB a page the app had saved could not be opened.
private const val MAX_SAVED_HTML_VIEWER_BYTES = 31 * 1024 * 1024
private const val STATE_RENDER_PROCESS_GONE_COUNT = "savedHtmlRenderProcessGoneCount"

internal fun isSupportedSavedHtmlDocument(mimeType: String?, path: String?): Boolean {
    val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase()
    val normalizedPath = path.orEmpty().substringBefore('?').substringBefore('#').lowercase()
    return normalizedMime in setOf("text/html", "application/xhtml+xml") ||
        normalizedPath.endsWith(".htm") || normalizedPath.endsWith(".html")
}

internal fun sanitizeSavedHtmlDocument(html: String): String =
    normalizeFutabaArchiveApuViewLabelHtml(html)

internal fun savedHtmlDocumentBaseUrl(uri: Uri): String {
    val value = uri.toString().substringBefore('#').substringBefore('?')
    val separator = value.lastIndexOf('/')
    return if (separator >= 0) value.substring(0, separator + 1) else value
}

/**
 * Whether [canonicalPath] lies inside one of the app's internal storage roots.
 * The activity is exported, so another app could otherwise make it render (and
 * reveal) files from the app's private data directory through a file:// URI.
 */
internal fun isInsidePrivateAppStorage(canonicalPath: String, privateRoots: Collection<String>): Boolean {
    val normalized = canonicalPath.trimEnd('/')
    return privateRoots.any { root ->
        val normalizedRoot = root.trimEnd('/')
        normalizedRoot.isNotEmpty() &&
            (normalized == normalizedRoot || normalized.startsWith("$normalizedRoot/"))
    }
}

/**
 * The provider part of a content URI's authority. `content://0@<authority>/...` names a user before the authority,
 * and the resolver opens the same provider for the app's own user, so the user part must be dropped before asking
 * whose provider it is (L128; MainActivity applies the same rule to shared attachments).
 */
internal fun contentProviderAuthority(rawAuthority: String?): String? =
    rawAuthority?.substringAfterLast('@')?.takeIf { it.isNotEmpty() }

internal enum class SavedHtmlNavigation { LOAD_IN_VIEW, OPEN_EXTERNALLY, BLOCK }

/**
 * What the viewer does with a navigation. The activity is exported, so any app
 * can hand it a page; a `<meta http-equiv="refresh">` (or any navigation the
 * user did not start) must not open its URL in the browser the moment the file
 * is shown, which would reveal the IP address and the time (S4-4). Only a
 * user's tap on an http/https link in the main frame, not a redirect, leaves
 * the app. Pages of the same document provider still load in the viewer.
 */
internal fun savedHtmlNavigation(
    scheme: String?,
    isMainFrame: Boolean,
    hasGesture: Boolean,
    isRedirect: Boolean,
    isSameDocumentProvider: Boolean
): SavedHtmlNavigation = when {
    scheme == "content" && isSameDocumentProvider -> SavedHtmlNavigation.LOAD_IN_VIEW
    isMainFrame && hasGesture && !isRedirect && scheme?.lowercase() in setOf("http", "https") ->
        SavedHtmlNavigation.OPEN_EXTERNALLY
    else -> SavedHtmlNavigation.BLOCK
}

/** Opens an exported/saved thread HTML file without enabling script or remote resources. */
@dagger.hilt.android.AndroidEntryPoint
class SavedHtmlViewerActivity : ComponentActivity() {
    // Taken lazily (10-11): read only to follow the app-lock setting, after the first frame's protection.
    @javax.inject.Inject
    internal lateinit var appStateStoreProvider: dagger.Lazy<com.valoser.futacha.shared.state.AppStateStore>

    private lateinit var webView: WebView
    private var sourceUri: Uri? = null
    private var webViewDestroyed = false
    private var renderProcessGoneCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        renderProcessGoneCount = savedInstanceState?.getInt(STATE_RENDER_PROCESS_GONE_COUNT) ?: 0
        val uri = intent?.data
        if (
            intent?.action != Intent.ACTION_VIEW ||
            uri == null ||
            uri.scheme !in setOf("content", "file") ||
            !isSupportedSavedHtmlDocument(intent.type, uri.path)
        ) {
            finish()
            return
        }
        sourceUri = uri
        webView = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = false
            settings.domStorageEnabled = false
            settings.allowFileAccess = uri.scheme == "file"
            settings.allowContentAccess = true
            settings.blockNetworkLoads = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url ?: return true
                    val navigation = savedHtmlNavigation(
                        scheme = target.scheme,
                        isMainFrame = request.isForMainFrame,
                        hasGesture = request.hasGesture(),
                        isRedirect = request.isRedirect,
                        isSameDocumentProvider = target.authority == sourceUri?.authority
                    )
                    if (navigation == SavedHtmlNavigation.LOAD_IN_VIEW) {
                        // Read and sanitize the page like the first document; loadUrl would skip the size limit
                        // and the sanitizer.
                        loadSavedHtml(target, finishOnFailure = false)
                        return true
                    }
                    if (navigation == SavedHtmlNavigation.OPEN_EXTERNALLY) {
                        val _ = runCatching { startActivity(Intent(Intent.ACTION_VIEW, target)) }
                    }
                    return true
                }

                // Without this the renderer's death takes the whole app process
                // down. Rebuild the view once (the document is re-read from its
                // source); a renderer that dies again means the page itself is
                // the trigger, so give up instead of looping.
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    handleRenderProcessGone(view)
                    return true
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val target = request?.url
                    return if (target == null || isPrivateAppUri(target) ||
                        target.scheme in setOf("http", "https") ||
                        (target.scheme == "content" && target.authority != sourceUri?.authority)) {
                        WebResourceResponse("text/plain", "UTF-8", null)
                    } else {
                        super.shouldInterceptRequest(view, request)
                    }
                }
            }
        }
        setContentView(webView)
        ViewCompat.setOnApplyWindowInsetsListener(webView) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        protectSnapshotsWhileAppLockIsSet()
        loadSavedHtml(uri, finishOnFailure = true)
    }

    private fun loadSavedHtml(uri: Uri, finishOnFailure: Boolean) {
        lifecycleScope.launch {
            val sanitizedHtml = withContext(Dispatchers.IO) {
                val isHtml = finishOnFailure || isSupportedSavedHtmlDocument(
                    runCatching { contentResolver.getType(uri) }.getOrNull(),
                    uri.path
                )
                if (!isHtml || isPrivateAppUri(uri)) null else readSavedHtmlDocument(uri)?.let(::sanitizeSavedHtmlDocument)
            }
            if (webViewDestroyed || isFinishing || isDestroyed) return@launch
            if (sanitizedHtml == null) {
                if (finishOnFailure) finish()
                return@launch
            }
            sourceUri = uri
            webView.loadDataWithBaseURL(
                savedHtmlDocumentBaseUrl(uri),
                sanitizedHtml,
                "text/html",
                "UTF-8",
                null
            )
        }
    }

    /**
     * MainActivity keeps the app out of the recent-apps snapshot while an app lock is set; a saved thread opened
     * here is the app's window too. The lock screen itself is not shown: the document is an exported file that any
     * file manager can already read.
     */
    private fun protectSnapshotsWhileAppLockIsSet() {
        val store = runCatching { appStateStoreProvider.get() }.getOrNull()
        applySnapshotProtection(true) // Until the setting is read.
        if (store == null) return
        lifecycleScope.launch {
            runCatching { store.appLockPasswordHash.collect { applySnapshotProtection(it != null) } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; applySnapshotProtection(true) }
        }
    }

    private fun applySnapshotProtection(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(!enabled)
        } else if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun handleRenderProcessGone(view: WebView?) {
        val gone = view ?: webView
        (gone.parent as? ViewGroup)?.removeView(gone)
        if (!webViewDestroyed) {
            webViewDestroyed = true
            gone.destroy()
        }
        if (renderProcessGoneCount >= 1 || isFinishing || isDestroyed) {
            Toast.makeText(this, "保存済みスレを表示できませんでした", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        renderProcessGoneCount += 1
        recreate()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_RENDER_PROCESS_GONE_COUNT, renderProcessGoneCount)
    }

    private fun isPrivateAppFileUri(uri: Uri): Boolean {
        val path = uri.path ?: return true
        val canonical = runCatching { java.io.File(path).canonicalPath }.getOrNull() ?: return true
        val roots = buildList {
            add(applicationInfo.dataDir)
            add(filesDir.parentFile?.path)
            add(applicationInfo.deviceProtectedDataDir)
        }.filterNotNull().flatMap { root ->
            listOfNotNull(root, runCatching { java.io.File(root).canonicalPath }.getOrNull())
        }
        return isInsidePrivateAppStorage(canonical, roots)
    }

    private fun isPrivateAppUri(uri: Uri): Boolean {
        if (uri.scheme == "file") return isPrivateAppFileUri(uri)
        if (uri.scheme != "content") return false
        val authority = contentProviderAuthority(uri.authority) ?: return true
        val owner = runCatching { packageManager.resolveContentProvider(authority, 0)?.packageName }.getOrNull()
        if (owner != packageName) return false
        // The provider exposes internal files/cache as well as external saves.
        // Resolve the descriptor so aliases and links obey the same rule as file://.
        return runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                val path = android.system.Os.readlink("/proc/self/fd/${descriptor.fd}")
                isPrivateAppFileUri(Uri.fromFile(java.io.File(path)))
            } ?: true
        }.getOrDefault(true)
    }

    private suspend fun readSavedHtmlDocument(uri: Uri): String? {
        return runSuspendCatchingPreservingCancellation {
            // Sized from the file when it tells its size, so the buffer is not grown (and copied) again and again.
            // On a worker of its own: closing the page stops the other app's open and read instead of waiting on them
            // (OutsideDocuments).
            com.valoser.futacha.shared.util.outsideCall { runInterruptible {
                val knownSize = runCatching { descriptor(contentResolver, uri) { it.statSize } }.getOrNull() ?: -1L
                if (knownSize > MAX_SAVED_HTML_VIEWER_BYTES) return@runInterruptible null
                read(contentResolver, uri) { input ->
                    // Through the shared bounded read: one array of the told size, or pieces with the memory left
                    // asked for each one; a stream giving nothing ends. A buffer of its own grew and copied itself.
                    val bytes = try {
                        input.readBytesWithin(MAX_SAVED_HTML_VIEWER_BYTES.toLong(), "saved page", knownSize.takeIf { it > 0 })
                    } catch (_: com.valoser.futacha.shared.util.ReadLimitExceededException) {
                        return@read null
                    }
                    bytes.decodeToString()
                }
            } }.getOrThrow()
        }.getOrNull()
    }

    override fun onDestroy() {
        if (::webView.isInitialized && !webViewDestroyed) {
            webViewDestroyed = true
            webView.destroy()
        }
        super.onDestroy()
    }
}
