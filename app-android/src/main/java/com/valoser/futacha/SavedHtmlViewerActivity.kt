package com.valoser.futacha

import com.valoser.futacha.shared.web.FutachaWebViews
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
import androidx.activity.SystemBarStyle
import com.valoser.futacha.shared.util.LatestPickedRead
import com.valoser.futacha.shared.util.contentProviderAuthority
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

// A thread page is fetched up to 20 MiB of Shift_JIS and saved as UTF-8, where a Japanese letter takes 3 bytes instead
// of 2: a saved page can be up to half as large again. At 21 MiB a page the app had saved could not be opened.
private const val MAX_SAVED_HTML_VIEWER_BYTES = 31 * 1024 * 1024
private const val STATE_RENDER_PROCESS_GONE_COUNT = "savedHtmlRenderProcessGoneCount"
private const val STATE_SHOWN_PAGE = "savedHtmlShownPage"
private const val STATE_SCROLL_X = "savedHtmlScrollX"
private const val STATE_SCROLL_Y = "savedHtmlScrollY"

/** A shown page's address longer than this is not kept in the saved state (it crosses Binder): the opened one is shown. */
internal const val MAX_SAVED_HTML_PAGE_URI_CHARS = 4_096

/**
 * The page to show again when the window is made again (rotation, a new renderer): the page that was shown, when it is
 * still one of the opened document's provider (the only pages the viewer follows), else the opened document. The page
 * is read and checked again as any followed link is (type, size, private storage); only the address is taken from the
 * saved state.
 */
internal fun savedHtmlPageToRestore(opened: Uri, saved: String?): Uri {
    val page = saved?.takeIf { it.length <= MAX_SAVED_HTML_PAGE_URI_CHARS }?.let(Uri::parse) ?: return opened
    val sameProvider = page.scheme == "content" && opened.scheme == "content" &&
        contentProviderAuthority(page.authority) != null &&
        contentProviderAuthority(page.authority) == contentProviderAuthority(opened.authority)
    return if (sameProvider) page else opened
}

/**
 * Whether the window's snapshot is kept out of the recent apps, asked again each time the window comes back: it is
 * protected at once while the answer is awaited, and only the answer to the newest ask is applied (an older, slower
 * "no lock" never undoes a later "lock set").
 */
internal class LatestSnapshotProtection(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val lockSetOrUnknown: suspend () -> Boolean,
    private val apply: (Boolean) -> Unit,
) {
    private val asks = LatestPickedRead(scope)

    fun askAgain() {
        apply(true)
        val _ = asks.start { isLatest ->
            val protect = lockSetOrUnknown()
            if (isLatest()) apply(protect)
        }
    }
}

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
 * Whether [targetCanonical] lies in the folder of the opened document [documentCanonical] or below it (both resolved,
 * so `..` and links obey the same rule). A saved page refers to its own images next to it; another file on the device
 * is not the page's to show.
 */
internal fun isInsideOpenedFolder(targetCanonical: String, documentCanonical: String): Boolean {
    val folder = documentCanonical.substringBeforeLast('/', missingDelimiterValue = "")
    return folder.isNotEmpty() && targetCanonical.startsWith("$folder/")
}

/**
 * What a saved page may load: nothing from the network, nothing of the app's own private storage (by any path or
 * provider), content only from the opened document's provider, and files only from the opened file's folder.
 */
internal class SavedHtmlPageGuard(private val context: android.content.Context) {
    /**
     * Whether [target], asked for by the page opened from [source], is answered with nothing. The document itself
     * (shown through loadDataWithBaseURL, asked for as `data:`) and inline `data:` and `about:` reach no file and no
     * network; every other scheme not named here is refused.
     */
    fun blocks(target: Uri?, source: Uri?): Boolean = when {
        target == null -> true
        target.scheme?.lowercase() in INLINE_SCHEMES -> false
        isPrivateAppUri(target) -> true
        target.scheme == "content" -> contentProviderAuthority(target.authority) != contentProviderAuthority(source?.authority)
        target.scheme == "file" -> source?.scheme != "file" || !fileInsideFolderOf(target, source)
        else -> true
    }

