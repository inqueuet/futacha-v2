@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.valoser.futacha

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.media.analysis.DetectionSettings
import com.valoser.futacha.shared.media.edit.EditRegion
import com.valoser.futacha.shared.media.video.model.MosaicMaskTool
import com.valoser.futacha.shared.model.defaultThreadMenuEntries
import com.valoser.futacha.shared.ui.board.catalog.CatalogSettingsSheet
import com.valoser.futacha.shared.ui.board.thread.ThreadSettingsSheet
import com.valoser.futacha.shared.ui.media.DetectionOptionsDialog
import com.valoser.futacha.shared.ui.media.ImageContourControls
import com.valoser.futacha.shared.ui.theme.FutachaTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

/**
 * 12-9: captures futacha components whose deprecated Compose calls were replaced (the sheets' state, the sliders), so
 * the same test run on the commit before and after a replacement gives two images per component on the same emulator
 * image. tools/compare_compat_golden.py compares them; the pairs and the tolerance are in docs/v2-phase12-result.md.
 * The images go to the app's external files under deprecation-parity/<parityLabel> (instrumentation argument).
 */
class DeprecationReplacementCaptureInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val label: String
        get() = InstrumentationRegistry.getArguments().getString("parityLabel") ?: "run"

    @Test fun catalogSettingsSheet() {
        rule.setContent { FutachaTheme { CatalogSettingsSheet(onDismiss = {}, onAction = {}) } }
        save("catalog-settings-sheet", windowWith("設定メニュー"))
    }

    @Test fun threadSettingsSheet() {
        rule.setContent { FutachaTheme { ThreadSettingsSheet(onDismiss = {}, menuEntries = defaultThreadMenuEntries(), onAction = {}) } }
        save("thread-settings-sheet", windowWith("設定メニュー"))
    }

    @Test fun detectionOptionsDialogSliders() {
        rule.setContent { FutachaTheme { DetectionOptionsDialog(DetectionSettings(), {}, {}, {}, {}) } }
        save("detection-options-dialog", windowWith("モデルの導入・確認"))
    }

    @Test fun imageContourBrushSlider() {
        rule.setContent {
            FutachaTheme {
                Surface(Modifier.safeDrawingPadding().width(360.dp).testTag("contour")) {
                    Column {
                        ImageContourControls(EditRegion(id = 1), enabled = true, modelsAvailable = false, tool = MosaicMaskTool.ADD,
                            brush = .08f, onTool = {}, onBrush = {}, onExtract = {}, onReset = {}, onMargin = {}, onMarginFinished = {})
                    }
                }
            }
        }
        rule.waitForIdle()
        save("image-contour-controls", rule.onNodeWithTag("contour"))
    }

    private fun windowWith(text: String): ImageBitmap = rule.settledContentImage(text)

    private fun save(name: String, node: SemanticsNodeInteraction) = save(name, node.captureToImage())

    private fun save(name: String, image: ImageBitmap) {
        val folder = File(rule.activity.getExternalFilesDir("deprecation-parity"), label).apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

/**
 * The image of the scrolling content that shows [text] in a sheet or a dialog, once it is drawn and still: a window's
 * own frames are not on the test clock, and the root of a sheet's or a dialog's window captured empty.
 */
internal fun ComposeTestRule.settledContentImage(
    text: String,
    matcher: SemanticsMatcher = hasScrollAction() and hasAnyDescendant(hasText(text)),
): ImageBitmap {
    waitUntil(10_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    val content = onNode(matcher)
    var previous: PixelMap? = null
    var image: ImageBitmap? = null
    waitUntil(10_000) {
        val current = content.captureToImage()
        val pixels = current.toPixelMap()
        val settled = previous?.let { it.sameAs(pixels) } == true && pixels.colourCount() > 8
        previous = pixels
        image = current
        settled
    }
    return checkNotNull(image)
}

private fun PixelMap.sameAs(other: PixelMap): Boolean {
    if (width != other.width || height != other.height) return false
    for (x in 0 until width) for (y in 0 until height) if (this[x, y] != other[x, y]) return false
    return true
}

private fun PixelMap.colourCount(): Int {
    val colours = HashSet<Int>()
    for (x in 0 until width step 4) for (y in 0 until height step 4) colours += this[x, y].toArgb()
    return colours.size
}
