package com.valoser.futacha.shared.ui.image

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.valoser.futacha.shared.util.CompatUnmeteredNetworkState
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An original under "Wi-Fi only" is downloaded only while the line is unmetered, also when the line changes while the
 * request is under way. The plan used to keep the answer of the moment it was made.
 */
@RunWith(RobolectricTestRunner::class)
class HighQualityThumbnailLineChangeTest {
    @get:Rule val compose = createComposeRule()

    private val line = CompatUnmeteredNetworkState(true)
    private val monitor = Class.forName("com.valoser.futacha.shared.util.CompatNetworkMonitor").getDeclaredField("registered")
        .apply { isAccessible = true }
    private var before: Any? = null

    /** Whether each request asked for could use the network, in order. */
    private val asked = CopyOnWriteArrayList<Boolean>()
    private var download = CompletableDeferred<Unit>()

    @BeforeTest fun theLineIsOurs() { before = monitor.get(null); monitor.set(null, line) }
    @AfterTest fun putTheLineBack() { monitor.set(null, before) }

    private fun loader(context: PlatformContext) = ImageLoader.Builder(context).components {
        add(Interceptor { chain ->
            val network = chain.request.networkCachePolicy == CachePolicy.ENABLED
            asked += network
            if (network) {
                download.await()
                SuccessResult(ColorImage(width = 600, height = 600), chain.request, DataSource.NETWORK)
            } else {
                ErrorResult(null, chain.request, IllegalStateException("not stored")) as ImageResult
            }
        })
    }.memoryCache(null).build()

    private fun show(network: OriginalNetwork) {
        val loader = loader(RuntimeEnvironment.getApplication())
        val plan = HighQualityThumbnailPlan("https://may.2chan.net/b/src/1.jpg", network, 600, 600, allowAnimation = false, downloadLimitBytes = null)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            rememberHighQualityThumbnailOverride(plan, thumbnailReady = true, loader)?.let { Image(it, null, Modifier.size(100.dp)) }
        } }
        settle()
    }

    /** The loader asks on threads of its own, so the answer is waited for; nothing more is asked after it. */
    private fun assertAsked(vararg expected: Boolean) {
        runCatching { compose.waitUntil(5_000) { asked.size >= expected.size } }.onFailure { println("asked only $asked") }
        compose.waitForIdle()
        assertEquals(expected.toList(), asked.toList())
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(HIGH_QUALITY_THUMBNAIL_SETTLE_MILLIS * 2)
        compose.waitForIdle()
    }

    @Test fun aDownloadUnderWayEndsWhenTheLineBecomesMetered() {
        show(OriginalNetwork.UNMETERED)
        assertAsked(true)
        line.onCapabilities(hasInternet = true, notMetered = false)
        settle()
        assertAsked(true, false)
        line.onCapabilities(hasInternet = true, notMetered = true)
        settle()
        assertAsked(true, false, true)
    }

    /** A thread row looks at the stored originals while its thumbnail is on the way, and may use the network once it is up. */
    @Test fun aSlowThumbnailDoesNotKeepTheOriginalFromBeingFetched() {
        val loader = loader(RuntimeEnvironment.getApplication())
        val plan = HighQualityThumbnailPlan("https://may.2chan.net/b/src/1.jpg", OriginalNetwork.UNMETERED, 600, 600, allowAnimation = false, downloadLimitBytes = null)
        val ready = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            rememberThreadHighQualityThumbnail(plan, ready.value, loader).painter?.let { Image(it, null, Modifier.size(100.dp)) }
        } }
        settle()
        assertAsked(false)
        ready.value = true
        settle()
        assertAsked(false, true)
    }

    @Test fun anOriginalAlreadyShownStays() {
        download.complete(Unit)
        show(OriginalNetwork.UNMETERED)
        line.onCapabilities(hasInternet = true, notMetered = false)
        settle()
        assertEquals(listOf(true), asked.toList())
    }

    @Test fun theLineDoesNotMatterForTheOtherTwo() {
        line.onCapabilities(hasInternet = true, notMetered = false)
        show(OriginalNetwork.ALWAYS)
        line.onCapabilities(hasInternet = true, notMetered = true)
        settle()
        assertTrue(asked.toList() == listOf(true), "$asked")
    }
}
