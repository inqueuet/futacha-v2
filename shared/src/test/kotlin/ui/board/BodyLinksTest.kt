package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.TakenRanges
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared links of a post's body, used by every mode: each link is its own (a finger, a keyboard and TalkBack reach
 * each one), a touch takes only the character under it, a press runs the latest callbacks, and overlaps cost n log n.
 */
@RunWith(RobolectricTestRunner::class)
// Real text layout (the default graphics give every character the same box), so a touch lands on a real character.
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class BodyLinksTest {
    @get:Rule val compose = createComposeRule()

    // Two URLs side by side, a quote line, and hidden text: the first line is short, the second long.
    private val text = "aa https://one.example/x https://two.example/y\n>quoted line\nhidden ★★★ ends here and goes on to the edge"
    private val one = text.indexOf("https://one")
    private val two = text.indexOf("https://two")
    private val quote = text.indexOf(">quoted")
    private val hidden = text.indexOf("★★★")

    private fun shown(): AnnotatedString = buildAnnotatedString {
        append(text)
        addStringAnnotation("url", "one", one, one + "https://one.example/x".length)
        addStringAnnotation("url", "two", two, two + "https://two.example/y".length)
        addStringAnnotation("quote", "q", quote, quote + ">quoted line".length)
        addStringAnnotation(AIMOGE_SPOILER_TAG, "0", hidden, hidden + 3)
        // A URL over the quote line: the quote was asked for first, so it keeps its characters.
        addStringAnnotation("url", "over-quote", quote + 1, quote + 4)
    }

    private val keepAll: (BodyLink) -> Boolean = { true }

    @Test fun eachLinkIsItsOwnInTheirOrderAndAnOverlapStaysText() {
        val clicked = mutableListOf<String>()
        val links = bodyLinksOf(shown(), listOf("quote", "url"), keepAll) { clicked += it.item }
        val made = links.text.getLinkAnnotations(0, links.text.length)
        assertEquals(listOf(one, two, quote, hidden).sorted(), made.map { it.start }.sorted())
        // What a keyboard's Enter and TalkBack's double tap do: each link runs its own.
        made.sortedBy { it.start }.forEach { (it.item as LinkAnnotation.Clickable).linkInteractionListener!!.onClick(it.item) }
        assertEquals(listOf("one", "two", "q", "0"), clicked)
        assertEquals("one", links.at(one)?.item)
        assertEquals("q", links.at(quote + 2)?.item)
        assertNull(links.at(0))
        // A link refused by the screen's rule stays text.
        val withoutQuotes = bodyLinksOf(shown(), listOf("quote", "url"), { it.tag != "quote" }) {}
        assertEquals("over-quote", withoutQuotes.at(quote + 2)?.item)
    }

    /** Making the links never changes the look: Material's Text draws a link with no look of its own underlined. */
    @Test fun aBodyWithItsLinksLooksTheSameAsWithout() {
        var linked by mutableStateOf(false)
        val withLinks = bodyLinksOf(shown(), listOf("quote", "url"), keepAll) {}.text
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            androidx.compose.material3.MaterialTheme {
                androidx.compose.material3.Text(if (linked) withLinks else shown(), Modifier.width(320.dp).testTag("body"))
            }
        }}
        fun pixels(): IntArray = compose.onNodeWithTag("body").captureToImage().let { image ->
            IntArray(image.width * image.height).also { image.readPixels(it) }
        }
        val plain = pixels()
        linked = true
        compose.waitForIdle()
        assertTrue(plain.contentEquals(pixels()), "the body looks different with its links")
        withLinks.getLinkAnnotations(0, withLinks.length).forEach { assertEquals(BODY_LINK_LOOK, (it.item as LinkAnnotation.Clickable).styles) }
    }

    @Test fun hiddenTextIsAlwaysTakenFirst() {
        val shown = buildAnnotatedString {
            append("x ★★★ y")
            addStringAnnotation("url", "under", 0, 7)
            addStringAnnotation(AIMOGE_SPOILER_TAG, "0", 2, 5)
        }
        val links = bodyLinksOf(shown, listOf("url"), keepAll) {}
        assertEquals(AIMOGE_SPOILER_TAG, links.at(3)?.tag)
        assertNull(links.at(0))
    }

    @Test fun overlapsAreFoundInNLogN() {
        fun comparisons(n: Int): Long = TakenRanges<Int>().apply { for (i in 0 until n) tryTake(i * 3, i * 3 + 2, i) }.comparisons
        val small = comparisons(1_000)
        val large = comparisons(2_000)
        // n log n doubles to a bit over 2; a scan of every earlier link (n²) goes to 4.
        assertTrue(large < small * 5 / 2, "1000 links: $small comparisons, 2000 links: $large")
        val covering = TakenRanges.covering(listOf(5..9, 0..2, 8..12, 20..20), Unit)
        assertTrue(covering.touches(12, 13))
        assertTrue(covering.touches(3, 6))
        assertTrue(!covering.touches(13, 20))
        assertTrue(covering.touches(20, 21))
        assertTrue(!covering.touches(3, 5))
    }

    private var layout: TextLayoutResult? = null

    @Composable
    private fun Probe(onLink: (BodyLink) -> Unit, events: MutableList<String>) {
        val shown = remember { shown() }
        val links = rememberBodyLinks(shown, listOf("quote", "url"), keepAll, onLink)
        val longPress = rememberBodyLongPress(links, { layout }, felt = false) { link -> link?.let { { events += "long:${it.item}" } } }
        BodyLinkTouches { BasicText(
            links.text,
            onTextLayout = { layout = it },
            modifier = Modifier.width(320.dp).testTag("body").then(longPress).pointerInput(Unit) {
                // As the modes do: what the links leave is the body's own.
                detectTapGestures(onTap = { events += "plain" }, onLongPress = { events += "plain-long" })
            }
        ) }
    }

    private fun center(offset: Int): Offset = assertNotNull(layout).getBoundingBox(offset).center

    private fun linkNodes(): List<androidx.compose.ui.semantics.SemanticsNode> {
        fun androidx.compose.ui.semantics.SemanticsNode.all(): List<androidx.compose.ui.semantics.SemanticsNode> = listOf(this) + children.flatMap { it.all() }
        return compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().all()
            .filter { androidx.compose.ui.semantics.SemanticsProperties.LinkTestMarker in it.config }
            .sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
    }

    /**
     * Each link is a node of its own with its own action: what a keyboard's Enter and TalkBack's double tap run. (A
     * finger's touch is tried below and on a device, BodyLinksInstrumentedTest.)
     */
    @Test fun everyLinkIsReachedOnItsOwn() {
        val events = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Probe({ events += "link:${it.item}" }, events) }}
        compose.waitForIdle()
        val nodes = linkNodes()
        assertEquals(4, nodes.size)
        nodes.forEach { node ->
            compose.runOnIdle { node.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!.invoke() }
        }
        compose.runOnIdle { assertEquals(listOf("link:one", "link:two", "link:q", "link:0"), events) }
    }

    /** The long press on a link is found by the character under it ([bodyCharacterAt]), not by the links' own shapes. */
    @Test fun aLongPressOnALinkIsTheLinksAndItsReleaseOpensNothing() {
        val events = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Probe({ events += "link:${it.item}" }, events) }}
        compose.waitForIdle()
        compose.onNodeWithTag("body").performTouchInput { longClick(center(one + 2)) }
        compose.runOnIdle { assertEquals(listOf("long:one"), events) }
    }

    /**
     * A tap runs the link under it only, and every other tap is the body's: Compose widens a small touch target to 48dp,
     * so without [BodyLinkTouches] a tap on the first word opened the quote on the next line (seen on a device too).
     */
    @Test fun aTapRunsTheLinkUnderItOnlyAndEveryOtherTapIsTheBodys() {
        val events = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Probe({ events += "link:${it.item}" }, events) }}
        compose.waitForIdle()
        val quoteEnd = assertNotNull(layout).getBoundingBox(quote + ">quoted line".length - 1)
        val touches = listOf(
            center(two + 4) to "link:two",
            center(1) to "plain",
            center(quote + 3) to "link:q",
            Offset(quoteEnd.right + 60f, quoteEnd.center.y) to "plain",
            center(hidden + 1) to "link:0",
            center(text.length - 2) to "plain",
        )
        touches.forEach { (position, _) -> compose.onNodeWithTag("body").performTouchInput { click(position) } }
        compose.onNodeWithTag("body").performTouchInput { longClick(center(1)) }
        compose.runOnIdle { assertEquals(touches.map { it.second } + "plain-long", events) }
    }

    @Test fun aPressRunsTheCallbackThatIsPassedNow() {
        val events = mutableListOf<String>()
        var name by mutableStateOf("first")
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val current = name
            Probe({ events += "$current:${it.item}" }, events)
        }}
        compose.waitForIdle()
        name = "second"
        compose.waitForIdle()
        val first = linkNodes().first()
        compose.runOnIdle { first.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!.invoke() }
        compose.runOnIdle { assertEquals(listOf("second:one"), events) }
    }

    /** One table of touches for every mode's body: a character's own box, or nothing. */
    @Test fun aTouchTakesTheCharacterUnderItOrNone() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Probe({}, mutableListOf()) }}
        compose.waitForIdle()
        val layout = assertNotNull(layout)
        val firstLineEnd = text.indexOf('\n') - 1
        val lastBox = layout.getBoundingBox(firstLineEnd)
        val wrapped = layout.lineCount > 3
        val table = buildList {
            add("a character's centre" to (layout.getBoundingBox(4).center to 4))
            add("the right half of a line's last character" to (Offset(lastBox.right - 1f, lastBox.center.y) to firstLineEnd))
            add("the left half of the next URL's first character" to
                (Offset(layout.getBoundingBox(two).left + 1f, layout.getBoundingBox(two).center.y) to two))
            add("the right half of the first URL's last character" to
                (Offset(layout.getBoundingBox(two - 2).right - 1f, layout.getBoundingBox(two - 2).center.y) to two - 2))
            val quoteEnd = layout.getBoundingBox(quote + ">quoted line".length - 1)
            add("the blank space beside a short line" to (Offset(quoteEnd.right + 40f, quoteEnd.center.y) to null))
            add("below the text" to (Offset(10f, layout.size.height + 5f) to null))
            add("above the text" to (Offset(10f, -5f) to null))
            if (wrapped) {
                val start = layout.getLineStart(layout.lineCount - 1)
                add("the first character of a wrapped line" to (layout.getBoundingBox(start).center to start))
            }
        }
        table.forEach { (name, case) ->
            val (position, expected) = case
            assertEquals(expected, layout.bodyCharacterAt(position), name)
        }
    }
}
