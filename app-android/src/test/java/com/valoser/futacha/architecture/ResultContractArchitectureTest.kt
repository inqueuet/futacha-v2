package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.ext.list.functions
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A function that answers with a `Result` gives its failures as a failed `Result`, never as a throw (a cancellation is
 * the one thing that goes on). Its callers handle `onFailure` only, so a throw from work done before the function's own
 * catch went past them: the futaber wallpaper decoded the picture outside its `try`, and a decoder that threw reached
 * the screen's coroutine unhandled. Before the first catching construct of such a function's body, it may neither
 * switch threads (`withContext`, where the heavy, failing work is) nor call a function it was given.
 */
class ResultContractArchitectureTest {
    private val functions by lazy {
        (Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files +
            Konsist.scopeFromProduction(moduleName = "app-android", sourceSetName = "main").files).functions()
    }

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("Konsist reads both modules (${functions.size} functions)", functions.size > 5000)
    }

    @Test fun aResultFunctionDoesItsFailingWorkInsideItsCatch() {
        val found = functions.filter { it.hasBlockBody && it.returnType?.text?.startsWith("Result<") == true }
            .mapNotNull { function ->
                val given = function.parameters.filter { "->" in it.type.text }.map { it.name }
                unguardedCalls(blankCommentsAndStrings(function.text), given)
                    .takeIf { it.isNotEmpty() }
                    ?.let { "${function.containingFile.nameWithExtension}:${function.name} $it" }
            }
        assertEquals("Result functions that can throw before their catch", emptyList<String>(), found)
    }

    /**
     * Every answer given as a `Result` is read: the compiler's check of unused results (`-Xreturn-value-checker=check`)
     * looks only at files and classes marked `@MustUseReturnValues`, so every file that declares a function answering
     * with a `Result` is marked. The wallpaper's 「選択なし」 dropped its failure unseen in an unmarked file (59 files were
     * unmarked; marking them found 38 dropped results). A result ignored on purpose says why (`val _ =` with a comment,
     * or `@IgnorableReturnValue` with one on the declaration).
     */
    @Test fun everyFileWithAResultFunctionHasItsResultsRead() {
        val files = Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files +
            Konsist.scopeFromProduction(moduleName = "app-android", sourceSetName = "main").files
        val unmarked = files.filter { file ->
            file.functions(includeNested = true, includeLocal = false).any { it.returnType?.text?.startsWith("Result<") == true } &&
                "MustUseReturnValues" !in file.text
        }.map { it.nameWithExtension }
        assertEquals("files with Result functions not marked @file:MustUseReturnValues", emptyList<String>(), unmarked)
    }

    /** The rule finds what it is for: the wallpaper save as it was. */
    @Test fun theRuleFindsTheWorkBeforeTheCatch() {
        val earlier = """
            suspend fun save(bytes: ByteArray, decodes: (ByteArray) -> Boolean): Result<String> {
                if (bytes.isEmpty()) return Result.failure(IllegalArgumentException())
                val readable = withContext(parsing) { decodes(bytes) }
                return try { Result.success("a") } catch (failure: Throwable) { Result.failure(failure) }
            }
        """.trimIndent()
        assertEquals(listOf("withContext(", "decodes("), unguardedCalls(earlier, listOf("decodes")))
        val now = """
            suspend fun save(bytes: ByteArray, decodes: (ByteArray) -> Boolean): Result<String> {
                if (bytes.isEmpty()) return Result.failure(IllegalArgumentException())
                return runSuspendCatchingPreservingCancellation { withContext(parsing) { decodes(bytes) } }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), unguardedCalls(now, listOf("decodes")))
    }

    companion object {
        private val catching = Regex("""\btry\s*\{|\b\w*[Cc]atching\w*\s*[({]""")

        /** The calls in [code]'s body before its first catching construct that can throw. */
        fun unguardedCalls(code: String, given: List<String>): List<String> {
            val bodyStart = code.indexOf('{', code.indexOf(')'))
            if (bodyStart < 0) return emptyList()
            val body = code.substring(bodyStart + 1)
            val before = catching.find(body)?.let { body.substring(0, it.range.first) } ?: body
            val calls = listOf("withContext(") + given.map { "$it(" }
            return calls.filter { call -> Regex("""(?<![\w.])${Regex.escape(call)}""").containsMatchIn(before) }
        }
    }
}
