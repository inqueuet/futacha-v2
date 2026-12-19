package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every place that turns a post body into text says who reads it (`postBodyHtmlFor(body, PostTextUse.X)`): あいもげ's
 * hidden text is covered on the screen, and a conversion that did not say went on with the hidden words in a quote, a
 * copy, a caption, the watch and an outside AI. A line that converts `messageHtml` without saying fails here.
 * (`buildPostModerationBody` marks the hidden text itself: its body always goes to an AI.)
 */
class PostBodyTextArchitectureTest {
    private val converters = Regex(
        """\b(toCompatPlainText|toCompatPlainTextCached|messageHtmlToLines|messageHtmlToPlainText|stripHtmlTagsLinear|""" +
            """replaceHtmlBreakTags|toWatchPlainText|cutText)\b"""
    )
    private val body = Regex("""\bmessageHtml\b""")

    @Test
    fun everyConversionOfAPostBodySaysWhoReadsIt() {
        val unsaid = ProductionCode.files.flatMap { file ->
            file.text.lines().mapIndexedNotNull { index, line ->
                val code = line.substringBefore("//")
                if (converters.containsMatchIn(code) && body.containsMatchIn(code) && "postBodyHtmlFor(" !in code) {
                    "${file.nameWithExtension}:${index + 1}"
                } else {
                    null
                }
            }
        }
        assertEquals(emptyList<String>(), unsaid)
    }
}
