package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A request for the start of a file (`Range: bytes=0-…`) reads its answer through a reader that keeps the start and
 * stops: `readHttpResponsePrefixBytes`, or a head reader (`readHttpBoardApiResponseHead…`, `…Prefix…`). A server may
 * ignore the Range and send the whole file with 200, and the start is the same. Before, the viewer's Exif read refused a
 * 200 longer than its limit (by Content-Length, then by the read itself), so a large image from such a server never
 * showed its Exif, and the APNG check failed the same way.
 */
class HeadOnlyRangeReadArchitectureTest {
    private val headRange = Regex("""Range\s+to\s+"bytes=0-""")
    private val headReader = Regex("""\breadHttpResponsePrefixBytes\(|\breadHttpBoardApiResponse(Head|Prefix)\w*\(""")
    private val wholeReader = Regex("""\breadBounded\w*\(|\breadHttpBoardApiResponse(Bytes|Body)\w*\(|ContentLength\]""")

    @Test fun everyHeadRangeReadKeepsTheStartAndStops() {
        var reads = 0
        for (file in ProductionCode.files) {
            val lines = file.text.lines()
            lines.forEachIndexed { index, line ->
                if (!headRange.containsMatchIn(line)) return@forEachIndexed
                reads++
                val where = "${file.nameWithExtension}:${index + 1}"
                // The answer is read within the request's block: the lines up to the next blank line or 25 lines.
                val block = lines.subList(index, minOf(lines.size, index + 25)).takeWhile { it.isNotBlank() }.joinToString("\n")
                assertTrue("$where reads a head Range without a head reader", headReader.containsMatchIn(block))
                assertTrue("$where refuses or reads whole what may be a 200 with the whole file", !wholeReader.containsMatchIn(block))
            }
        }
        // The archive search's thread probe, the viewer's Exif and APNG checks: none found means nothing was looked at.
        assertEquals(3, reads)
    }

    @Test fun theRuleSeesTheEarlierForm() {
        val before = """
            httpClient.get(url, listOf(HttpHeaders.Range to "bytes=0-${'$'}{LIMIT - 1}")) { response ->
                val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                readBoundedHttpResponseBytes(response = response, statuses = BodyStatuses.SuccessOnly, maxBytes = LIMIT)
            }
        """.trimIndent()
        assertTrue(headRange.containsMatchIn(before))
        assertTrue(wholeReader.containsMatchIn(before))
        assertTrue(!headReader.containsMatchIn(before))
    }
}
