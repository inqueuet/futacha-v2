package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An image painter keeps its previous state for a moment after its request changes, so an effect that steps to the next
 * candidate saw the old error again and skipped a candidate never tried (in eco mode the catalog went from /cat/ straight
 * to the full-size original; the history painter passed over a saved thumbnail). Every read of a painter error goes
 * through `failureOf(shown)`, which answers only for the request being shown:
 * - no `.result.throwable` read of a painter state outside `PainterFailure.kt` (a success's own request may be read);
 * - no `State.Error` test inside a `LaunchedEffect` (an effect is where a step is made; it reads `failureOf`).
 * A request listener's own `onError = { _, result -> }` is for its own request and is not a painter state.
 */
class PainterFailureArchitectureTest {
    private val resultRead = Regex("""\.result\??\.throwable\b""")
    private val errorTest = Regex("""\bState\.Error\b""")

    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return i + 1 } }
        }
        return text.length
    }

    private fun found(name: String, code: String): List<String> {
        if (name == "PainterFailure") return emptyList()
        fun line(at: Int) = code.substring(0, at).count { it == '\n' } + 1
        val reads = resultRead.findAll(code).map { "$name:${line(it.range.first)} ${it.value}" }
        val inEffects = Regex("""\bLaunchedEffect\s*\([^)]*\)\s*\{""").findAll(code).flatMap { effect ->
            val open = effect.range.last
            val body = code.substring(open, closing(code, open))
            errorTest.findAll(body).map { "$name:${line(open + it.range.first)} State.Error in an effect" }
        }
        return (reads + inEffects).distinct().toList()
    }

    @Test fun everyPainterErrorIsReadForTheRequestShown() {
        val all = ProductionCode.files.filter { it.extension == "kt" }.flatMap { found(it.name, blankCommentsAndStrings(it.text)) }
        assertEquals("painter errors read without failureOf(shown): use it", emptyList<String>(), all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        fun check(text: String) = found("X.kt", blankCommentsAndStrings(text)).map { it.substringAfter(' ') }
        // The catalog preview and the history painter as they were.
        assertEquals(listOf(".result?.throwable"), check("val failure = (imageState as? AsyncImagePainter.State.Error)?.result?.throwable"))
        assertEquals(listOf(".result.throwable", "State.Error in an effect"), check("""
            LaunchedEffect(image.state, candidate) {
                when (val state = image.state) {
                    is AsyncImagePainter.State.Error -> if (isMissingImage(state.result.throwable)) index += 1
                    else -> Unit
                }
            }
        """))
        // Allowed: a request listener's own result, and failureOf.
        assertEquals(emptyList<String>(), check("""
            ImageRequest.Builder(context).listener(onError = { _, result -> failed = result.throwable })
            LaunchedEffect(state) { if (state.failureOf(request) != null) index += 1 }
        """))
    }
}
