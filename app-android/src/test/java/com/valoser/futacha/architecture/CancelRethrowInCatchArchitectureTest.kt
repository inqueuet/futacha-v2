package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A cancellation rethrown inside a catching block (`runCatching`, `mapCatching`, `recoverCatching`) is caught again by
 * that block and becomes a failure: `recoverCatching { if (e is CancellationException) throw e … }` in the image search
 * rethrew nothing. The block that hands a cancel on is `recoverSuspendCatching` (or `mapSuspendCatching`,
 * `runSuspendCatchingPreservingCancellation`). The suspend calls in such blocks are found by the SuspendInRunCatching
 * Lint rule; this finds the rethrow, which is no call.
 */
class CancelRethrowInCatchArchitectureTest {
    @Test fun noCancelIsRethrownInsideACatchingBlock() {
        val found = ProductionCode.files.flatMap { file -> rethrows(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("cancels rethrown inside a catching block", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            searchThreadImage(httpClient, url, target, endpoint)
                .recoverCatching { error ->
                    if (error is kotlin.coroutines.cancellation.CancellationException) throw error
                    throw IllegalStateException(error.message, error)
                }
            runCatching { work() }.recoverCatching { if (it is CancellationException) throw it; null }
        """.trimIndent()
        assertEquals(listOf("recoverCatching", "recoverCatching"), rethrows(earlier))
        val later = """
            searchThreadImage(httpClient, url, target, endpoint).recoverSuspendCatching { error -> throw IllegalStateException(error) }
            try { work() } catch (e: Exception) { if (e is CancellationException) throw e }
        """.trimIndent()
        assertEquals(emptyList<String>(), rethrows(later))
    }

    private companion object {
        private val BLOCK = Regex("""\b(runCatching|mapCatching|recoverCatching)\s*\{""")
        private val RETHROW = Regex("""is\s+(?:[\w.]+\.)?CancellationException\s*\)\s*throw\b""")

        /** The catching blocks of [source] that rethrow a cancellation inside. */
        fun rethrows(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return BLOCK.findAll(code).mapNotNull { m ->
                val open = code.indexOf('{', m.range.first)
                var depth = 0
                var end = open
                while (end < code.length) {
                    when (code[end]) { '{' -> depth++; '}' -> depth-- }
                    if (depth == 0) break
                    end++
                }
                m.groupValues[1].takeIf { RETHROW.containsMatchIn(code.substring(open, end)) }
            }.toList()
        }
    }
}
