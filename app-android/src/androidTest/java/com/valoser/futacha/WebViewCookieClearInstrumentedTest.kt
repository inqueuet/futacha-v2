@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.valoser.futacha

import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.ui.web.WebViewCookieBridge
import com.valoser.futacha.shared.ui.web.androidWebViewCookies
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What the person is promised, on Android's own WebView store: a cookie deleted in the Cookie screen is gone from the
 * WebView too, whether a page set it for its host only or for its domain, secure or not, and "すべて削除" leaves the
 * WebView nothing to send to the image search.
 */
class WebViewCookieClearInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val cookies = androidWebViewCookies()

    private fun set(url: String, value: String) {
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync { CookieManager.getInstance().setCookie(url, value) { done.countDown() } }
        check(done.await(10, TimeUnit.SECONDS))
    }

    private fun header(url: String): String? {
        var value: String? = null
        instrumentation.runOnMainSync { value = CookieManager.getInstance().getCookie(url) }
        return value
    }

    private fun names(url: String) = header(url).orEmpty().split(";").map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }

    @After fun clear() {
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync { CookieManager.getInstance().removeAllCookies { done.countDown() } }
        done.await(10, TimeUnit.SECONDS)
    }

    @Test fun aDeletedCookieIsGoneFromTheWebViewInEveryForm() = runBlocking {
        set("https://dec.futacha-cookie-clear.test/b/", "hostonly=a; Path=/b/; Secure")
        set("https://dec.futacha-cookie-clear.test/", "domainwide=b; Domain=futacha-cookie-clear.test; Path=/")
        set("https://may.futacha-cookie-clear.test/", "plain=c; Path=/")
        set("https://may.futacha-cookie-clear.test/", "kept=d; Path=/")
        assertEquals(setOf("hostonly", "domainwide"), names("https://dec.futacha-cookie-clear.test/b/").toSet())

        withTimeout(10_000) {
            cookies.remove("dec.futacha-cookie-clear.test", "/b/", "hostonly")
            cookies.remove(".futacha-cookie-clear.test", "/", "domainwide")
            cookies.remove("may.futacha-cookie-clear.test", "/", "plain")
        }

        assertEquals(emptyList<String>(), names("https://dec.futacha-cookie-clear.test/b/"))
        assertEquals(listOf("kept"), names("https://may.futacha-cookie-clear.test/"))
    }

    @Test fun clearAllLeavesTheWebViewNothingToSend() = runBlocking {
        set("https://futacha-cookie-clear.test/", "a=1; Path=/; Secure")
        set("https://other.futacha-cookie-clear.test/", "b=2; Domain=futacha-cookie-clear.test; Path=/")
        assertFalse(header("https://other.futacha-cookie-clear.test/").isNullOrEmpty())

        withTimeout(10_000) { cookies.removeAll() }

        assertNull(header("https://futacha-cookie-clear.test/"))
        assertNull(header("https://other.futacha-cookie-clear.test/"))
    }

    /**
     * The clear the Cookie screen offers with nothing in the app's list: a search site's own cookie, held only by the
     * WebView, is gone once the clear returns, and the app's list stays empty.
     */
    @Test fun clearingWithNothingListedEmptiesTheWebViewToo() = runBlocking {
        set("https://search.futacha-cookie-clear.test/", "siteown=1; Path=/; Secure")
        val repository = com.valoser.futacha.shared.repository.CookieRepository(
            com.valoser.futacha.shared.network.PersistentCookieStorage(
                com.valoser.futacha.shared.util.createFileSystem(instrumentation.targetContext),
                "private/test-cookies/${java.util.UUID.randomUUID()}.json",
            ),
            cookies,
        )
        assertEquals(emptyList<Any>(), repository.listCookies())
        assertFalse(header("https://search.futacha-cookie-clear.test/").isNullOrEmpty())

        withTimeout(10_000) { repository.clearAll() }

        assertNull(header("https://search.futacha-cookie-clear.test/"))
        assertEquals(emptyList<Any>(), repository.listCookies())
    }

    /** A page's frames from other sites (ads, trackers) keep nothing in the store: third-party cookies are off. */
    @Test fun aSearchPageKeepsNoThirdPartyCookies() {
        var accepts = true
        var own = false
        instrumentation.runOnMainSync {
            val view = android.webkit.WebView(instrumentation.targetContext)
            WebViewCookieBridge.acceptCookies(view)
            accepts = CookieManager.getInstance().acceptThirdPartyCookies(view)
            own = CookieManager.getInstance().acceptCookie()
            view.destroy()
        }
        assertTrue("the page's own cookies are kept", own)
        assertFalse("third-party cookies are kept", accepts)
    }
}
