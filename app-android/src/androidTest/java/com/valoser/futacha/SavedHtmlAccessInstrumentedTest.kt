package com.valoser.futacha

import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.shared.service.TitlesOutsideTheApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The saved-HTML viewer runs in a process of its own (`:saved_html`), so this test reaches it as another app would: it
 * starts it and reads the screen. What a page may load is the viewer's guard, checked here in this process and on a
 * real WebView's requests.
 */
@RunWith(AndroidJUnit4::class)
class SavedHtmlAccessInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val device = UiDevice.getInstance(instrumentation)
    private val activities = context.getSystemService(ActivityManager::class.java)
    private val guard = SavedHtmlPageGuard(context)

    private fun uri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    private fun viewIntent(source: Uri) = Intent(context, SavedHtmlViewerActivity::class.java)
        .setAction(Intent.ACTION_VIEW).setDataAndType(source, "text/html")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun viewerPid(): Int? = activities.runningAppProcesses.orEmpty()
        .firstOrNull { it.processName == context.packageName + SAVED_HTML_PROCESS }?.pid

    private fun viewerShown(): Boolean = activities.appTasks.any {
        runCatching { it.taskInfo?.topActivity?.className }.getOrNull() == SavedHtmlViewerActivity::class.java.name
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            check(android.os.SystemClock.uptimeMillis() < deadline) { what }
            android.os.SystemClock.sleep(50)
        }
    }

    @After fun closeTheViewer() {
        activities.appTasks.filter {
            runCatching { it.taskInfo?.topActivity?.className }.getOrNull() == SavedHtmlViewerActivity::class.java.name
        }.forEach { runCatching { it.finishAndRemoveTask() } }
    }

    /** A line of a page as the system tells it: its text, or its description from the WebView of Android 8. */
    private fun lineForms(words: String) = listOf(By.textContains(words), By.descContains(words))

    private fun shownLine(words: String): androidx.test.uiautomator.UiObject2? {
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            lineForms(words).firstNotNullOfOrNull { device.wait(Until.findObject(it), 200) }?.let { return it }
        }
        return null
    }

    /** The viewer refuses a private document after reading the provider's descriptor, so it closes soon after it opened. */
    private fun assertRefusedOnDevice(source: Uri, secret: String) {
        context.startActivity(viewIntent(source))
        await("the viewer's process starts") { viewerPid() != null }
        await("the viewer closes again") { !viewerShown() }
        assertFalse(lineForms(secret).any(device::hasObject))
    }

    @Test fun ownProviderCannotExposeAnInternalHtmlDocument() {
        val privateHtml = File(context.filesDir, "futacha/round2-private-${System.nanoTime()}.html")
        privateHtml.parentFile!!.mkdirs()
        privateHtml.writeText("<html><body>private data</body></html>")
        try {
            assertTrue(guard.isPrivateAppUri(uri(privateHtml)))
            assertRefusedOnDevice(uri(privateHtml), "private data")
        } finally { privateHtml.delete() }
    }

    /** `content://0@<authority>/...` opens the same provider; the user prefix must not make it look foreign. */
    @Test fun userPrefixedAuthorityCannotExposeAnInternalHtmlDocument() {
        val privateHtml = File(context.filesDir, "futacha/user-prefix-private-${System.nanoTime()}.html")
        privateHtml.parentFile!!.mkdirs()
        privateHtml.writeText("<html><body>private data</body></html>")
        try {
            val plain = uri(privateHtml)
            val prefixed = plain.buildUpon().encodedAuthority("0@" + plain.encodedAuthority).build()
            assertTrue(guard.isPrivateAppUri(prefixed))
            assertRefusedOnDevice(prefixed, "private data")
        } finally { privateHtml.delete() }
    }

    /** The real entry point: an external save shared through this app's FileProvider, shown by another process. */
    @Test fun externalSaveOpensInItsOwnProcessAndKeepsPrivateFilesBlocked() {
        val external = File(requireNotNull(context.getExternalFilesDir(null)), "Documents/futacha/round3-html-${System.nanoTime()}").apply { mkdirs() }
        val savedHtml = File(external, "thread.html").apply { writeText("<html><body>saved thread in its own process</body></html>") }
        val image = File(external, "image.png").apply { writeBytes(byteArrayOf(1)) }
        val privateHtml = File(context.cacheDir, "compat_post_preview/round3-secret-${System.nanoTime()}.html").apply {
            parentFile!!.mkdirs()
            writeText("secret")
        }
        try {
            val source = uri(savedHtml)
            assertFalse(guard.blocks(uri(image), source))
            assertTrue(guard.blocks(uri(privateHtml), source))
            assertTrue(guard.blocks(Uri.fromFile(privateHtml), source))
            assertTrue(guard.blocks(Uri.fromFile(image), source))
            assertTrue(guard.blocks(Uri.parse("content://other.provider/image.png"), source))
            assertTrue(guard.blocks(Uri.parse("https://example.test/image.png"), source))
            assertTrue(guard.blocks(Uri.parse("ftp://example.test/image.png"), source))
            // The document itself, shown through loadDataWithBaseURL, is asked for as data: and must load.
            assertFalse(guard.blocks(Uri.parse("data:text/html;charset=utf-8;base64,PGI+eDwvYj4="), source))

            context.startActivity(viewIntent(source))
            val line = checkNotNull(shownLine("saved thread in its own process")) { "the page was not shown" }
            val clock = context.resources.run { getDimensionPixelSize(getIdentifier("status_bar_height", "dimen", "android")) }
            assertTrue("the first line lies below the clock: ${line.visibleBounds} under $clock", clock > 0 && line.visibleBounds.top >= clock)
            val pid = viewerPid()
            assertNotNull(pid)
            assertNotEquals("drawn in a process of its own", android.os.Process.myPid(), pid)
        } finally { privateHtml.delete(); external.deleteRecursively() }
    }

    /** A file page loads its own folder's files only: not the app's private files, not a folder beside it. */
    @Test fun aFilePageLoadsOnlyItsOwnFoldersFilesOnARealWebView() {
        val base = File(requireNotNull(context.getExternalFilesDir(null)), "Documents/futacha/round4-html-${System.nanoTime()}")
        val external = File(base, "thread").apply { mkdirs() }
        val savedHtml = File(external, "thread.html").apply { writeText("<html><body>saved thread</body></html>") }
        val image = File(external, "b/src/image.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        val beside = File(base, "other/beside.html").apply { parentFile!!.mkdirs(); writeText("beside") }
        val privateHtml = File(context.cacheDir, "compat_post_preview/round2-secret-${System.nanoTime()}.html").apply {
            parentFile!!.mkdirs()
            writeText("secret")
        }
        val source = Uri.fromFile(savedHtml)
        assertFalse(guard.blocks(Uri.fromFile(image), source))
        assertTrue(guard.blocks(Uri.fromFile(beside), source))
        assertTrue(guard.blocks(Uri.fromFile(File(external, "../other/beside.html")), source))
        assertTrue(guard.blocks(Uri.fromFile(privateHtml), source))
        assertTrue(guard.blocks(uri(privateHtml), source))

        val asked = CopyOnWriteArraySet<Uri>()
        val blocked = CopyOnWriteArraySet<Uri>()
        var view: WebView? = null
        try {
            instrumentation.runOnMainSync {
                view = WebView(context).apply {
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = true
                    settings.blockNetworkLoads = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                            val target = request?.url ?: return null
                            if (target.scheme != "file") return null
                            asked.add(target)
                            return if (guard.blocks(target, source)) {
                                blocked += target
                                WebResourceResponse("text/plain", "UTF-8", null)
                            } else null
                        }
                    }
                    loadDataWithBaseURL(savedHtmlDocumentBaseUrl(source),
                        "<html><body>saved<img src=\"b/src/image.png\"><iframe src=\"${Uri.fromFile(privateHtml)}\"></iframe>" +
                            "<iframe src=\"../other/beside.html\"></iframe></body></html>", "text/html", "UTF-8", null)
                }
            }
            fun canonical(of: Collection<Uri>) = of.map { File(it.path!!).canonicalPath }.toSet()
            val wanted = setOf(image.canonicalPath, privateHtml.canonicalPath, File(base, "other/beside.html").canonicalPath)
            await("the WebView asked for each file") { canonical(asked).containsAll(wanted) }
            assertEquals(setOf(privateHtml.canonicalPath, File(base, "other/beside.html").canonicalPath), canonical(blocked))
        } finally {
            instrumentation.runOnMainSync { view?.destroy() }
            privateHtml.delete(); base.deleteRecursively()
        }
    }

    /** The main process answers the viewer's question about the lock as its titles flag says: set or not yet known. */
    @Test fun theMainProcessTellsWhetherTheLockIsSet() = runBlocking {
        val before = TitlesOutsideTheApp.hidden.value
        try {
            TitlesOutsideTheApp.setLockSet(true)
            assertTrue(AppLockSetAnswerProvider.lockSetOrUnknown(context))
            TitlesOutsideTheApp.setLockSet(false)
            assertFalse(AppLockSetAnswerProvider.lockSetOrUnknown(context))
        } finally { TitlesOutsideTheApp.setLockSet(before) }
    }
}
