package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An OkHttp response is handed, the moment it is taken, to what closes it on every failure: the next statement returns
 * it, is a `try` (whose `finally` or `catch` closes it), or gives it to `closingOnFailure { }` or `use { }`. The hop
 * interceptor saved the cookies between taking a response and its `try`, and a save that failed left the response and
 * its connection open; the main HTTP part built its view and its cancel handler there too.
 */
class ResponseClosingArchitectureTest {
    @Test fun aResponseIsHandedAtOnceToWhatClosesIt() {
        val taken = ProductionCode.files.sumOf { TAKES.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("responses taken were found: $taken", taken >= 3)
        val found = ProductionCode.files.flatMap { file -> unguarded(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("responses taken with work before what closes them", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun intercept(chain: Interceptor.Chain): Response {
                while (true) {
                    val response = sendWithRetry(chain, request)
                    firstAttempt = 0
                    storeCookies(response, transaction)
                    val next = try { nextHop(request, response) } catch (e: Throwable) { response.close(); throw e }
                }
            }
            suspend fun execute(): T {
                var response: Response
                while (true) {
                    try {
                        response = call.executeAsync()
                        break
                    } catch (pending: HopRetryPendingException) { delay(1) }
                }
                val view = OkHttpResponseView(response)
                try { return block(view) } finally { response.close() }
            }
            fun fine(chain: Interceptor.Chain): Response {
                val response = chain.proceed(chain.request())
                return response.newBuilder().build()
            }
        """.trimIndent()
        assertEquals(2, unguarded(earlier).size)
    }

    private companion object {
        /** A statement that takes a response. */
        val TAKES = Regex(
            // OkHttp's: a chain's proceed with its request (Coil's proceed() takes none), a call's execute() or executeAsync().
            """\b(?:val\s+)?(\w+)\s*=\s*(?:chain\.proceed\((?!\))|sendWithRetry\(|proceedWithin\(|\w+\.executeAsync\(\)|\w+\.execute\(\))""",
        )
        private val NULL_VAR = Regex("""^var\s+\w+(?:\s*:\s*[\w.<>?]+)?\s*=\s*null\s*""")

        fun unguarded(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return TAKES.findAll(code).mapNotNull { take ->
                val name = take.groupValues[1]
                val open = take.value.count { it == '(' } - take.value.count { it == ')' }
                val next = code.substring(statementEnd(code, take.range.last + 1, open)).trimStart()
                val guarded = when {
                    next.startsWith("break") -> afterLoop(code, take.range.first).let { after ->
                        NULL_VAR.replace(after.trimStart(), "").trimStart().startsWith("try")
                    }
                    else -> guardStarts(next, name)
                }
                if (guarded) null else "$name at line ${code.substring(0, take.range.first).count { it == '\n' } + 1}"
            }.toList()
        }

        private fun guardStarts(next: String, name: String): Boolean {
            // The guard's answer may be kept: `val next = response.closingOnFailure { ... }`.
            val guard = next.replaceFirst(Regex("""^(?:val|var)\s+\w+\s*=\s*"""), "")
            return next.startsWith("return") || next.startsWith("try") || guard.startsWith("$name.closingOnFailure") ||
                guard.startsWith("$name.use")
        }

        /** Where the statement goes on from [from], [open] parentheses still open, ends: all closed, at the line's end. */
        private fun statementEnd(code: String, from: Int, open: Int): Int {
            var depth = open
            var at = from
            while (at < code.length && depth > 0) {
                when (code[at]) {
                    '(', '{' -> depth++
                    ')', '}' -> depth--
                }
                at++
            }
            // A trailing lambda or a chained call on the next lines belongs to the statement.
            while (true) {
                val rest = code.substring(at)
                val trimmed = rest.trimStart()
                if (trimmed.startsWith("{") || trimmed.startsWith(".") || trimmed.startsWith("?.")) {
                    at += rest.length - trimmed.length + 1
                    var inner = if (trimmed.startsWith("{")) 1 else 0
                    while (at < code.length && (inner > 0 || code[at] !in "\n;")) {
                        when (code[at]) {
                            '(', '{' -> inner++
                            ')', '}' -> inner--
                        }
                        at++
                    }
                } else return at
            }
        }

        /** The code after the `while (true)` loop around [at]. */
        private fun afterLoop(code: String, at: Int): String {
            val loop = code.lastIndexOf("while (true) {", at)
            if (loop < 0) return ""
            var depth = 0
            var index = code.indexOf('{', loop)
            while (index < code.length) {
                when (code[index]) {
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) return code.substring(index + 1) }
                }
                index++
            }
            return ""
        }
    }
}
