package com.valoser.futacha

import com.valoser.futacha.shared.testing.letTimePass
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.filters.SdkSuppress
import coil3.ImageLoader
import com.valoser.futacha.shared.ui.board.thread.ThreadFormDialog
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * v1 review R-3 (Xperia 5, Android 11): with the keyboard up, the ふたちゃ reply form's comment went off the top of
 * the screen. While typing, the focused comment field and its caret stay fully on the screen: below the top of the
 * screen and above the keyboard.
 */
@SdkSuppress(minSdkVersion = 29) // WindowInspector, to read the dialog window's keyboard insets
class ThreadFormCaretAboveImeInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var loader: ImageLoader

    @Before fun setUp() { loader = ImageLoader.Builder(rule.activity).build() }
    @After fun tearDown() { loader.shutdown() }

    @Test
    fun theFocusedCommentAndItsCaretStayBetweenTheTopAndTheKeyboard() {
        rule.setContent {
            var comment by remember { mutableStateOf("") }
            MaterialTheme { CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                ThreadFormDialog(title = "返信", draftKey = "test", subtitle = null, attachmentPickerPreference = AttachmentPickerPreference.MEDIA,
                    preferredFileManagerPackage = null, emailPresets = listOf("sage"), comment = comment, onCommentChange = { comment = it },
                    name = "", onNameChange = {}, email = "", onEmailChange = {}, subject = "", onSubjectChange = {},
                    password = "key", onPasswordChange = {}, selectedImage = null, onImageSelected = {}, pendingInput = null, onPendingInputChange = {},
                    onDismiss = {}, onSubmit = {}, onClear = {}, isSubmitEnabled = true,
                    sendDescription = "送信", boardUrl = "https://may.2chan.net/b/", isReply = true)
            } }
        }
        val field = rule.onNode(hasSetTextAction() and hasText("コメント", substring = true))
        field.performClick()
        rule.awaitRisenKeyboard()
        rule.letTimePass(500) // any pan of the window
        for (i in 1..8) {
            if (i > 1) field.performTextInput("\n")
            field.performTextInput("行$i のテキスト")
            rule.letTimePass(300)
            val node = field.fetchSemanticsNode()
            val layout = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            val l = layout.single()
            val fieldTop = node.positionOnScreen.y
            val fieldBottom = fieldTop + node.size.height
            // The text layout is in the inner text's coordinates; the caret is on the last line, inside the field.
            val caretBottom = node.positionOnScreen.y + l.getLineBottom(l.lineCount - 1)
            val imeTop = keyboardTopOnScreen() ?: error("line $i: the keyboard went away")
            assertTrue("line $i: field top $fieldTop is off the top of the screen", fieldTop >= 0f)
            assertTrue("line $i: field bottom $fieldBottom under the keyboard top $imeTop", fieldBottom <= imeTop)
            // Up to the field's 5 lines the caret's line is laid out inside the field; past them the field scrolls
            // its text to keep the caret in view, so the field's own bounds (checked above) hold the caret.
            if (l.lineCount <= 5) {
                assertTrue("line $i: caret $caretBottom under the keyboard top $imeTop", caretBottom <= imeTop)
                assertTrue("line $i: caret $caretBottom outside the field $fieldTop..$fieldBottom", caretBottom in fieldTop..fieldBottom)
            }
        }
    }
}