    private companion object {
        val INLINE_SCHEMES = setOf("data", "about")
    }

    private fun canonical(uri: Uri): String? = uri.path?.let { path -> runCatching { java.io.File(path).canonicalPath }.getOrNull() }

    private fun fileInsideFolderOf(target: Uri, source: Uri): Boolean {
        val document = canonical(source) ?: return false
        val wanted = canonical(target) ?: return false
        return isInsideOpenedFolder(wanted, document)
    }

    private fun isPrivateAppFileUri(uri: Uri): Boolean {
        val path = uri.path ?: return true
        val canonical = runCatching { java.io.File(path).canonicalPath }.getOrNull() ?: return true
        val info = context.applicationInfo
        val roots = buildList {
            add(info.dataDir)
            add(context.filesDir.parentFile?.path)
            add(info.deviceProtectedDataDir)
        }.filterNotNull().flatMap { root ->
            listOfNotNull(root, runCatching { java.io.File(root).canonicalPath }.getOrNull())
        }
        return isInsidePrivateAppStorage(canonical, roots)
    }

    fun isPrivateAppUri(uri: Uri): Boolean {
        if (uri.scheme == "file") return isPrivateAppFileUri(uri)
        if (uri.scheme != "content") return false
        val authority = contentProviderAuthority(uri.authority) ?: return true
        val owner = runCatching { context.packageManager.resolveContentProvider(authority, 0)?.packageName }.getOrNull()
        if (owner != context.packageName) return false
        // The provider exposes internal files/cache as well as external saves.
        // Resolve the descriptor so aliases and links obey the same rule as file://.
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                val path = android.system.Os.readlink("/proc/self/fd/${descriptor.fd}")
                isPrivateAppFileUri(Uri.fromFile(java.io.File(path)))
            } ?: true
        }.getOrDefault(true)
    }
}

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

/** What the saved page is drawn on, whatever the system's dark mode. */
internal const val SAVED_HTML_BACKGROUND: Int = Color.WHITE

/** Bars for a page drawn on [SAVED_HTML_BACKGROUND]: dark icons on it, in light and dark mode alike. */
internal fun savedHtmlBarStyle(): SystemBarStyle = SystemBarStyle.light(SAVED_HTML_BACKGROUND, SAVED_HTML_BACKGROUND)

/**
 * Opens an exported/saved thread HTML file without enabling script or remote resources, in a process of its own
 * (`:saved_html`): the page is another app's file, so its WebView keeps a data folder of its own, and nothing here opens
 * the app's settings or database (SavedHtmlProcessTest). The lock setting is asked of the main process.
 */
class SavedHtmlViewerActivity : ComponentActivity() {
    private val guard by lazy { SavedHtmlPageGuard(this) }

