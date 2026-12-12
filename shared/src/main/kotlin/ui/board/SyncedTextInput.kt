package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * A futacha text field's [TextFieldState] kept in step with the caller's String (Phase 14 7-6, 11-4). The field hears
 * which clause the IME is converting ([rememberImeClauseHighlight]); the rules are those of [rememberStableTextInputState],
 * which the frozen modes and the password fields keep:
 * - the caller's text, when it changes, replaces the field's (cursor at the end);
 * - a user's edit goes to the caller at once ([inputTransformation] sees user edits only, not the replacements above);
 * - an edit the caller did not take (its limit kept the old text) is undone once the edit has settled.
 */
@Stable
internal class SyncedTextInput(
    val state: TextFieldState,
    val inputTransformation: InputTransformation,
    private val onUserText: (String) -> Unit
) {
    /** A change the screen makes for the user (the clear button): shown and passed to the caller like an edit. */
    fun replaceText(text: String) {
        state.setTextAndPlaceCursorAtEnd(text)
        onUserText(text)
    }
}

@Composable
internal fun rememberSyncedTextInput(
    text: String,
    onTextChange: (String) -> Unit
): SyncedTextInput {
    val state = remember { TextFieldState(text, TextRange(text.length)) }
    val latestOnTextChange by rememberUpdatedState(onTextChange)
    val latestText by rememberUpdatedState(text)
    // Bumped on each edit; `textAtEdit` is the caller's text when it was sent.
    var editToken by remember { mutableIntStateOf(0) }
    var textAtEdit by remember { mutableStateOf(text) }

    LaunchedEffect(text) {
        if (text != state.text.toString()) state.setTextAndPlaceCursorAtEnd(text)
    }
    LaunchedEffect(editToken) {
        if (editToken == 0) return@LaunchedEffect
        withFrameNanos { }
        val shown = TextFieldValue(state.text.toString(), state.selection)
        stableTextRejectedEditValue(shown, latestText, textAtEdit)?.let { kept ->
            state.edit {
                replace(0, length, kept.text)
                selection = kept.selection
            }
        }
    }
    return remember(state) {
        SyncedTextInput(
            state = state,
            inputTransformation = InputTransformation {
                val next = asCharSequence().toString()
                if (next != originalText.toString()) {
                    textAtEdit = latestText
                    editToken += 1
                    latestOnTextChange(next)
                }
            },
            onUserText = { latestOnTextChange(it) }
        )
    }
}
