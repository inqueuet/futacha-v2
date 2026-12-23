package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import com.valoser.futacha.shared.network.aimoge.aimogeMessageHtml
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.ui.board.aimogeSpokenText
import com.valoser.futacha.shared.ui.board.aimogeTextDecorations
import com.valoser.futacha.shared.ui.board.withAimogeDecorations
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Hidden text (あいもげ) is not shown before it is revealed: not under a search highlight or a deletion notice, in a dark
 * or a light theme, and not to a screen reader, which hears 「隠し文字」 and can reveal it.
 */
@RunWith(RobolectricTestRunner::class)
class HiddenTextShownTest {
    @get:Rule val compose = createComposeRule()

    private val secret = "ネタバレ"
    private val html = aimogeMessageHtml("答えは\uE000\uE101$secret\uE001\uE101です")

    /** The colour and background a character is drawn with: later spans are drawn over earlier ones. */
    private fun drawnAt(text: AnnotatedString, at: Int): Pair<Color, Color> {
        var color = Color.Unspecified
        var background = Color.Unspecified
        text.spanStyles.filter { it.start <= at && at < it.end }.forEach { span ->
            if (span.item.color.isSpecified) color = span.item.color
            if (span.item.background.isSpecified) background = span.item.background
        }
        return color to background
    }

    @Test fun hiddenTextIsNotShownWhateverIsDrawnOverIt() {
        val plain = messageHtmlToPlainText(html)
        val at = plain.indexOf(secret)
        val decorations = aimogeTextDecorations(html)
        var cases = 0
        for (deleted in listOf(false, true)) for (highlight in listOf(emptyList(), listOf(at until at + 2), listOf(0 until plain.length)))
            for (revealed in listOf(emptySet(), setOf(0))) for (cover in listOf(Color.Black, Color.White)) {
                val shown = threadMessageShownText(AnnotatedString(plain), deleted, highlight, SpanStyle(background = Color.Yellow),
                    decorations, revealed, cover, diceColor = null)
                val label = "deleted=$deleted highlight=$highlight revealed=$revealed cover=$cover"
                assertEquals(plain.length, shown.length, label)
                if (revealed.isEmpty()) {
                    assertFalse(secret in shown.text, label)
                    for (i in at until at + secret.length) assertEquals(cover to cover, drawnAt(shown, i), "$label at $i")
                } else {
                    assertTrue(secret in shown.text, label)
                }
                cases++
            }
        assertEquals(24, cases)
    }

    @Test fun aHiddenAddressLeavesNoAnnotationToReadItBy() {
        val url = "https://example.com/secret"
        val withUrl = aimogeMessageHtml("見て \uE000\uE101$url\uE001\uE101 です")
        val plain = messageHtmlToPlainText(withUrl)
        val at = plain.indexOf(url)
        val base = androidx.compose.ui.text.buildAnnotatedString {
            append(plain)
            // As every mode marks a body URL before the decorations: a string annotation and a link.
            addStringAnnotation("url", url, at, at + url.length)
            addLink(androidx.compose.ui.text.LinkAnnotation.Url(url), at, at + url.length)
        }
        val hidden = base.withAimogeDecorationsForTest(aimogeTextDecorations(withUrl), emptySet())
        assertFalse(url in hidden.text)
        assertTrue(hidden.getStringAnnotations(0, hidden.length).none { url in it.item })
        assertTrue(hidden.getLinkAnnotations(0, hidden.length).isEmpty())
        assertTrue(hidden.getStringAnnotations(com.valoser.futacha.shared.ui.board.AIMOGE_SPOILER_TAG, 0, hidden.length).isNotEmpty())
        val shown = base.withAimogeDecorationsForTest(aimogeTextDecorations(withUrl), setOf(0))
        assertEquals(url, shown.getStringAnnotations("url", at, at).single().item)
        assertEquals(1, shown.getLinkAnnotations(0, shown.length).size)
    }

    private fun AnnotatedString.withAimogeDecorationsForTest(decorations: List<com.valoser.futacha.shared.ui.board.AimogeDecoration>, revealed: Set<Int>) =
        withAimogeDecorations(decorations, revealed, Color.Black, diceColor = null)

    @Test fun aScreenReaderHearsHiddenTextAsSuch() {
        val shown = threadMessageShownText(AnnotatedString(messageHtmlToPlainText(html)), false, emptyList(), SpanStyle(),
            aimogeTextDecorations(html), emptySet(), Color.Black, diceColor = null)
        assertEquals("答えは（隠し文字）です", shown.aimogeSpokenText(emptySet()))
        assertNull(shown.aimogeSpokenText(setOf(0)))
    }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }
    private fun SemanticsNode.says(): String = (config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text } + " " +
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString())

    /** The unmerged tree, as TalkBack reads it: no node says the hidden text, until its action reveals it. */
    @Test fun noNodeSaysTheHiddenTextUntilItIsRevealed() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { ThreadMessageText(html, isDeleted = false, quoteReferences = emptyList(), onQuoteClick = {}, onUrlClick = {}) }}
        compose.waitForIdle()
        val nodes = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().all()
        assertTrue(nodes.none { secret in it.says() }, nodes.joinToString { it.says() })
        val text = assertNotNull(nodes.firstOrNull { "（隠し文字）" in it.says() })
        val reveal = assertNotNull(text.config.getOrNull(SemanticsActions.CustomActions)?.singleOrNull { it.label == "隠し文字を表示" })
        compose.runOnIdle { reveal.action() }
        compose.waitForIdle()
        assertTrue(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().all().any { secret in it.says() })
    }
}
