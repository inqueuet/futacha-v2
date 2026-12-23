package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The colour picker of ふたったー風 across the screen being made again, and what a screen reader hears of each colour.
 * Before, the chosen colour, the tab and the open picker went back to the start when the screen was made again, the
 * theme colours were read as position numbers only (17 missing), and the main colours had no name at all.
 */
@RunWith(RobolectricTestRunner::class)
class FtutterColorPickerStateAndReadingTest {
    @get:Rule val compose = createComposeRule()

    private fun descriptions(prefix: String): List<Pair<String, Boolean>> =
        compose.onAllNodes(SemanticsMatcher("description starts with $prefix") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(prefix) } == true
        }).fetchSemanticsNodes().map { node ->
            node.config[SemanticsProperties.ContentDescription].single() to (node.config.getOrNull(SemanticsProperties.Selected) == true)
        }

    /** The picker open on the theme tab with a colour picked, made again before OK: all of it is still there. */
    @Test fun theOpenPickerItsTabAndItsColourSurviveTheScreenBeingMadeAgain() {
        var saved: String? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF123456))) {
                FtutterColorSetting("文字", "text", Color(0xFF808080)) { _, value -> saved = value }
            }
        }}
        compose.onNodeWithTag("ftutter-color-text").performClick()
        compose.onNodeWithTag("ftutter-color-tab-theme").performClick()
        compose.onNodeWithTag("ftutter-theme-color-0").performClick()
        compose.waitForIdle()

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        // Still open, still on the theme tab (its swatches are there), the primary colour still picked.
        compose.onNodeWithTag("ftutter-color-picker").assertExists()
        compose.onNodeWithTag("ftutter-theme-color-0").assertExists()
        assertEquals(listOf(true), descriptions("テーマカラー 主色 ").map { it.second })
        compose.onNodeWithTag("ftutter-color-ok").performClick()
        compose.waitForIdle()
        assertEquals((0xFF123456L).toString(), saved)
    }

    @Test fun theOpenMainColourChoiceSurvivesTheScreenBeingMadeAgain() {
        var saved: String? = null
        val restoration = StateRestorationTester(compose)
        val first = FTUTTER_SEED_COLORS.toList()[0]
        val other = FTUTTER_SEED_COLORS.toList()[5]
        restoration.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { FtutterMainColorSetting(first) { _, value -> saved = value } } }}
        compose.onNodeWithTag("ftutter-setting-main-color").performClick()
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("ftutter-main-color-${other.toString(16)}").performClick()
        compose.waitForIdle()
        assertEquals(other.toString(), saved)
    }

    /** Each theme colour says its role and value, two roles of one colour are told apart, and the picked one is selected. */
    @Test fun everyThemeColourIsReadByItsRoleAndValue() {
        val same = Color(0xFF4CAF50)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme(colorScheme = lightColorScheme(primary = same, secondary = same)) {
                FtutterColorPickerDialog("文字色", same, onReset = {}, onOk = {}, onDismiss = {})
            }
        }}
        compose.onNodeWithTag("ftutter-color-tab-theme").performClick()
        compose.waitForIdle()
        val read = descriptions("テーマカラー ")
        assertEquals(19, read.size)
        assertEquals(19, read.map { it.first }.toSet().size, "every swatch is read differently: $read")
        assertTrue(read.all { Regex("""^テーマカラー \S+ #[0-9A-F]{6,8}$""").matches(it.first) }, "$read")
        assertTrue("テーマカラー 主色 #4CAF50" to true in read, "$read")
        assertTrue("テーマカラー 副色 #4CAF50" to true in read, "$read")
        assertTrue(read.filter { it.second }.all { it.first.endsWith("#4CAF50") })
    }

    @Test fun everyMainColourIsReadByItsValueAndThePickedOneIsSelected() {
        val current = FTUTTER_SEED_COLORS.toList()[3]
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { FtutterMainColorCircles(current, size = 40) {} } }}
        val read = descriptions("メインカラー ")
        assertEquals(FTUTTER_SEED_COLORS.toList().size, read.size)
        assertEquals(read.size, read.map { it.first }.toSet().size)
        assertEquals(listOf("メインカラー ${ftutterColorText(current)}"), read.filter { it.second }.map { it.first })
    }

    @Test fun aColourIsWrittenWithItsAlphaOnlyWhenItIsNotOpaque() {
        assertEquals("#4CAF50", ftutterColorText(0xFF4CAF50L))
        assertEquals("#80000000", ftutterColorText(0x80000000L))
        assertEquals("#00000F", ftutterColorText(0xFF00000FL))
        assertEquals("#000000", ftutterColorText(Color.Black.toArgb().toLong() and 0xFFFFFFFFL))
    }
}
