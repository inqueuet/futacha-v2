package com.valoser.futacha

import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.web.FutachaWebViews
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the person is promised under the app lock, on Android's own WebView: a page's script really stops (it counts
 * through a timer, and the count stands still for three seconds), and runs again on unlock. The check is first shown
 * able to see a running script: `onPause()` alone, which was the earlier stop, only slows the page's timers (the
 * WebView takes the page as hidden), so the count still moves.
 */
class WebViewLockInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ticks = AtomicInteger()
    private var view: WebView? = null

    private inner class Ticks {
        @JavascriptInterface fun tick() { ticks.incrementAndGet() }
    }

    private fun startCountingPage() {
        val loaded = CountDownLatch(1)
        instrumentation.runOnMainSync {
            val webView = checkNotNull(FutachaWebViews.createOrNull(instrumentation.targetContext)).also { view = it }
            webView.settings.javaScriptEnabled = true
            webView.addJavascriptInterface(Ticks(), "Ticks")
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(page: WebView, url: String?) = loaded.countDown()
            }
            webView.loadDataWithBaseURL(
                "https://futacha-lock.test/",
                "<html><body><script>setInterval(function () { Ticks.tick(); }, 40);</script></body></html>",
                "text/html", "UTF-8", null,
            )
        }
        assertTrue("the page loaded", loaded.await(30, TimeUnit.SECONDS))
        waitForTicks(5)
    }

    private fun waitForTicks(atLeastMore: Int) {
        val from = ticks.get()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (ticks.get() < from + atLeastMore && System.nanoTime() < until) Thread.sleep(20)
        assertTrue("the script counted ${ticks.get() - from} of $atLeastMore", ticks.get() >= from + atLeastMore)
    }

    /** How much the count moved in three seconds, after a moment for a tick already on its way. */
    private fun countMovesInThreeSeconds(): Int {
        Thread.sleep(300)
        val before = ticks.get()
        Thread.sleep(3_000)
        return ticks.get() - before
    }

    @After fun unlockAndClose() {
        instrumentation.runOnMainSync {
            FutachaWebViews.setAppLocked(false)
            view?.onResume()
            view?.let(FutachaWebViews::destroy)
        }
    }

    @Test fun onPauseAloneLeavesTheScriptRunning() {
        startCountingPage()
        instrumentation.runOnMainSync { checkNotNull(view).onPause() }
        val moved = countMovesInThreeSeconds()
        assertTrue("the check sees a running script: $moved", moved > 0)
    }

    @Test fun thePageStopsUnderTheLockAndRunsAgainAfterIt() {
        startCountingPage()
        instrumentation.runOnMainSync { FutachaWebViews.setAppLocked(true) }
        assertEquals("the script stands still under the lock", 0, countMovesInThreeSeconds())
        instrumentation.runOnMainSync { FutachaWebViews.setAppLocked(false) }
        waitForTicks(5)
    }

    @Test fun aPageMadeUnderTheLockDoesNotRunUntilTheUnlock() {
        instrumentation.runOnMainSync { FutachaWebViews.setAppLocked(true) }
        instrumentation.runOnMainSync {
            val webView = checkNotNull(FutachaWebViews.createOrNull(instrumentation.targetContext)).also { view = it }
            webView.settings.javaScriptEnabled = true
            webView.addJavascriptInterface(Ticks(), "Ticks")
            webView.loadDataWithBaseURL(
                "https://futacha-lock.test/",
                "<html><body><script>setInterval(function () { Ticks.tick(); }, 40);</script></body></html>",
                "text/html", "UTF-8", null,
            )
        }
        Thread.sleep(3_000)
        assertEquals("nothing ran under the lock", 0, ticks.get())
        instrumentation.runOnMainSync { FutachaWebViews.setAppLocked(false) }
        waitForTicks(5)
    }

    /** A posting step (its own view and hold) ends under the lock: the page left stops, and runs again on unlock. */
    @Test fun aPostEndingUnderTheLockLeavesThePageStopped() {
        startCountingPage()
        val running = checkNotNull(FutachaWebViews.hold())
        var post: WebView? = null
        instrumentation.runOnMainSync {
            post = checkNotNull(FutachaWebViews.createOrNull(instrumentation.targetContext))
            FutachaWebViews.setAppLocked(true)
        }
        assertTrue("the hold keeps the page running", countMovesInThreeSeconds() > 0)
        instrumentation.runOnMainSync {
            post?.stopLoading()
            FutachaWebViews.destroy(checkNotNull(post))
            running.release()
        }
        assertEquals("the page stands still after the post", 0, countMovesInThreeSeconds())
        instrumentation.runOnMainSync { FutachaWebViews.setAppLocked(false) }
        waitForTicks(5)
    }
}