    private lateinit var webView: WebView
    /** The page shown now (the opened document, or a page of its provider followed from it): kept in the saved state. */
    private var shownUri: Uri? = null
    /** Where to scroll the next page that finishes loading (a page shown again after the window was made again). */
    private var pendingScroll: Pair<Int, Int>? = null
    private var webViewDestroyed = false
    private var renderProcessGoneCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        // The page is always drawn on white (saved threads are light pages): the bars say so, in dark mode too, or
        // their light icons vanish on the white page behind them.
        enableEdgeToEdge(statusBarStyle = savedHtmlBarStyle(), navigationBarStyle = savedHtmlBarStyle())
        super.onCreate(savedInstanceState)
        // This window shows an exported file without the app lock screen, and opening it stops the main activity, which
        // locks the app and stops every page: while it is in front, its page runs.
        FutachaWebViews.keepPagesRunningWhileResumed(this)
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
        // What every request and navigation is judged against, fixed for the window's life: every page shown here is
        // the opened document or one of its provider's (the only pages followed), so no page's request is judged
        // against another page, and no thread reads a value the main thread changes.
        val opened: Uri = uri
        webView = FutachaWebViews.create(this).apply {
            setBackgroundColor(SAVED_HTML_BACKGROUND)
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
                        isSameDocumentProvider = contentProviderAuthority(target.authority) == contentProviderAuthority(opened.authority)
                    )
                    if (navigation == SavedHtmlNavigation.LOAD_IN_VIEW) {
                        // Read and sanitize the page like the first document; loadUrl would skip the size limit
                        // and the sanitizer.
                        loadSavedHtml(target, typeChecked = false, onFailure = {})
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
                override fun onPageFinished(view: WebView?, url: String?) {
                    val scroll = pendingScroll ?: return
                    pendingScroll = null
                    // After the layout of the page that just loaded, so the place is not cut to its empty height.
                    view?.post { view.scrollTo(scroll.first, scroll.second) }
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    handleRenderProcessGone(view)
                    return true
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    return if (guard.blocks(request?.url, opened)) {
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
        val page = savedHtmlPageToRestore(opened, savedInstanceState?.getString(STATE_SHOWN_PAGE))
        pendingScroll = savedInstanceState?.let { it.getInt(STATE_SCROLL_X) to it.getInt(STATE_SCROLL_Y) }
        if (page == opened) {
            loadSavedHtml(opened, typeChecked = true, onFailure = ::finish)
        } else {
            // The page followed before is read and checked again; gone or refused, the opened document is shown, at
            // its top.
            loadSavedHtml(page, typeChecked = false, onFailure = {
                pendingScroll = null
                loadSavedHtml(opened, typeChecked = true, onFailure = ::finish)
            })
        }
    }

    /**
     * The newest document asked for wins: a link followed while an earlier page is still being read stops that read,
     * and only the newest read is shown (a slow earlier page never replaces a later one, and is never read on).
     */
    private val loads by lazy { LatestPickedRead(lifecycleScope) }

    /** [typeChecked]: the opened document, whose type the intent already said; [onFailure] when it cannot be shown. */
    private fun loadSavedHtml(uri: Uri, typeChecked: Boolean, onFailure: () -> Unit) {
        val _ = loads.start { isLatest ->
            val sanitizedHtml = withContext(Dispatchers.IO) {
                val isHtml = typeChecked || isSupportedSavedHtmlDocument(
                    com.valoser.futacha.shared.util.outsideType(contentResolver, uri),
                    uri.path
                )
                if (!isHtml || guard.isPrivateAppUri(uri)) null else readSavedHtmlDocument(uri)?.let(::sanitizeSavedHtmlDocument)
            }
            if (!isLatest() || webViewDestroyed || isFinishing || isDestroyed) return@start
            if (sanitizedHtml == null) {
                onFailure()
                return@start
            }
            shownUri = uri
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
     * file manager can already read. Protected until the main process says no lock is set, asked again each time the
     * window comes back (the lock may have been set meanwhile, in a window beside it).
     */
    private fun protectSnapshotsWhileAppLockIsSet() {
        applySnapshotProtection(true)
        val protection = LatestSnapshotProtection(
            lifecycleScope,
            lockSetOrUnknown = { AppLockSetAnswerProvider.lockSetOrUnknown(this@SavedHtmlViewerActivity) },
            apply = ::applySnapshotProtection,
        )
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) = protection.askAgain()
        })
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
            FutachaWebViews.destroy(gone)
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
        // The page shown and where it was: a link followed is shown again, at its place, after a rotation or a new
        // renderer (before, the window went back to the opened document).
        shownUri?.toString()?.takeIf { it.length <= MAX_SAVED_HTML_PAGE_URI_CHARS }?.let { outState.putString(STATE_SHOWN_PAGE, it) }
        if (::webView.isInitialized && !webViewDestroyed) {
            outState.putInt(STATE_SCROLL_X, webView.scrollX)
            outState.putInt(STATE_SCROLL_Y, webView.scrollY)
        }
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
            FutachaWebViews.destroy(webView)
        }
        super.onDestroy()
    }
}
