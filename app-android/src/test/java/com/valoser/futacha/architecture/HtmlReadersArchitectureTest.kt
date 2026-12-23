package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * HTML references are decoded by the one decoder (`HtmlEntityDecoder`: one pass, Unicode scalar values only) and a tag's
 * name by the one reader (`htmlTagName`: any HTML white space ends it). Replacement after replacement decoded twice
 * ("&amp;gt;" became a quote), a decoder of its own made a lone surrogate, and a break read as "br " missed `<br\tclass>`.
 *
 * The readers written before are listed with their counts, as candidates for the shared ones (the frozen modes keep
 * theirs); no new file, no more in a listed one, and the lists only shrink.
 */
class HtmlReadersArchitectureTest {
    private val earlierDecoders = mapOf(
        "ClassicPostMediaUrls.kt" to 1, "FtutterApuPreview.kt" to 1, "FtutterBackupImport.kt" to 1, "FutaberMhtThread.kt" to 4,
        "FutaberPlayer.kt" to 1, "ToshiakiBoardUpdate.kt" to 6, "ToshiakiImageSearch.kt" to 1,
    )
    private val earlierBreaks = mapOf(
        "ClassicPostMediaUrls.kt" to 1, "ClassicQuoteResolver.kt" to 1, "FtutterApuPreview.kt" to 1, "FtutterThreadLook.kt" to 1,
        "HelpSearchSupport.kt" to 1,
    )

    private val decoder = Regex("""replace\("&(amp|lt|gt|quot|apos|nbsp|#[0-9]+|#[xX][0-9a-fA-F]+);"|Regex\("&#""")
    private val breakReader = Regex("""Regex\("<br""", RegexOption.IGNORE_CASE)

    private fun blankComments(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("""(?m)(^|\s)//[^\n]*"""), "$1")

    private fun counts(rule: Regex): Map<String, Int> = ProductionCode.files.groupBy { it.nameWithExtension }
        .mapValues { (_, files) -> files.sumOf { rule.findAll(blankComments(it.text)).count() } }.filterValues { it > 0 }

    @Test fun noNewDecoderOfReferences() = assertEquals(earlierDecoders, counts(decoder))

    @Test fun noNewReaderOfBreaks() = assertEquals(earlierBreaks, counts(breakReader))

    @Test fun theRulesFindTheirReaders() {
        assertEquals(1, decoder.findAll("""value.replace("&amp;", "&")""").count())
        assertEquals(1, decoder.findAll("""private val hex = Regex("&#x([0-9a-fA-F]+);")""").count())
        assertEquals(1, decoder.findAll(""".replace("&#12288;", " ")""").count())
        assertEquals(0, decoder.findAll("""HtmlEntityDecoder.decode(value)""").count())
        assertEquals(1, breakReader.findAll("""Regex("<BR[${'$'}{REGEX_SPACE}]*/?>")""").count())
        assertEquals(0, breakReader.findAll("""htmlTagName(inside)""").count())
    }
}
