@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.ui.board.imeCompositionHighlight
import com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight
import com.valoser.futacha.shared.ui.board.rememberStableTextInputState
import com.valoser.futacha.shared.ui.board.rememberSyncedTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Phase 14 7-6 (11-4): the look of the text the IME is converting in futacha's fields, before and after they moved to
 * TextFieldState. "Before" is drawn with the code those fields used (still the frozen modes' and the password fields'):
 * the reply form's TextFieldValue field with its own highlight, and a plain OutlinedTextField (the search and settings
 * fields, which had no highlight). "After" is the real reply form and a field as the converted dialogs build it. The
 * pictures go to the app's files (ime-look/) for the result's comparison; the text the caller hears is checked.
 */
class FutachaImeCompositionLookTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val out get() = File(rule.activity.getExternalFilesDir(null), "ime-look").apply { mkdirs() }

    private fun capture(name: String) {
        rule.waitForIdle()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(out, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    /**
     * Runs [block] on the main thread with the input connection of the focused view in the window that has the focus
     * (the reply form is a dialog of its own, so the activity's currentFocus is not it).
     */
    private fun ime(block: (android.view.inputmethod.InputConnection) -> Unit) {
        rule.waitForIdle()
        val focusedWindow = object : org.hamcrest.TypeSafeMatcher<androidx.test.espresso.Root>() {
            override fun describeTo(description: org.hamcrest.Description) { description.appendText("the window with the focus") }
            override fun matchesSafely(root: androidx.test.espresso.Root) = root.decorView.hasWindowFocus()
        }
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isFocused()).inRoot(focusedWindow)
            .perform(object : androidx.test.espresso.ViewAction {
                override fun getConstraints() = org.hamcrest.Matchers.any(android.view.View::class.java)
                override fun getDescription() = "drive the IME"
                override fun perform(uiController: androidx.test.espresso.UiController, view: android.view.View) {
                    block(checkNotNull(view.onCreateInputConnection(android.view.inputmethod.EditorInfo())))
                }
            })
    }

    /** Converting 「にほんご」, then (as an IME naming its clause would) the first two letters as the clause. */
    private fun composeAndCapture(prefix: String) {
        ime { connection ->
            connection.finishComposingText()
            connection.setComposingText("にほんご", 1)
        }
        capture("$prefix-composing")
        ime { connection -> connection.setSelection(0, 2) }
        capture("$prefix-clause")
    }

    private fun shownText(tag: String) =
        rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test fun before() {
        var comment by mutableStateOf("")
        var query by mutableStateOf("")
        rule.setContent {
            MaterialTheme {
                Column(Modifier.padding(16.dp)) {
                    val commentInput = rememberStableTextInputState(comment) { comment = it }
                    TextField(commentInput.value, commentInput.onValueChange, Modifier.fillMaxWidth().testTag("comment"),
                        label = { Text("コメント") }, minLines = 2, maxLines = 5,
                        visualTransformation = imeCompositionHighlight(commentInput.value.composition))
                    val queryInput = rememberStableTextInputState(query) { query = it }
                    OutlinedTextField(queryInput.value, queryInput.onValueChange, Modifier.fillMaxWidth().testTag("query"),
                        label = { Text("スレタイ / スレNo.") }, singleLine = true)
                }
            }
        }
        rule.onNodeWithTag("comment").performClick()
        composeAndCapture("before-comment")
        assertEquals("にほんご", comment)
        rule.onNodeWithTag("query").performClick()
        composeAndCapture("before-outlined")
        assertEquals("にほんご", query)
    }

    @Test fun after() {
        var comment by mutableStateOf("")
        var query by mutableStateOf("")
        rule.setContent {
            MaterialTheme {
                Column(Modifier.padding(16.dp)) {
                    val queryInput = rememberSyncedTextInput(query) { query = it }
                    OutlinedTextField(state = queryInput.state, inputTransformation = queryInput.inputTransformation,
                        outputTransformation = rememberImeClauseHighlight(queryInput.state),
                        modifier = Modifier.fillMaxWidth().testTag("query"), label = { Text("スレタイ / スレNo.") },
                        lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine)
                }
                var dialogComment by remember { mutableStateOf("") }
                com.valoser.futacha.shared.ui.board.thread.ThreadFormDialog(
                    title = "返信", subtitle = null,
                    attachmentPickerPreference = com.valoser.futacha.shared.util.AttachmentPickerPreference.MEDIA,
                    preferredFileManagerPackage = null, emailPresets = emptyList(),
                    comment = dialogComment, onCommentChange = { dialogComment = it; comment = it },
                    name = "", onNameChange = {}, email = "", onEmailChange = {}, subject = "", onSubjectChange = {},
                    password = "", onPasswordChange = {}, selectedImage = null, onImageSelected = {}, pendingInput = null,
                    onPendingInputChange = {}, onDismiss = {}, onSubmit = {}, onClear = {}, isSubmitEnabled = false,
                    sendDescription = "送信", boardUrl = "https://may.2chan.net/b/", isReply = true
                )
            }
        }
        rule.onNode(hasText("コメント") and hasSetTextAction()).performClick()
        composeAndCapture("after-comment")
        assertEquals("にほんご", comment)
    }
}
