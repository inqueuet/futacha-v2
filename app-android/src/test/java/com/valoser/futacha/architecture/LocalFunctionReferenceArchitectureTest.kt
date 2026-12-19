package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Compose compiler remembers a reference to a function across compositions, and for a function declared inside the
 * composable it does so without looking at what the function captured: `::close`, `onClick = ::ask` or
 * `rememberUpdatedState(::paint)` keeps calling the function of the first composition, with the parameters and values
 * that composition had (a holder of the editor's paint function kept painting after the eraser was chosen; a button kept
 * the first screen's arguments). A lambda that calls the function is remembered by what it captures and stays current
 * (`LocalFunctionReferenceFreshnessTest` in shared shows both).
 *
 * So inside a `@Composable` function, a function declared in it is never taken by reference: it is called from a lambda
 * (`onClick = { ask() }`, `rememberUpdatedState { from: EditPoint, to: EditPoint -> paint(from, to) }`). A reference to a
 * top-level or member function captures nothing and may stay.
 */
class LocalFunctionReferenceArchitectureTest {
    @Test fun aComposableNeverTakesItsOwnFunctionsByReference() {
        val found = ProductionCode.files.filter { "@Composable" in it.text }.flatMap { file ->
            references(file.text).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("call these from a lambda: $found", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierEditorHolder() {
        val earlier = """
            @Composable
            fun Editor(tool: Tool, onDone: () -> Unit) {
                fun paint(from: Point, to: Point) { history.paint(from, to, tool) }
                fun close() { onDone() }
                val latestPaint by rememberUpdatedState(::paint)
                TextButton(onClick = ::close) { }
                val keys = rows.map(::rowKey)
            }
        """.trimIndent()
        assertEquals(listOf("5 paint", "6 close"), references(earlier))
        val fixed = """
            @Composable
            fun Editor(tool: Tool, onDone: () -> Unit) {
                fun paint(from: Point, to: Point) { history.paint(from, to, tool) }
                fun close() { onDone() }
                val latestPaint by rememberUpdatedState { from: Point, to: Point -> paint(from, to) }
                TextButton(onClick = { close() }) { }
                val keys = rows.map(::rowKey)
                val other = model::close
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), references(fixed))
    }

    /** "line name" for each reference, in a composable of [text], to a function declared inside that composable. */
    private fun references(text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        return Regex("""@Composable\s+(?:(?:private|internal|public|inline|override)\s+)*fun\s+(?:<[^>]*>\s*)?[\w.]+\s*\(""")
            .findAll(code).flatMap { header ->
                val parametersEnd = matching(code, header.range.last, '(', ')')
                var open = parametersEnd
                while (open in code.indices && code[open] != '{' && code[open] != '=') open++
                if (open !in code.indices || code[open] != '{') return@flatMap emptySequence()
                val body = code.substring(open, matching(code, open, '{', '}'))
                val local = Regex("""(?<![\w.])fun\s+(\w+)\s*\(""").findAll(body).map { it.groupValues[1] }.toSet()
                Regex("""(?<![\w.)\]>])::(\w+)\b""").findAll(body).filter { it.groupValues[1] in local }.map {
                    "${code.substring(0, open + it.range.first).count { c -> c == '\n' } + 1} ${it.groupValues[1]}"
                }
            }.distinct().toList()
    }

    private fun matching(code: String, from: Int, open: Char, close: Char): Int {
        var depth = 0
        for (index in from until code.length) {
            when (code[index]) {
                open -> depth++
                close -> if (--depth == 0) return index
            }
        }
        return code.length
    }
}
