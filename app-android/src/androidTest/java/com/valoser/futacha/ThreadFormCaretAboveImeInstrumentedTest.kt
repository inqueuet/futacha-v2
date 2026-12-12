@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.view.View
import android.view.inspector.WindowInspector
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
import androidx.core.view.WindowInsetsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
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
                ThreadFormDialog(title = "返信", subtitle = null, attachmentPickerPreference = AttachmentPickerPreference.MEDIA,
                    preferredFileManagerPackage = null, emailPresets = listOf("sage"), comment = comment, onCommentChange = { comment = it },
                    name = "", onNameChange = {}, email = "", onEmailChange = {}, subject = "", onSubjectChange = {},
                    password = "key", onPasswordChange = {}, selectedImage = null, onImageSelected = {}, pendingInput = null, onPendingInputChange = {},
                    onDismiss = {}, onSubmit = {}, onClear = {}, isSubmitEnabled = true,
                    sendDescription = "送信", boardUrl = "https://may.2chan.net/b/", isReply = true)
            } }
        }
        val field = rule.onNode(hasSetTextAction() and hasText("コメント", substring = true))
        field.performClick()
        rule.waitUntil(10_000) { imeTopOnScreen() != null }
        Thread.sleep(800) // the keyboard's animation and any pan of the window
        rule.waitForIdle()
        for (i in 1..8) {
            if (i > 1) field.performTextInput("\n")
            field.performTextInput("行$i のテキスト")
            Thread.sleep(300)
            rule.waitForIdle()
            val node = field.fetchSemanticsNode()
            val layout = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            val l = layout.single()
            val fieldTop = node.positionOnScreen.y
            val fieldBottom = fieldTop + node.size.height
            // The text layout is in the inner text's coordinates; the caret is on the last line, inside the field.
            val caretBottom = node.positionOnScreen.y + l.getLineBottom(l.lineCount - 1)
            val imeTop = imeTopOnScreen() ?: error("line $i: the keyboard went away")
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

    /** The keyboard's top in screen pixels, from the dialog's window (the one that has the keyboard), or null. */
    private fun imeTopOnScreen(): Float? {
        var top: Float? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (view in WindowInspector.getGlobalWindowViews().reversed()) {
                val insets = view.rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it, view) } ?: continue
                if (!insets.isVisible(WindowInsetsCompat.Type.ime())) continue
                val bottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                if (bottom <= 0) continue
                top = (screenY(view) + view.height - bottom).toFloat()
                break
            }
        }
        return top
    }

    private fun screenY(view: View): Int = IntArray(2).also { view.getLocationOnScreen(it) }[1]
}
