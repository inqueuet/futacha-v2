package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A chosen folder belongs to another app, which may never answer. In the file system each call into it runs through a
 * wait with a limit (`providerCall`, `withSafWriteTimeout`): a `runInterruptible` alone waits for ever, since a Binder call
 * does not end with an interrupt. The calls are found by what they are called on, and each must stand inside a limited one.
 */
class ProviderCallLimitArchitectureTest {
    private val call = Regex("""contentResolver\s*\.\s*\w+\s*\(|\.(createFile|createDirectory|renameTo|delete)\s*\(|\bqueryTreeDocumentNow\s*\(|\bqueryTreeRows\s*\(|\bcanWriteTree\s*\(""")
    private val limited = Regex("""\b(providerCall|withSafWriteTimeout|awaitSafProviderCallWithin)\b[^{\n]*\{""")

    /** The non-suspending helpers whose own bodies ask the provider; every call of them is checked above instead. */
    private val helpers = listOf("fun queryTreeDocumentNow(", "fun canWriteTree(", "fun <T> queryTreeRows(")

    /** What is called on a [java.io.File] of the app, not on a document. */
    private val local = Regex("""\b(file|temp|target|tempFile|entry|child|current|from|to|dir|parent)\.(delete|renameTo)\s*\($""")

    private fun spans(code: String, starts: Sequence<Int>): List<IntRange> = starts.map { start ->
        var depth = 0
        var at = code.indexOf('{', start)
        val open = at
        while (at < code.length) {
            when (code[at]) { '{' -> depth++; '}' -> if (--depth == 0) break }
            at++
        }
        open..at
    }.toList()

    private fun unlimited(source: String): List<String> {
        val code = blankCommentsAndStrings(source)
        val inside = spans(code, limited.findAll(code).map { it.range.last }) +
            spans(code, helpers.asSequence().map { code.indexOf(it) }.filter { it >= 0 })
        return call.findAll(code).filterNot { found -> inside.any { found.range.first in it } || isDeclaration(code, found.range.first) }
            .map { code.substring(code.lastIndexOf('\n', it.range.first) + 1, it.range.last + 1).trim() }
            .filterNot { local.containsMatchIn(it) }.toList()
    }

    private fun isDeclaration(code: String, at: Int): Boolean =
        code.substring(code.lastIndexOf('\n', at) + 1, at).trimEnd().let { it.endsWith("fun") || it.endsWith("fun <T>") }

    @Test fun everyCallIntoAChosenFoldersProviderHasALimit() {
        val source = ProductionCode.files.single { it.nameWithExtension == "AndroidFileSystem.kt" }.text
        assertTrue("the provider calls were not found", call.findAll(blankCommentsAndStrings(source)).count() > 10)
        assertEquals("calls into a provider waited for without a limit (use providerCall)", emptyList<String>(), unlimited(source))
    }

    @Test fun theRuleSeesTheEarlierCode() {
        assertEquals(1, unlimited("suspend fun a() { return context.contentResolver.openInputStream(file.uri)?.use { } }").size)
        assertEquals(1, unlimited("suspend fun q(uri: Uri) = runInterruptible { queryTreeDocumentNow(uri) }").size)
        assertEquals(0, unlimited("suspend fun q(uri: Uri) = providerCall { queryTreeDocumentNow(uri) }").size)
    }
}
