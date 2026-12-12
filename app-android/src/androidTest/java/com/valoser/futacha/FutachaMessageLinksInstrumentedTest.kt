@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.valoser.futacha.shared.ui.board.thread.ThreadMessageText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * ふたちゃ's post body links are LinkAnnotations (owner 2026-12-09: standard components): a tap opens a URL only on its
 * own characters, a tap in the blank space beside its line is the post's plain tap, and the links are in the text's
 * semantics for TalkBack.
 */
class FutachaMessageLinksInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val body = "見て https://one.example/a\n二行目はずっと長い本文の行で、一行目より右まで続いている"
    private val urls = mutableListOf<String>()
    private var plainTaps = 0

    private fun show(): TextLayoutResult {
        rule.setContent { MaterialTheme {
            ThreadMessageText(body, false, emptyList(), {}, { urls += it }, modifier = Modifier.fillMaxWidth(),
                onPlainTap = { plainTaps++ })
        } }
        rule.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(body).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    @Test fun aTapOnTheUrlOpensIt() {
        val layout = show()
        rule.onNodeWithText(body).performTouchInput { click(layout.getBoundingBox(body.indexOf("one.example") + 2).center) }
        rule.runOnIdle {
            assertEquals(listOf("https://one.example/a"), urls)
            assertEquals(0, plainTaps)
        }
    }

    @Test fun aTapInTheBlankSpaceBesideTheUrlsLineIsThePlainTap() {
        val layout = show()
        val lastOfLine = layout.getBoundingBox(body.indexOf('\n') - 1)
        val besideIt = Offset(lastOfLine.right + (layout.size.width - lastOfLine.right) / 2f, lastOfLine.center.y)
        assertTrue("the first line must leave blank space", besideIt.x > lastOfLine.right + 8f)
        rule.onNodeWithText(body).performTouchInput { click(besideIt) }
        rule.runOnIdle {
            assertEquals(emptyList<String>(), urls)
            assertEquals(1, plainTaps)
        }
    }

    /**
     * Owner 2026-12-09 (standard parts): the body still watches the long press on a link (its URL menu), while a long
     * press on plain words is left to the enclosing clickable (the post card's combinedClickable).
     */
    @Test fun aLongPressOnTheUrlOpensItsMenuAndOneOnPlainWordsIsLeftToTheCard() {
        var plainLongPresses = 0
        rule.setContent { MaterialTheme {
            ThreadMessageText(body, false, emptyList(), {}, { urls += it }, modifier = Modifier.fillMaxWidth(),
                onPlainLongPress = { plainLongPresses++ })
        } }
        rule.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(body).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        rule.onNodeWithText(body).performTouchInput { longClick(layout.getBoundingBox(body.indexOf("二行目") + 1).center) }
        rule.runOnIdle { assertEquals(0, plainLongPresses) }
        rule.onNodeWithText(body).performTouchInput { longClick(layout.getBoundingBox(body.indexOf("one.example") + 2).center) }
        rule.onNodeWithText("URLをコピー").assertExists()
        rule.runOnIdle {
            assertEquals(emptyList<String>(), urls)
            assertEquals(0, plainLongPresses)
        }
    }

    @Test fun theUrlIsALinkInTheSemantics() {
        show()
        val text = rule.onNodeWithText(body).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(1, links.size)
        assertEquals(body.indexOf("https://"), links.single().start)
    }
}
