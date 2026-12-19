package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.board.AIMOGE_SPOILER_TAG
import com.valoser.futacha.shared.ui.board.BodyLink
import com.valoser.futacha.shared.ui.board.BodyLinkTouches
import com.valoser.futacha.shared.ui.board.rememberBodyLinks
import com.valoser.futacha.shared.ui.board.rememberBodyLongPress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * The shared links of a post's body under a real finger, as every mode uses them: a tap on a link runs that link only, a
 * tap anywhere else (the blank space beside a short line, plain words on a line that has a link) is the body's own, and a
 * long press on a link is the link's while one elsewhere is the body's. Without BodyLinkTouches, Compose's 48dp touch
 * target let a tap on the first word open the quote on the next line.
 */
class BodyLinksInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val text = "aa https://one.example/x https://two.example/y\n>quoted line\nhidden ★★★ ends here"
    private val one = text.indexOf("https://one")
    private val two = text.indexOf("https://two")
    private val quote = text.indexOf(">quoted")
    private val hidden = text.indexOf("★★★")
    private val events = mutableListOf<String>()
    private val layout = mutableStateOf<TextLayoutResult?>(null)

    private fun show() {
        rule.setContent {
            val shown = remember {
                buildAnnotatedString {
                    append(text)
                    addStringAnnotation("url", "one", one, one + "https://one.example/x".length)
                    addStringAnnotation("url", "two", two, two + "https://two.example/y".length)
                    addStringAnnotation("quote", "q", quote, quote + ">quoted line".length)
                    addStringAnnotation(AIMOGE_SPOILER_TAG, "0", hidden, hidden + 3)
                }
            }
            val keep = remember { { _: BodyLink -> true } }
            val links = rememberBodyLinks(shown, listOf("quote", "url"), keep) { events += "link:${it.item}" }
            val longPress = rememberBodyLongPress(links, { layout.value }, felt = false) { link -> link?.let { { events += "long:${it.item}" } } }
            BodyLinkTouches { BasicText(
                links.text,
                onTextLayout = { layout.value = it },
                modifier = Modifier.width(360.dp).testTag("body").then(longPress).pointerInput(Unit) {
                    detectTapGestures(onTap = { events += "plain" }, onLongPress = { events += "plain-long" })
                }
            ) }
        }
        rule.waitForIdle()
    }

    private fun center(offset: Int): Offset = layout.value!!.getBoundingBox(offset).center

    @Test fun aTapRunsTheLinkUnderItOnlyAndEveryOtherTapIsTheBodys() {
        show()
        val quoteEnd = layout.value!!.getBoundingBox(quote + ">quoted line".length - 1)
        val touches = listOf(
            center(two + 4) to "link:two",
            center(1) to "plain",
            center(quote + 3) to "link:q",
            Offset(quoteEnd.right + 60f, quoteEnd.center.y) to "plain",
            center(hidden + 1) to "link:0",
            center(text.length - 2) to "plain",
        )
        touches.forEach { (position, _) -> rule.onNodeWithTag("body").performTouchInput { click(position) } }
        rule.runOnIdle { assertEquals(touches.map { it.second }, events) }
    }

    @Test fun aLongPressOnALinkIsTheLinksAndOneElsewhereIsTheBodys() {
        show()
        rule.onNodeWithTag("body").performTouchInput { longClick(center(one + 2)) }
        rule.onNodeWithTag("body").performTouchInput { longClick(center(1)) }
        rule.onNodeWithTag("body").performTouchInput { longClick(center(quote + 3)) }
        rule.runOnIdle { assertEquals(listOf("long:one", "plain-long", "long:q"), events) }
    }
}
