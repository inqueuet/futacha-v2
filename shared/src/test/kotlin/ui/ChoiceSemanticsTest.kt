package com.valoser.futacha.shared.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a choice says to TalkBack: its role, whether it is chosen, whether it can be used, and a tap that chooses. */
@RunWith(RobolectricTestRunner::class)
class ChoiceSemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aChoiceAmongSeveralSaysWhichIsChosen() {
        val chosen = mutableStateOf("a")
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            for (name in listOf("a", "b")) Row(Modifier.testTag(name).choice(chosen.value == name, enabled = name != "c", kind = ChoiceKind.ONE_OF) { chosen.value = name }) { Text(name) }
        }}
        compose.onNodeWithTag("a").assertIsSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        compose.onNodeWithTag("b").assertIsNotSelected().performClick()
        compose.onNodeWithTag("b").assertIsSelected()
        compose.onNodeWithTag("a").assertIsNotSelected()
    }

    @Test fun anOnOffChoiceSaysItsStateAndCanBeTurnedOff() {
        val on = mutableStateOf(true)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Row(Modifier.testTag("t").choice(on.value, enabled = true, kind = ChoiceKind.ON_OFF) { on.value = !on.value }) { Text("t") } }}
        compose.onNodeWithTag("t").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).performClick()
        compose.onNodeWithTag("t").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        assertEquals(false, on.value)
    }

    @Test fun aChoiceThatCannotBeUsedSaysSoAndIgnoresATapInBothKinds() {
        var taps = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            Row {
                for (kind in ChoiceKind.entries) Row(Modifier.testTag(kind.name).choice(false, enabled = false, kind = kind) { taps++ }) { Text(kind.name) }
            }
        }}
        for (kind in ChoiceKind.entries) compose.onNodeWithTag(kind.name).assertIsNotEnabled().performClick()
        assertEquals(0, taps)
    }

    @Test fun aChoiceChipSaysWhetherItIsChosen() {
        val chosen = mutableStateOf("バー")
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val colors = AssistChipDefaults.assistChipColors()
            Row {
                ChoiceChip("バー", chosen.value == "バー", enabled = true, colors = colors) { chosen.value = "バー" }
                ChoiceChip("非表示", chosen.value == "非表示", enabled = true, colors = colors) { chosen.value = "非表示" }
                ChoiceChip("設定", false, enabled = false, colors = colors) { chosen.value = "設定" }
            }
        }}
        compose.onNodeWithText("バー", useUnmergedTree = false).assertIsSelected()
        compose.onNodeWithText("非表示").assertIsNotSelected().performClick()
        compose.onNodeWithText("非表示").assertIsSelected()
        compose.onNodeWithText("バー").assertIsNotSelected()
        compose.onNodeWithText("設定").assertIsNotEnabled()
    }
}
