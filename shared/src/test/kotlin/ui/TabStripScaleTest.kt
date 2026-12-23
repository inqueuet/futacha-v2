package com.valoser.futacha.shared.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ui.ftutter.FtutterDesignSettings
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import com.valoser.futacha.shared.ui.ftutter.FtutterTabNumbers
import com.valoser.futacha.shared.ui.ftutter.FtutterTabStrip
import com.valoser.futacha.shared.ui.ftutter.FtutterTabView
import com.valoser.futacha.shared.ui.ftutter.parseFtutterTabSettings
import com.valoser.futacha.shared.ui.futaber.FUTABER_TAB_STRIP_HEIGHT_DP
import com.valoser.futacha.shared.ui.futaber.FutaberDisplaySettings
import com.valoser.futacha.shared.ui.futaber.FutaberSettingKeys
import com.valoser.futacha.shared.ui.futaber.FutaberTabStrip
import com.valoser.futacha.shared.ui.futaber.FutaberTabView
import com.valoser.futacha.shared.ui.futaber.futaberTabStripVisible
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_TAB_CELL_HEIGHT_DP
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_TAB_CELL_WIDTH_DP
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_TAB_SELECTOR_SCALE_KEY
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiTabSelector
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceDisplayValue
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceStoredValue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * タブの大きさ (a person's request: the tabs were small in portrait and landscape), the same steps in every mode. The
 * standard size draws each strip as before; every step draws the whole strip larger by its factor, measured on the
 * drawn strip, in every mode.
 */
@RunWith(RobolectricTestRunner::class)
class TabStripScaleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun storedAndShownValuesReadBackAndAnythingElseIsTheStandardSize() {
        assertEquals(listOf("標準", "125%", "150%", "175%", "200%"), TabStripScale.LABELS)
        for (scale in TabStripScale.ALL) {
            assertEquals(scale, TabStripScale.of(scale.stored))
            assertEquals(scale, TabStripScale.of(scale.label))
        }
        for (other in listOf(null, "", "abc", "0", "99", "110", "300", "-150", "150.0")) {
            assertEquals(TabStripScale.Standard, TabStripScale.of(other), "'$other'")
        }
    }

    /** Each mode stores the choice under its own key and reads it back; nothing stored is the standard size. */
    @Test fun everyModeKeepsItsChoice() {
        for (scale in TabStripScale.ALL) {
            // futacha and toshiaki: the shared design settings (the settings screen stores what it shows).
            val stored = toshiakiPreferenceStoredValue(TOSHIAKI_TAB_SELECTOR_SCALE_KEY, scale.label)
            // Every mode stores the same plain number (one form for the backups), not the shown label.
            assertEquals(scale.stored, stored)
            assertEquals(scale, TabStripScale.of(stored))
            assertEquals(scale.label, toshiakiPreferenceDisplayValue(TOSHIAKI_TAB_SELECTOR_SCALE_KEY, stored))
            assertEquals(scale, parseFtutterTabSettings(mapOf(FtutterKeys.TAB_SCALE to scale.stored)).tabScale)
            assertEquals(scale, FutaberDisplaySettings.from(mapOf(FutaberSettingKeys.TAB_SCALE to scale.stored)).tabScale)
        }
        assertEquals(TabStripScale.Standard, parseFtutterTabSettings(emptyMap()).tabScale)
        assertEquals(TabStripScale.Standard, FutaberDisplaySettings.from(emptyMap()).tabScale)
    }

    @Test fun futaberSharesTheWidthAmongFewerTabsAsTheyGrow() {
        assertEquals(listOf(3, 2, 2, 2, 2), TabStripScale.ALL.map(::futaberTabStripVisible))
    }

    /** The part grows the screen's density by the factor and keeps or leaves out the system font size as each strip did. */
    @Test fun theCellGrowsTheDensityAndKeepsTheSystemFontSizeOnlyWhereItWasKept() {
        val seen = mutableListOf<androidx.compose.ui.unit.Density>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(2f, fontScale = 1.5f)
            ) {
                for (step in TabStripScale.ALL) for (systemFontScale in listOf(false, true)) {
                    ScaledTabCell(step, systemFontScale) { seen += androidx.compose.ui.platform.LocalDensity.current }
                }
            }
        }}
        compose.waitForIdle()
        val expected = TabStripScale.ALL.flatMap { step -> listOf(2f * step.factor to 1f, 2f * step.factor to 1.5f) }
        assertEquals(expected, seen.take(expected.size).map { it.density to it.fontScale })
    }

    private val scale = mutableStateOf(TabStripScale.Standard)
    private val loader by lazy { ScreenFixtures.imageLoader() }

    @androidx.compose.runtime.Composable
    private fun withImages(content: @androidx.compose.runtime.Composable () -> Unit) =
        androidx.compose.runtime.CompositionLocalProvider(LocalFutachaImageLoader provides loader,
            LocalFutachaCatalogImageLoader provides loader, content = content)

    // In the screen's px, turned into the screen's dp: getBoundsInRoot would use the node's own (scaled) density.
    private fun bounds(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot
    private fun height(tag: String): Dp = with(compose.density) { bounds(tag).height.toDp() }
    private fun width(tag: String): Dp = with(compose.density) { bounds(tag).width.toDp() }
    private fun assertClose(expected: Dp, actual: Dp, what: String) =
        assertTrue(abs(expected.value - actual.value) <= 1f, "$what: expected $expected, drawn $actual")

    /** The futacha and toshiaki selector: its strip and each tab grow from 60x40dp by the factor. */
    @Test fun theFutachaAndToshiakiSelectorGrowsByEveryStep() {
        val tab = ClassicTab("k", "https://may.2chan.net/b/res/1.htm", "https://may.2chan.net/b/res/1.htm", "may/b", "img", "1", "題名",
            insertedAtEpochMillis = 0L, contentUpdatedAtEpochMillis = 0L)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { withImages { ToshiakiTabSelector(listOf(tab), "k", true, {}, {}, scale = scale.value, privacyAlpha = 1f) } }}
        // The picture inside the cell (its title band) grows with it, not only the cell's frame.
        val standardBand = height("compat-tab-title-scrim-k")
        for (step in TabStripScale.ALL) {
            scale.value = step
            compose.waitForIdle()
            assertClose(standardBand * step.factor, height("compat-tab-title-scrim-k"), "${step.label} title band")
            assertClose(step.dp(TOSHIAKI_TAB_CELL_HEIGHT_DP), height("compat-tab-selector"), "${step.label} strip height")
            assertClose(step.dp(TOSHIAKI_TAB_CELL_WIDTH_DP), width("compat-selector-tab-k"), "${step.label} tab width")
        }
    }

    /** ftutter's strip: the set height and width, then the factor on top. */
    @Test fun theFtutterStripGrowsByEveryStepOnTopOfItsHeightAndWidth() {
        val entry = ThreadHistoryEntry("1", "b", "題名", "", "img", "https://may.2chan.net/b/", 0L, 10)
        val view = FtutterTabView("https://may.2chan.net/b/res/1.htm", entry, FtutterTabNumbers(9, 2), protected = false, isTab = true)
        val heightAndWidth = mutableStateOf(40 to 60)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val base = parseFtutterTabSettings(mapOf(FtutterKeys.TAB_HEIGHT to "${heightAndWidth.value.first}",
                FtutterKeys.TAB_WIDTH to "${heightAndWidth.value.second}"))
            withImages { FtutterTabStrip(listOf(view), view.url, base.copy(tabScale = scale.value), FtutterDesignSettings(), {}, {}) }
        }}
        for ((h, w) in listOf(40 to 60, 100 to 150)) for (step in TabStripScale.ALL) {
            heightAndWidth.value = h to w
            scale.value = step
            compose.waitForIdle()
            assertClose(step.dp(h.toFloat()), height("ftutter-tab-strip"), "${h}x$w ${step.label} strip height")
            // The tab's tag sits inside its 1dp padding each side.
            assertClose(step.dp(w - 2f), width("ftutter-tab-selected"), "${h}x$w ${step.label} tab width")
        }
    }

    /** futaber's strip: at least 44dp tall times the factor, and fewer tabs share the width. */
    @Test fun theFutaberStripGrowsByEveryStep() {
        val tabs = List(4) { FutaberTabView(FutaberTabKey("b", "$it"), "題名$it", "", 10) }
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { withImages { FutaberTabStrip(tabs, tabs[0].key, {}, scale = scale.value) } }}
        val stripWidth = width("futaber-tab-strip")
        for (step in TabStripScale.ALL) {
            scale.value = step
            compose.waitForIdle()
            val tabHeight = height("futaber-tab")
            assertTrue(tabHeight.value >= step.dp(FUTABER_TAB_STRIP_HEIGHT_DP.toFloat()).value - 1f, "${step.label}: $tabHeight")
            assertClose(stripWidth / futaberTabStripVisible(step), width("futaber-tab"), "${step.label} tab width")
        }
        assertEquals(44.dp, FUTABER_TAB_STRIP_HEIGHT_DP.dp)
    }
}
