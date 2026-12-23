package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Any colour can be chosen and saved without touch: the hue and transparency bars are sliders a screen reader sets,
 * and the square's two axes step by actions. Before, only the theme swatches could be reached; the rest took gestures.
 */
@RunWith(RobolectricTestRunner::class)
class FtutterColorPickerWithoutTouchTest {
    @get:Rule val compose = createComposeRule()

    private fun SemanticsNodeInteraction.act(label: String, times: Int = 1) = repeat(times) {
        compose.runOnIdle {
            fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }.action()
        }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.state(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test fun anyColourIsChosenAndSavedWithoutTouch() {
        var saved: Long? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme { FtutterColorPickerDialog("文字色", Color(0xFF808080), onReset = {}, onOk = { saved = it }, onDismiss = {}) }
        }}
        val plane = compose.onNodeWithContentDescription("色の面")
        val hue = compose.onNodeWithContentDescription("色相")
        val alpha = compose.onNodeWithContentDescription("透明度")
        assertEquals("彩度 0%、明度 50%", plane.state())

        hue.performSemanticsAction(SemanticsActions.SetProgress) { it(1f / 3f) }
        compose.waitForIdle()
        assertEquals("120度", hue.state())
        plane.act("彩度を上げる", times = 25)
        plane.act("明度を上げる", times = 15)
        assertEquals("彩度 100%、明度 100%", plane.state(), "a step past the end stays at the end")
        alpha.act("透明度を下げる", times = 10)
        assertEquals("50%", alpha.state())
        hue.act("色相を下げる", times = 2)
        assertEquals("84度", hue.state())
        hue.act("色相を上げる", times = 2)

        compose.onNodeWithTag("ftutter-color-ok").performClick()
        compose.waitForIdle()
        // The same float steps the picker took (each step is rounded like the picker rounds it).
        var expectedAlpha = 1f
        repeat(10) { expectedAlpha = ftutterStep(expectedAlpha, -1) }
        var expectedHue = 1f / 3f
        repeat(2) { expectedHue = ftutterStep(expectedHue, -1) }
        repeat(2) { expectedHue = ftutterStep(expectedHue, +1) }
        assertEquals(FtutterHsv(expectedHue * 360f, 1f, 1f, expectedAlpha).toArgb(), saved)
        assertEquals(0xFF00FF00L, saved!! or 0xFF000000L, "a pure green")
    }

    @Test fun theStepsStayInsideTheRange() {
        assertEquals(1f, ftutterStep(0.98f, +1))
        assertEquals(0f, ftutterStep(0.02f, -1))
        assertEquals(0.55f, ftutterStep(0.5f, +1), 1e-6f)
    }
}
