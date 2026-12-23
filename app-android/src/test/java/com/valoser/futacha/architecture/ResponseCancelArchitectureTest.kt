package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A reader of a response ends it early with `cancel()` (the call cancelled: safe from any thread, a blocked read fails at
 * once), never by closing its body. The board API's reader and the chunk reader closed the body from the caller's thread
 * (the main one at times, where a TLS close may write) while another thread was blocked reading it. The body is closed
 * only by the HTTP part that opened it, on IO.
 */
class ResponseCancelArchitectureTest {
    @Test fun aResponseIsEndedEarlyByCancelNotByClosingItsBody() {
        val readers = ProductionCode.files.filter { "HttpResponseView" in it.text && it.nameWithExtension != "OkHttpFutachaHttp.kt" }
        assertTrue("the readers of a response were found: ${readers.size}", readers.size >= 5)
        val found = readers.flatMap { file -> bodyCloses(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("bodies of a response closed by a reader", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            private class ViewBodyReader(private val response: HttpResponseView) : BoundedBodyReader {
                private fun close() { val _ = runCatching { source.close() } }
            }
            fun HttpResponseView.cancelBody() {
                val _ = runCatching { body.close() }
            }
        """.trimIndent()
        assertEquals(2, bodyCloses(earlier).size)
    }

    private companion object {
        private val CLOSE = Regex("""\b(?:source|body|src)\s*\.\s*close\s*\(""")

        fun bodyCloses(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return CLOSE.findAll(code).map { "line ${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }.toList()
        }
    }
}
