@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.pinch
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ColorImage
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import com.valoser.futacha.shared.ui.board.thread.ThreadMediaPreviewDialog
import com.valoser.futacha.shared.ui.board.thread.ThreadMediaPreviewDialogState
import com.valoser.futacha.shared.ui.board.thread.MediaPreviewEntry
import com.valoser.futacha.shared.ui.board.MediaType
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FutachaImagePreviewGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var loader: ImageLoader? = null

    @After fun close() { loader?.shutdown() }

    private fun open(url: String = "https://image.invalid/green.png", fake: Boolean = true) {
        val imageLoader = ImageLoader.Builder(rule.activity).components {
            if (fake) add(Interceptor { chain -> SuccessResult(ColorImage(Color.GREEN, 256, 256), chain.request) })
        }.build().also { loader = it }
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides imageLoader) {
                MaterialTheme {
                    val entry = MediaPreviewEntry(url, MediaType.Image, "123", "ズーム検証")
                    ThreadMediaPreviewDialog(
                        state = ThreadMediaPreviewDialogState(entry, 0, 1, isSaveEnabled = false, isSaveInProgress = false),
                        entries = listOf(entry),
                        onDismiss = {}, onNavigateNext = {}, onNavigatePrevious = {}, onSave = null
                    )
                }
            }
        }
        rule.waitUntil(10_000) { centerIsGreen() }
    }

    private fun centerIsGreen(): Boolean {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        return try {
            val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
            Color.green(pixel) > 200 && Color.red(pixel) < 50 && Color.blue(pixel) < 50
        } finally { bitmap.recycle() }
    }

    private fun zoom(start: Float, end: Float) {
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput {
            pinch(
                start0 = center - Offset(width * start, 0f),
                end0 = center - Offset(width * end, 0f),
                start1 = center + Offset(width * start, 0f),
                end1 = center + Offset(width * end, 0f),
                durationMillis = 300
            )
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        assertTrue("Bitmap must remain visible after all fingers leave the viewer", centerIsGreen())
    }

    @Test fun releaseAfterSmallPinchKeepsBitmapVisible() {
        open()
        zoom(0.10f, 0.13f) // A small zoom: still the screen-size frame, before full-quality tiles are drawn.
    }

    @Test fun zoomInPanAndZoomOutKeepBitmapVisibleAcrossOriginalReplacement() {
        open()
        zoom(0.10f, 0.20f)
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput {
            down(center)
            moveTo(center + Offset(40f, 20f), 100)
            up()
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        assertTrue("Bitmap must remain visible after pan release", centerIsGreen())
        zoom(0.20f, 0.15f)
    }

    private fun pixelIsGreen(xFraction: Float, yFraction: Float): Boolean {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        return try {
            val pixel = bitmap.getPixel((bitmap.width * xFraction).toInt(), (bitmap.height * yFraction).toInt())
            Color.green(pixel) > 200 && Color.red(pixel) < 50 && Color.blue(pixel) < 50
        } finally { bitmap.recycle() }
    }

    /** Owner 2026-12-09 (standard components): a double tap zooms in (the square picture then fills the height) and out. */
    @Test fun doubleTapZoomsInAndBackOut() {
        open()
        assertTrue("Fitted, the square picture leaves black above it", !pixelIsGreen(0.5f, 0.12f))
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput { doubleClick(center) }
        rule.waitUntil(5_000) { pixelIsGreen(0.5f, 0.12f) }
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput { doubleClick(center) }
        rule.waitUntil(5_000) { !pixelIsGreen(0.5f, 0.12f) }
        assertTrue(centerIsGreen())
    }

    /**
     * Owner 2026-12-09 (Telephoto): a large photo (4000 x 6000) zooms in with a pinch, back out with a pinch, and in and
     * out with double taps, without the page getting stuck zoomed. The photo is drawn from sub-sampled tiles.
     */
    @Test fun aLargePhotoZoomsInAndBackOut() {
        val file = java.io.File(rule.activity.cacheDir, "viewer-large-green.jpg")
        if (!file.exists()) {
            val bitmap = android.graphics.Bitmap.createBitmap(4000, 6000, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.GREEN)
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
        }
        open(url = file.toURI().toString(), fake = false)
        assertTrue("Fitted, the tall photo leaves black above it", !pixelIsGreen(0.5f, 0.08f))
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput {
            pinch(center - Offset(width * 0.05f, 0f), center - Offset(width * 0.40f, 0f),
                center + Offset(width * 0.05f, 0f), center + Offset(width * 0.40f, 0f), durationMillis = 400)
        }
        rule.waitUntil(5_000) { pixelIsGreen(0.5f, 0.08f) }
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput {
            pinch(center - Offset(width * 0.45f, 0f), center - Offset(width * 0.02f, 0f),
                center + Offset(width * 0.45f, 0f), center + Offset(width * 0.02f, 0f), durationMillis = 400)
        }
        rule.waitUntil(5_000) { !pixelIsGreen(0.5f, 0.08f) }
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput { doubleClick(center) }
        rule.waitUntil(5_000) { pixelIsGreen(0.5f, 0.08f) }
        rule.onNodeWithContentDescription("プレビュー画像").performTouchInput { doubleClick(center) }
        rule.waitUntil(5_000) { !pixelIsGreen(0.5f, 0.08f) }
        assertTrue(centerIsGreen())
    }
}
