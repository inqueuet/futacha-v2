package com.valoser.futacha.architecture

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
        ProductionCode.files.functions()
    }

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("Konsist reads both modules (${functions.size} functions)", functions.size > 5000)
    }

    @Test fun aResultFunctionDoesItsFailingWorkInsideItsCatch() {
        // Both forms of body: a function written with `=` was not looked at, and three of them threw before their catch.
        val found = functions.filter { it.returnType?.text?.startsWith("Result<") == true }
            .mapNotNull { function ->
                val given = function.parameters.filter { "->" in it.type.text }.map { it.name }
                unguardedCalls(blankCommentsAndStrings(function.text), given, expressionBody = !function.hasBlockBody)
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
        val files = ProductionCode.files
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
        // Written with `=`: work before the catch, and work inside it.
        val earlierExpression = "suspend fun read(decodes: (ByteArray) -> Boolean): Result<Boolean> = withContext(io) { Result.success(decodes(bytes)) }"
        assertEquals(listOf("withContext(", "decodes("), unguardedCalls(earlierExpression, listOf("decodes"), expressionBody = true))
        val nowExpression = "suspend fun read(decodes: (ByteArray) -> Boolean): Result<Boolean> = runSuspendCatchingPreservingCancellation { withContext(io) { decodes(bytes) } }"
        assertEquals(emptyList<String>(), unguardedCalls(nowExpression, listOf("decodes"), expressionBody = true))
        val switchThenCatch = "suspend fun read(): Result<Int> = withContext(io) { runCatching { decode() } }"
        assertEquals(emptyList<String>(), unguardedCalls(switchThenCatch, emptyList(), expressionBody = true))
        val switchThenWork = "suspend fun read(): Result<Int> = withContext(io) { val x = decode(); runCatching { x } }"
        assertEquals(listOf("withContext("), unguardedCalls(switchThenWork, emptyList(), expressionBody = true))
        // The location strip as it was: the switch written with its package.
        val qualified = "suspend fun strip(image: ImageData): Result<ImageData> = check(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { stripOnly(image) })"
        assertEquals(listOf("withContext("), unguardedCalls(qualified, emptyList(), expressionBody = true))
        // On a WorkQueue: the queue gives the work's failure as a failed Result; work before it is still seen.
        val onAQueue = "suspend fun issue(): Result<Int> = queue.run(WorkQueue.CallerCancel.FreeAtOnce) { keep(read()) }"
        assertEquals(emptyList<String>(), unguardedCalls(onAQueue, emptyList(), expressionBody = true))
        val beforeTheQueue = "suspend fun issue(): Result<Int> { val x = read(); return queue.run(FreeAtOnce) { keep(x) } }"
        assertEquals(listOf("read("), unguardedCalls(beforeTheQueue, listOf("read")))
    }

    companion object {
        /** `try`, a `...Catching...` call, or a WorkQueue's `run` (it gives the work's failure as a failed Result). */
        private val catching = Regex("""\btry\s*\{|\b\w*[Cc]atching\w*\s*[({]|\b\w*[Qq]ueue\.run\s*(?:\((?:[^()]|\([^()]*\))*\)\s*)?\{""")

        /**
         * The calls in [code]'s body before its first catching construct that can throw. A body written with `=`
         * ([expressionBody]) is everything after the `=` that follows the parameters.
         */
        fun unguardedCalls(written: String, given: List<String>, expressionBody: Boolean = false): List<String> {
            // A switch written with its package (`kotlinx.coroutines.withContext(`) is the same switch: it went unseen.
            val code = written.replace("kotlinx.coroutines.", "")
            val parametersEnd = closingParenthesis(code, code.indexOf('(', maxOf(0, code.indexOf("fun "))))
            if (parametersEnd < 0) return emptyList()
            val bodyStart = if (expressionBody) {
                Regex("""(?<![=!<>])=(?![=>])""").find(code, parametersEnd)?.range?.first ?: return emptyList()
            } else {
                code.indexOf('{', parametersEnd).takeIf { it >= 0 } ?: return emptyList()
            }
            val body = code.substring(bodyStart + 1)
            var before = (catching.find(body)?.let { body.substring(0, it.range.first) } ?: body).trimEnd()
            // A switch of threads whose block calls nothing before the catch does no work outside it (`= withContext(io)
            // { runCatching { ... } }`, or a `var` first): only the switch itself, which throws nothing but a cancel.
            while (true) {
                val wrapper = Regex("""withContext\((?:[^()]|\([^()]*\))*\)\s*\{[^(){}]*$""").find(before) ?: break
                before = before.substring(0, wrapper.range.first).trimEnd()
            }
            val calls = listOf("withContext(") + given.map { "$it(" }
            return calls.filter { call -> Regex("""(?<![\w.])${Regex.escape(call)}""").containsMatchIn(before) }
        }

        private fun closingParenthesis(code: String, open: Int): Int {
            if (open < 0) return -1
            var depth = 0
            for (i in open until code.length) {
                when (code[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return i
                }
            }
            return -1
        }
    }
}
