package com.valoser.futacha.shared.ui.toshiaki

import android.app.Application
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.LocalMediaFeatureSettings
import kotlinx.coroutines.awaitCancellation
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * The viewer's picture page as another picture takes its place, with the prompt button shown: the pager uses a page again
 * for the next picture. A loaded picture's page used again for one still loading was the crash of a person's phone.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ViewerImagePageChangeTest(private val from: String, private val fromCurrent: Boolean, private val pageUsedAgain: Boolean) {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private data class Page(val id: Int, val load: String, val current: Boolean)

    @Test fun anotherPictureTakesThePagesPlace() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val loader = ImageLoader.Builder(app).memoryCache(null).diskCache(null).components {
            add(Interceptor { chain ->
                val address = chain.request.data.toString()
                when {
                    "loaded" in address -> SuccessResult(ColorImage(Color.BLUE, 64, 64), chain.request)
                    "failed" in address -> ErrorResult(null, chain.request, IllegalStateException("refused"))
                    else -> awaitCancellation()
                }
            })
        }.build()
        var pair by mutableStateOf(0)
        var shown by mutableStateOf<Page?>(null)
        rule.setContent {
            WithTestLastingWork {
                CompositionLocalProvider(
                    LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader,
                    LocalMediaFeatureSettings provides MediaFeatureSettings(promptDisplayEnabled = true)
                ) {
                    MaterialTheme {
                        key(pair) {
                            SubcomposeLayout(remember { SubcomposeLayoutState(SubcomposeSlotReusePolicy(1)) }) { constraints ->
                                val page = shown
                                val placed = if (page == null) emptyList() else subcompose(if (pageUsedAgain) page.id else 0) {
                                    ToshiakiViewerImagePage(
                                        post = null, mediaUrl = "https://may.2chan.net/b/src/${page.id}${page.load}.jpg", reloadSuffix = "",
                                        isCurrentPage = page.current, resetKey = page.id, privacyEnabled = false, privacyAlpha = 0f,
                                        onZoomedChanged = {}, onDimensionsKnown = { _, _ -> }, onClick = {}, onLongClick = {}
                                    )
                                }.map { it.measure(constraints) }
                                layout(constraints.maxWidth, constraints.maxHeight) { placed.forEach { it.place(0, 0) } }
                            }
                        }
                    }
                }
            }
        }
        var id = 0
        for (to in LOADS) for (toCurrent in listOf(true, false)) {
            shown = null
            pair++
            rule.waitForIdle()
            for (next in listOf(Page(++id, from, fromCurrent), Page(++id, to, toCurrent), Page(++id, from, fromCurrent))) {
                if (pageUsedAgain) { shown = null; rule.waitForIdle() }
                shown = next
                rule.waitForIdle()
                rule.onAllNodesWithTag("viewer-prompt-panel", useUnmergedTree = true).assertCountEquals(if (next.current) 1 else 0)
            }
        }
    }

    companion object {
        private val LOADS = listOf("loaded", "waiting", "failed")

        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, current: {1}, page used again: {2}")
        fun all() = LOADS.flatMap { load -> listOf(true, false).flatMap { c -> listOf(true, false).map { arrayOf<Any>(load, c, it) } } }
    }
}
