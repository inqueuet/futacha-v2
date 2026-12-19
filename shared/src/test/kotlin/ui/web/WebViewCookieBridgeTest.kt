package com.valoser.futacha.shared.ui.web

import android.webkit.WebView
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.cookie.WebViewCookieOut
import com.valoser.futacha.shared.network.cookie.webViewSetCookies
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Putting cookies into a WebView never holds the caller's thread (the UI thread on a device): the store answers later,
 * slowly, and the page loads once, after the last cookie is in.
 */
class WebViewCookieBridgeTest {
    /** A store that answers each set after [delayMillis] on a thread of its own, as a slow device's would. */
    private class SlowStore(private val delayMillis: Long, private val answersEachTwice: Boolean = false) : WebViewCookieBridge.Store {
        val set = CopyOnWriteArrayList<String>()
        override fun setAcceptCookie(webView: WebView) = Unit
        override fun setCookie(url: String, value: String, whenSet: () -> Unit) {
            set += value
            Thread {
                Thread.sleep(delayMillis)
                whenSet()
                if (answersEachTwice) whenSet()
            }.start()
        }
        override fun getCookie(url: String): String? = null
        override fun removeAllCookies(whenDone: () -> Unit) = whenDone()
    }

    private val cookies = webViewSetCookies(
        (1..3).map { StoredCookie(name = "c$it", value = "v", domain = "example.com", path = "/", hostOnly = true) },
        System.currentTimeMillis(),
    ).map { (it as WebViewCookieOut.Accepted).cookie }

    @Test fun theCallersThreadIsFreeAtOnceAndThePageLoadsOnceAfterTheLast() {
        val store = SlowStore(delayMillis = 400)
        val loads = AtomicInteger()
        val loaded = CountDownLatch(1)
        val started = System.nanoTime()
        WebViewCookieBridge.put("https://example.com/", cookies, store) { loads.incrementAndGet(); loaded.countDown() }
        val heldMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue(heldMillis < 200, "the caller's thread was held $heldMillis ms")
        assertEquals(0, loads.get(), "nothing loads before the cookies are in")
        assertTrue(loaded.await(10, TimeUnit.SECONDS))
        Thread.sleep(200)
        assertEquals(1, loads.get())
        assertEquals(cookies.map { it.header }, store.set.toList())
    }

    @Test fun aStoreThatAnswersTwiceStillLoadsThePageOnce() {
        val loads = AtomicInteger()
        val loaded = CountDownLatch(1)
        WebViewCookieBridge.put("https://example.com/", cookies, SlowStore(delayMillis = 50, answersEachTwice = true)) {
            loads.incrementAndGet(); loaded.countDown()
        }
        assertTrue(loaded.await(10, TimeUnit.SECONDS))
        Thread.sleep(300)
        assertEquals(1, loads.get())
    }

    @Test fun noCookiesLoadsAtOnce() {
        var loads = 0
        WebViewCookieBridge.put("https://example.com/", emptyList(), SlowStore(delayMillis = 10_000)) { loads++ }
        assertEquals(1, loads)
    }

    /** A removal reaches the store as two expired cookies (host only and domain) on https, and removeAll as one call. */
    @Test fun androidWebViewCookiesRemoveBothFormsAndEverything() = kotlinx.coroutines.runBlocking {
        val store = SlowStore(delayMillis = 10)
        var removedAll = 0
        val removing = object : WebViewCookieBridge.Store by store {
            override fun removeAllCookies(whenDone: () -> Unit) { removedAll++; whenDone() }
        }
        val cookies = AndroidWebViewCookies(removing, kotlinx.coroutines.Dispatchers.Unconfined)
        cookies.remove(".dec.2chan.net", "/b/", "cxyl")
        assertEquals(2, store.set.size)
        assertTrue(store.set.all { it.startsWith("cxyl=; Max-Age=0;") && it.contains("Path=/b/") && it.contains("Secure") })
        assertEquals(1, store.set.count { it.endsWith("; Domain=dec.2chan.net") })
        cookies.removeAll()
        assertEquals(1, removedAll)
    }
}
