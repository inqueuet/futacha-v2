package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 7-6 (11-4): a futacha field on a [androidx.compose.foundation.text.input.TextFieldState] keeps the rules of
 * [rememberStableTextInputState]: edits go to the caller, the caller's text replaces the field's, a refused edit is undone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncedTextInputTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var input: SyncedTextInput

    private fun show(text: () -> String, onChange: (String) -> Unit) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            input = rememberSyncedTextInput(text(), onChange)
            BasicTextField(state = input.state, inputTransformation = input.inputTransformation, modifier = Modifier.testTag("f"))
        }}
    }

    private fun shown() = compose.runOnIdle { input.state.text.toString() }

    @Test fun aUsersEditGoesToTheCaller() {
        var text by mutableStateOf("あ")
        val heard = mutableListOf<String>()
        show({ text }) { heard += it; text = it }
        compose.onNodeWithTag("f").performTextInput("い")
        assertEquals(listOf("あい"), heard)
        assertEquals("あい", shown())
    }

    @Test fun theCallersTextReplacesTheFieldsWithoutBeingSentBack() {
        var text by mutableStateOf("あ")
        val heard = mutableListOf<String>()
        show({ text }) { heard += it; text = it }
        compose.runOnIdle { text = "下書き" }
        assertEquals("下書き", shown())
        assertEquals(androidx.compose.ui.text.TextRange(3), compose.runOnIdle { input.state.selection }, "cursor at the end")
        assertEquals(emptyList(), heard, "a replacement by the caller is not an edit")
    }

    @Test fun anEditTheCallerRefusesIsUndone() {
        var text by mutableStateOf("abc")
        // The caller's limit is 3: a longer text is not taken.
        show({ text }) { if (it.length <= 3) text = it }
        compose.onNodeWithTag("f").performTextInput("d")
        compose.waitForIdle()
        assertEquals("abc", shown())
        assertEquals("abc", text)
    }

    @Test fun aClampingCallerIsShown() {
        var text by mutableStateOf("")
        show({ text }) { text = it.take(3) }
        compose.onNodeWithTag("f").performTextReplacement("abcdef")
        compose.waitForIdle()
        assertEquals("abc", text)
        assertEquals("abc", shown())
    }

    @Test fun theScreensOwnReplacementIsPassedOn() {
        var text by mutableStateOf("検索")
        show({ text }) { text = it }
        compose.runOnIdle { input.replaceText("") }
        compose.waitForIdle()
        assertEquals("", text)
        assertEquals("", shown())
    }
}
