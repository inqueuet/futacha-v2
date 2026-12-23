package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An array is sized from a length the outside said (a `Content-Length`, a declared size) only through the function that
 * caps it before the bytes come (`initialHttpBoardApiResponseBodyBufferSize`, at most 1 MiB, then the said length once
 * the first array is filled by bytes that came). The board API made the whole said length, up to 20 MiB, for every
 * request before the server sent a byte.
 */
class SaidLengthArrayArchitectureTest {
    @Test fun anArrayFromASaidLengthIsCappedBeforeTheBytesCome() {
        val found = ProductionCode.files.flatMap { file ->
            uncapped(file.text).map { file.nameWithExtension }
        }.groupingBy { it }.eachCount()
        assertEquals("arrays sized from a length the outside said, not capped", KEPT.mapValues { 1 }, found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun read(response: View) {
                val contentLength = response.contentLength
                var output = ByteArray(contentLength?.toInt() ?: 8192)
                val grown = output.copyOf(response.headers[HttpHeaders.ContentLength]!!.toInt())
                val fine = ByteArray(initialHttpBoardApiResponseBodyBufferSize(contentLength = contentLength, maxBytes = 1, fallbackBufferBytes = 1))
            }
        """.trimIndent()
        assertEquals(2, uncapped(earlier).size)
    }

    private companion object {
        /** Arrays sized from a said length kept, and why. */
        val KEPT = mapOf(
            "FutaberMhtPicker.kt" to "the size the document provider reported for a file the person picked, checked " +
                "against the free memory first (HeapHeadroom), and read to that size",
        )

        private val ARRAY = Regex("""\b(?:ByteArray|copyOf)\(""")
        private val SAID = Regex("""contentLength|ContentLength|declaredSize""")
        private val CAPS = Regex("""initialHttpBoardApiResponseBodyBufferSize\(|grownHttpBoardApiResponseBufferSize\(""")

        fun uncapped(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return ARRAY.findAll(code).mapNotNull { open ->
                var depth = 1
                var at = open.range.last + 1
                while (at < code.length && depth > 0) {
                    when (code[at]) { '(' -> depth++; ')' -> depth-- }
                    at++
                }
                val argument = code.substring(open.range.last + 1, (at - 1).coerceAtLeast(open.range.last + 1))
                if (SAID.containsMatchIn(argument) && !CAPS.containsMatchIn(argument)) {
                    "line ${code.substring(0, open.range.first).count { it == '\n' } + 1}"
                } else null
            }.toList()
        }
    }
}
