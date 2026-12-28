package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place that turns a post body into text says who reads it (`postBodyHtmlFor(body, PostTextUse.X)`): あいもげ's
 * hidden text is covered on the screen, and a conversion that did not say went on with the hidden words in a quote, a
 * copy, a caption, the watch and an outside AI. Looked at from the converters, whatever the body is called there: a rule
 * that asked for `messageHtml` on the same line missed the post marks (a body handed over in a pair), the titles made
 * from the first post (a body in a `val` of its own) and a chain cut over two lines. A converter used without saying is
 * in [notABody] with its reason.
 */
class PostBodyTextArchitectureTest {
    private val converters = Regex(
        """\b(toCompatPlainText|toCompatPlainTextCached|messageHtmlToLines|messageHtmlToPlainText|stripHtmlTagsLinear|""" +
            """replaceHtmlBreakTags|toWatchPlainText)\b"""
    )
    private val converterDeclared = Regex("""\bfun\s+(?:String\.)?$converters""")
    private val body = Regex("""\bmessageHtml\b""")

    /** File, how many uses do not say, and why none of them tells hidden words. */
    private val notABody = mapOf(
        "HtmlTextSupport.kt" to (0 to "the converters themselves"),
        "MessageHtmlText.kt" to (3 to "the converters themselves"),
        "WatchSnapshotBuilder.kt" to (2 to "the watch's converter itself: its callers say who reads"),
        "ClassicTextCache.kt" to (1 to "the remembered converter itself: its callers say who reads"),
        "ClassicInlineLinks.kt" to (1 to "finds a link's words in a text its caller already made"),
        "AimogeBodyDecorations.kt" to (2 to "finds where the covers lie on the screen, line for line with the shown text"),
        "ThreadMessageComponents.kt" to (1 to "draws the post on the screen, under its covers"),
        "FutaberThread.kt" to (1 to "draws the post on the screen, under its covers"),
        "ToshiakiPostRow.kt" to (1 to "finds where the covers lie on the screen"),
        "FutabaServerSearch.kt" to (2 to "Futaba's own search: no hidden text on Futaba"),
        "CatalogHtmlParserCore.kt" to (1 to "Futaba's catalog: no hidden text on Futaba"),
        "CatalogThreadTitleParser.kt" to (2 to "Futaba's catalog: no hidden text on Futaba"),
        "FutaboardJson.kt" to (1 to "ふたボード's rows, a post's fields around its body and the catalog's title: the site has no hidden text"),
        "FutaboardSearch.kt" to (1 to "ふたボード's own search: the site has no hidden text"),
        "ThreadHtmlParserCore.kt" to (2 to "the parts of Futaba's page around the body"),
        "HttpBoardApiSupport.kt" to (2 to "the site's answer to a send, not a post"),
    )

    /** The uses of [text] with no `postBodyHtmlFor(` in the statement around them (two lines before, two after). */
    private fun unsaid(text: String): List<Int> {
        val lines = blankCommentsAndStrings(text).lines()
        return lines.indices.filter { i ->
            val code = lines[i]
            !code.startsWith("import ") && converters.containsMatchIn(code) && !converterDeclared.containsMatchIn(code) &&
                "postBodyHtmlFor(" !in lines.subList(maxOf(0, i - 2), minOf(lines.size, i + 3)).joinToString("\n")
        }.map { it + 1 }
    }

    @Test
    fun everyConversionOfAPostBodySaysWhoReadsIt() {
        val found = ProductionCode.files.byName { unsaid(it) }.filterValues { it.isNotEmpty() }
        val expected = notABody.filterValues { it.first > 0 }.mapValues { it.value.first }
        assertEquals("uses that do not say who reads the text: $found", expected, found.mapValues { it.value.size })
    }

    @Test
    fun aBodyCutToALengthSaysWhoReadsItToo() {
        val cut = ProductionCode.files.flatMap { file ->
            blankCommentsAndStrings(file.text).lines().mapIndexedNotNull { index, line ->
                "${file.nameWithExtension}:${index + 1}".takeIf { "cutText" in line && body.containsMatchIn(line) && "postBodyHtmlFor(" !in line }
            }
        }
        assertEquals(emptyList<String>(), cut)
    }

    @Test
    fun theRuleFindsTheFormsItMissedBefore() {
        assertEquals(listOf(1), unsaid("Text(body.toCompatPlainText().cutText(100))"))
        assertEquals(listOf(2), unsaid("val html = post?.messageHtml ?: return null\nval normalized = replaceHtmlBreakTags(html)"))
        assertEquals(listOf(3), unsaid("val line = posts.firstOrNull()\n    ?.messageHtml\n    ?.toCompatPlainText()"))
        assertTrue(unsaid("val text = postBodyHtmlFor(html, PostTextUse.ON_SCREEN).toCompatPlainText()").isEmpty())
    }
}
