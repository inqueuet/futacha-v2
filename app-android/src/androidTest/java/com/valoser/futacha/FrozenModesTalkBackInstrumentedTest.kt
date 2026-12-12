@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiArchiveSearchDialog
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiLoadingIndicator
import com.valoser.futacha.shared.ui.ftutter.FtutterBrightness
import com.valoser.futacha.shared.ui.ftutter.FtutterCheckSetting
import com.valoser.futacha.shared.ui.ftutter.FtutterTheme
import com.valoser.futacha.shared.ui.futaber.FutaberTableScreen
import com.valoser.futacha.shared.ui.futaber.FutaberTheme
import com.valoser.futacha.shared.ui.futaber.FutaberThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Owner 2026-12-09: TalkBack semantics in the frozen modes (no look or touch change). What TalkBack reaches is read from
 * the real accessibility tree (UiAutomation), not only from the Compose semantics.
 */
class FrozenModesTalkBackInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** One place TalkBack's focus stops on: what it reads there and the check state it announces. */
    private data class A11yNode(val label: String, val checkable: Boolean, val checked: Boolean)

    /**
     * The stops an accessibility service reaches in the active window. A focusable node (Compose's merged node) reads its
     * own label and those of the plain nodes under it; a node hidden from accessibility is reported invisible and not
     * important, and is skipped, as TalkBack skips it.
     */
    private fun accessibilityNodes(): List<A11yNode> {
        rule.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val out = mutableListOf<A11yNode>()
        fun AccessibilityNodeInfo.reached() = isVisibleToUser && isImportantForAccessibility
        fun AccessibilityNodeInfo.isStop() = reached() && (isScreenReaderFocusable || isFocusable || isClickable || isCheckable)
        fun AccessibilityNodeInfo.ownLabel() = listOfNotNull(text, contentDescription).joinToString(" ")
        fun labelsUnder(info: AccessibilityNodeInfo): List<String> = (0 until info.childCount).mapNotNull { info.getChild(it) }
            .filter { !it.isStop() }.flatMap { child -> listOfNotNull(child.ownLabel().takeIf { child.reached() && it.isNotEmpty() }) + labelsUnder(child) }
        fun walk(info: AccessibilityNodeInfo?, insideStop: Boolean) {
            info ?: return
            val stop = info.isStop()
            if (stop) {
                out += A11yNode((listOf(info.ownLabel()) + labelsUnder(info)).filter { it.isNotEmpty() }.joinToString(" "), info.isCheckable, info.isChecked)
            } else if (!insideStop && info.reached() && info.ownLabel().isNotEmpty()) {
                out += A11yNode(info.ownLabel(), false, false)
            }
            for (i in 0 until info.childCount) walk(info.getChild(i), insideStop || stop)
        }
        var tries = 0
        while (true) {
            out.clear()
            walk(automation.rootInActiveWindow, false)
            if (out.any { it.label.isNotEmpty() } || ++tries >= 20) return out
            Thread.sleep(250)
        }
    }

    @Test fun aFutaberTablePageHidesTheScreenUnderIt() {
        rule.setContent {
            FutaberTheme(FutaberThemeMode.Light) {
                Box(Modifier.fillMaxSize()) {
                    Text("下の画面")
                    FutaberTableScreen(title = "書き込み設定", onDone = {}) { Text("表の中身") }
                }
            }
        }
        val labels = accessibilityNodes().map { it.label }
        assertTrue(labels.toString(), labels.any { "表の中身" in it })
        assertFalse(labels.toString(), labels.any { "下の画面" in it })
        assertEquals("書き込み設定", rule.onNodeWithText("表の中身").fetchSemanticsNode().let { node ->
            generateSequence(node) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) }
        })
    }

    @Test fun anFtutterCheckRowIsOneCheckBoxWithItsLabelAndState() {
        val prefs = mutableStateMapOf("k" to "true")
        rule.setContent {
            MaterialTheme { FtutterTheme(null, FtutterBrightness.LIGHT) {
                FtutterCheckSetting("テストの設定", "k", false, prefs, { key, value -> prefs[key] = value })
            } }
        }
        val row = rule.onNodeWithTag("ftutter-setting-k").fetchSemanticsNode().config
        assertEquals(Role.Checkbox, row.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, row.getOrNull(SemanticsProperties.ToggleableState))
        val node = accessibilityNodes().filter { "テストの設定" in it.label }
        assertEquals(node.toString(), 1, node.size)
        assertTrue(node.toString(), node.single().checkable && node.single().checked)
        assertEquals("テストの設定", node.single().label)
    }

    @Test fun compatRadioButtonsReadTheirLabelsWithTheirState() {
        rule.setContent {
            MaterialTheme { ToshiakiArchiveSearchDialog(httpClient = null, archiveScope = null, onDismiss = {}, onSelected = {}) }
        }
        val nodes = accessibilityNodes()
        val or = nodes.filter { it.label == "OR" }
        val and = nodes.filter { it.label == "AND" }
        assertEquals(nodes.toString(), 1, or.size)
        assertEquals(nodes.toString(), 1, and.size)
        assertTrue(or.single().checkable && and.single().checkable)
        assertTrue("exactly one of OR/AND is chosen", or.single().checked != and.single().checked)
    }

    @Test fun compatLoadingIndicatorIsAnIndeterminateProgressIndicator() {
        rule.setContent { MaterialTheme { ToshiakiLoadingIndicator(null, Modifier, 50.dp) } }
        val info = rule.onNodeWithTag("compat-loading-artwork").fetchSemanticsNode().parent!!.config
            .getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        assertEquals(ProgressBarRangeInfo.Indeterminate, info)
    }

}
