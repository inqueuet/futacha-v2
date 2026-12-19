@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "DEPRECATION")
@file:OptIn(ExperimentalMaterial3Api::class)

package com.valoser.futacha

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Redo
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.ValueSlider
import com.valoser.futacha.shared.ui.theme.FutachaTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 12-9: each deprecated Compose call the futacha mode and the shared components replaced is drawn and driven next to
 * its replacement in the same run: same pixels, same values from the same gestures, same settled sheet.
 */
class DeprecationReplacementParityInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun autoMirroredIconsDrawTheSameLeftToRight() {
        // The AutoMirrored vectors are drawn through a mirroring group: edge pixels may move by a level or two of
        // anti-aliasing. tools/compare_compat_golden.py's default tolerance (8 per channel) is the bar.
        val pairs = listOf(Icons.Rounded.Sort to Icons.AutoMirrored.Rounded.Sort,
            Icons.Rounded.HelpOutline to Icons.AutoMirrored.Rounded.HelpOutline,
            // The icons toshiaki and futaber moved to (left to right they look as before).
            Icons.Filled.ArrowBack to Icons.AutoMirrored.Filled.ArrowBack,
            Icons.Filled.Help to Icons.AutoMirrored.Filled.Help,
            Icons.Filled.HelpOutline to Icons.AutoMirrored.Filled.HelpOutline,
            Icons.Filled.Undo to Icons.AutoMirrored.Filled.Undo,
            Icons.Filled.Redo to Icons.AutoMirrored.Filled.Redo,
            Icons.Filled.Send to Icons.AutoMirrored.Filled.Send,
            Icons.Filled.KeyboardArrowLeft to Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            Icons.Filled.KeyboardArrowRight to Icons.AutoMirrored.Filled.KeyboardArrowRight,
            Icons.Outlined.ManageSearch to Icons.AutoMirrored.Outlined.ManageSearch)
        rule.setContent {
            FutachaTheme {
                Surface {
                    Column(Modifier.safeDrawingPadding()) { // edge to edge: keep clear of the status bar
                        pairs.forEachIndexed { index, (old, new) ->
                            Row {
                                IconBox(old, "old-$index")
                                IconBox(new, "new-$index")
                            }
                        }
                    }
                }
            }
        }
        pairs.indices.forEach { index ->
            assertSamePixels("icon $index", capture("old-$index"), capture("new-$index"), channelTolerance = 8)
        }
    }

    /** Right to left, the mirrored back arrow is the left-to-right one turned over (it points the way back there). */
    @Test fun theMirroredBackArrowTurnsInARightToLeftLayout() {
        rule.setContent {
            FutachaTheme {
                Surface {
                    Column(Modifier.safeDrawingPadding()) {
                        IconBox(Icons.AutoMirrored.Filled.ArrowBack, "ltr")
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            IconBox(Icons.AutoMirrored.Filled.ArrowBack, "rtl")
                        }
                    }
                }
            }
        }
        val ltr = capture("ltr")
        val rtl = capture("rtl")
        val turned = Bitmap.createBitmap(ltr.width, ltr.height, Bitmap.Config.ARGB_8888)
        for (x in 0 until ltr.width) for (y in 0 until ltr.height) turned.setPixel(ltr.width - 1 - x, y, ltr[x, y].toArgb())
        assertSamePixels("rtl back arrow", turned.asImageBitmap().toPixelMap(), rtl, channelTolerance = 8)
        // And it is not symmetric, so the check above means something.
        var differing = 0
        for (x in 0 until ltr.width) for (y in 0 until ltr.height) if (ltr[x, y].toArgb() != rtl[x, y].toArgb()) differing++
        assertTrue("the arrow differs once turned ($differing)", differing > 20)
    }

    @Test fun valueSliderDrawsAndMovesLikeTheDeprecatedSlider() {
        val cases = listOf(0f..1f to 0, 0f..10f to 4, .05f.. .5f to 0)
        var case by mutableIntStateOf(0)
        val oldValues = mutableStateListOf<Float>()
        val newValues = mutableStateListOf<Float>()
        var oldValue by mutableFloatStateOf(0f)
        var newValue by mutableFloatStateOf(0f)
        var oldFinished = 0
        var newFinished = 0
        rule.setContent {
            val (range, steps) = cases[case]
            FutachaTheme {
                Surface {
                    key(case) {
                        Column(Modifier.safeDrawingPadding().width(320.dp)) {
                            Slider(oldValue, { oldValues += it; oldValue = it }, Modifier.fillMaxWidth().testTag("old"),
                                valueRange = range, steps = steps, onValueChangeFinished = { oldFinished++ })
                            ValueSlider(newValue, { newValues += it; newValue = it }, Modifier.fillMaxWidth().testTag("new"),
                                valueRange = range, steps = steps, onValueChangeFinished = { newFinished++ })
                        }
                    }
                }
            }
        }
        cases.forEachIndexed { index, (range, steps) ->
            rule.runOnIdle {
                oldValues.clear(); newValues.clear(); oldFinished = 0; newFinished = 0
                oldValue = range.start; newValue = range.start; case = index
            }
            rule.waitForIdle()
            assertSamePixels("initial $range/$steps", capture("old"), capture("new"))
            listOf("old", "new").forEach { tag ->
                rule.onNodeWithTag(tag).performTouchInput { click(Offset(width * .3f, centerY)) }
                rule.onNodeWithTag(tag).performTouchInput { swipeRight(startX = width * .3f, endX = width * .8f) }
                rule.onNodeWithTag(tag).performTouchInput { swipeLeft(startX = width * .8f, endX = width * .55f) }
            }
            rule.waitForIdle()
            assertTrue("no value came from the gestures", oldValues.isNotEmpty())
            assertEquals("values $range/$steps", oldValues.toList(), newValues.toList())
            assertEquals("finished $range/$steps", oldFinished, newFinished)
            assertSamePixels("after gestures $range/$steps", capture("old"), capture("new"))
            // A value set from outside (a reset, an undo, the video's time) moves both thumbs.
            rule.runOnIdle { oldValue = range.endInclusive; newValue = range.endInclusive }
            rule.waitForIdle()
            assertSamePixels("external value $range/$steps", capture("old"), capture("new"))
        }
    }

    @Test fun bottomSheetStateSettlesLikeTheDeprecatedOneWhenPartialExpansionIsSkipped() {
        // (tall, deprecated) in turn; null shows nothing between two sheets.
        var case by mutableStateOf<Pair<Boolean, Boolean>?>(null)
        var dismissed = 0
        var state: SheetState? = null
        rule.setContent {
            FutachaTheme {
                case?.let { (tall, deprecated) ->
                    key(tall, deprecated) {
                        val sheetState = if (deprecated) rememberModalBottomSheetState(skipPartiallyExpanded = true)
                            else rememberBottomSheetState(initialValue = SheetValue.Hidden,
                                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
                        state = sheetState
                        ModalBottomSheet(onDismissRequest = { dismissed++ }, sheetState = sheetState) {
                            Column(Modifier.fillMaxWidth().testTag("sheet-content")) {
                                Text("シートの比べ")
                                Box(Modifier.fillMaxWidth().height(if (tall) 900.dp else 160.dp))
                            }
                        }
                    }
                }
            }
        }
        for (tall in listOf(false, true)) {
            val images = mutableListOf<PixelMap>()
            val settled = mutableListOf<List<Any>>()
            for (deprecated in listOf(true, false)) {
                rule.runOnIdle { dismissed = 0; state = null; case = tall to deprecated }
                rule.waitForIdle()
                val window = rule.onNode(isRoot() and hasAnyDescendant(hasText("シートの比べ")))
                images += rule.settledContentImage("シートの比べ", hasTestTag("sheet-content")).toPixelMap()
                val sheet = checkNotNull(state)
                settled += listOf(sheet.currentValue, sheet.targetValue, sheet.hasPartiallyExpandedState, sheet.isVisible)
                window.performTouchInput { swipeDown(startY = height * .6f, endY = height.toFloat()) }
                rule.waitForIdle()
                settled += listOf(dismissed, sheet.currentValue)
                rule.runOnIdle { case = null }
                rule.waitForIdle()
            }
            assertEquals("settled tall=$tall", settled.take(2), settled.drop(2))
            assertSamePixels("sheet tall=$tall", images[0], images[1])
        }
    }

    @Composable private fun IconBox(icon: ImageVector, tag: String) {
        Box(Modifier.testTag(tag)) { Icon(icon, contentDescription = null) }
    }

    private fun capture(tag: String): PixelMap = rule.onNodeWithTag(tag).captureToImage().toPixelMap()

    private fun assertSamePixels(what: String, expected: PixelMap, actual: PixelMap, channelTolerance: Int = 0) {
        assertEquals("$what: size", expected.width to expected.height, actual.width to actual.height)
        var differing = 0
        // Phase 14 stage 1 (design 3-11): where the pixels differ and what they are goes into the failure message.
        // The 12-shard run of 2026-12-09 failed here once with 141 pixels on the first frame and left nothing to look
        // at: the two pictures below are in the app's files, which the sweep clears before anyone can pull them.
        var left = Int.MAX_VALUE; var top = Int.MAX_VALUE; var right = -1; var bottom = -1
        val samples = mutableListOf<String>()
        for (x in 0 until expected.width) for (y in 0 until expected.height) {
            val a = expected[x, y].toArgb()
            val b = actual[x, y].toArgb()
            if ((0..24 step 8).any { shift -> kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255)) > channelTolerance }) {
                differing++
                left = minOf(left, x); top = minOf(top, y); right = maxOf(right, x); bottom = maxOf(bottom, y)
                if (samples.size < 6) samples += "($x,$y) old=%08x new=%08x".format(a, b)
            }
        }
        val where = if (differing == 0) "" else
            " in x $left..$right, y $top..$bottom of ${expected.width}x${expected.height}; first: ${samples.joinToString()}"
        if (differing != 0) {
            // Both images, for a look at what differs.
            val folder = File(rule.activity.getExternalFilesDir("deprecation-parity"), "failures").apply { mkdirs() }
            val name = what.replace(Regex("[^A-Za-z0-9]+"), "-")
            listOf("old" to expected, "new" to actual).forEach { (side, map) ->
                val bitmap = Bitmap.createBitmap(map.width, map.height, Bitmap.Config.ARGB_8888)
                for (x in 0 until map.width) for (y in 0 until map.height) bitmap.setPixel(x, y, map[x, y].toArgb())
                File(folder, "$name-$side.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        assertEquals("$what: differing pixels$where", 0, differing)
    }
}
