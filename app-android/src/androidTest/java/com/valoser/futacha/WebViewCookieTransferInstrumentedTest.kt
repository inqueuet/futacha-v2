@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.valoser.futacha

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.cookie.WebViewCookieOut
import com.valoser.futacha.shared.network.cookie.webViewSetCookies
import com.valoser.futacha.shared.ui.web.WebViewCookieBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * What the person is promised, on Android's own WebView: a cookie the jar keeps HttpOnly is not readable by the page's
 * script once it crosses into a WebView (earlier the transfer dropped HttpOnly and the page could read it), and the
 * WebView hands the request header back for the import.
 */
class WebViewCookieTransferInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val site = "https://futacha-cookie-transfer.test/"
    private var view: WebView? = null

    private fun cookie(name: String, value: String, httpOnly: Boolean) = StoredCookie(
        name = name, value = value, domain = "futacha-cookie-transfer.test", path = "/", hostOnly = true,
        expiresAtMillis = System.currentTimeMillis() + 3_600_000L, secure = true, httpOnly = httpOnly,
    )

    @After fun clear() {
        instrumentation.runOnMainSync { view?.destroy() }
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync { android.webkit.CookieManager.getInstance().removeAllCookies { done.countDown() } }
        done.await(10, TimeUnit.SECONDS)
    }

    /** `document.cookie` of a page on [site] after the jar's [cookies] were put in through the bridge. */
    private fun scriptSees(cookies: List<StoredCookie>): String {
        val set = webViewSetCookies(cookies, System.currentTimeMillis()).map { (it as WebViewCookieOut.Accepted).cookie }
        val loaded = CountDownLatch(1)
        val seen = AtomicReference<String>()
        val read = CountDownLatch(1)
        instrumentation.runOnMainSync {
            val webView = WebView(instrumentation.targetContext).also { view = it }
            webView.settings.javaScriptEnabled = true
            WebViewCookieBridge.acceptCookies(webView)
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(page: WebView, url: String?) = loaded.countDown()
            }
            WebViewCookieBridge.put(site, set) {
                webView.loadDataWithBaseURL(site, "<html><body>cookies</body></html>", "text/html", "UTF-8", null)
            }
        }
        assertTrue("the page loaded", loaded.await(30, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            checkNotNull(view).evaluateJavascript("document.cookie") { seen.set(it); read.countDown() }
        }
        assertTrue("the script answered", read.await(30, TimeUnit.SECONDS))
        return seen.get().trim('"')
    }

    @Test fun anHttpOnlyCookieIsNotReadableByThePageAndAPlainOneIs() {
        val seen = scriptSees(listOf(cookie("plain", "p1", httpOnly = false), cookie("secret", "AUDIT_CANARY", httpOnly = true)))
        assertTrue("the plain cookie is there: $seen", "plain=p1" in seen)
        assertTrue("the HttpOnly cookie is hidden from the script: $seen", "AUDIT_CANARY" !in seen)
        val header = WebViewCookieBridge.requestHeaderFor(site).orEmpty()
        assertEquals("the request carries both: $header", setOf("plain=p1", "secret=AUDIT_CANARY"), header.split("; ").toSet())
    }
}
