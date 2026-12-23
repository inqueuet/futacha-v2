package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A gesture's block (`pointerInput { }`) runs whenever a finger moves, whatever else changed meanwhile: an undo during a
 * drag emptied the strokes the drag extended, and a pane resized to 0 made the fractions NaN. So in it:
 *
 * - no collection access that throws when empty (`first()`, `last()`, `single()`, `reduce`, `max()`, `min()`): the
 *   image editor's drag took `strokes.last()` after an undo had removed it, and the app ended;
 * - no division by the pane's own size (`/ size.width`, `/ size.height`): use `pointerFraction`, which answers null
 *   while the pane has no area. The video editor's mosaic took NaN and could no longer be drawn or moved.
 */
class GestureMathArchitectureTest {
    @Test fun aGestureNeitherThrowsOnEmptyNorDividesByItsSize() {
        val blocks = ProductionCode.files.sumOf { gestureBlocks(blankCommentsAndStrings(it.text)).size }
        assertTrue("the gesture blocks were found: $blocks", blocks >= 20)
        val found = ProductionCode.files.flatMap { file -> unsafe(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("unsafe math in gesture blocks", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            Modifier.pointerInput(history) {
                detectDragGestures { change, drag ->
                    if (painting) history.preview { d ->
                        val last = d.strokes.last()
                        d.copy(strokes = d.strokes.dropLast(1) + last)
                    }
                }
            }.pointerInput(selected) {
                detectTapGestures { position -> val point = Offset(position.x / size.width, position.y / size.height) }
            }
        """.trimIndent()
        assertEquals(listOf(".last()", "/ size.width", "/ size.height"), unsafe(earlier))
        val later = """
            Modifier.pointerInput(history) {
                detectDragGestures { change, drag ->
                    val last = d.strokes.lastOrNull() ?: return@detectDragGestures
                    val point = pointerFraction(change.position.x, change.position.y, size) ?: return@detectDragGestures
                    val wide = kotlin.math.max(1f, drag.x)
                }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), unsafe(later))
    }

    private companion object {
        private val THROWING = Regex("""\.(?:first|last|single|max|min)\(\)|\.(?:first|last|single|reduce)\s*\{|\.reduce\(""")
        private val BY_SIZE = Regex("""/\s*size\.(?:width|height)\b""")

        fun unsafe(source: String): List<String> =
            gestureBlocks(blankCommentsAndStrings(source)).flatMap { body ->
                (THROWING.findAll(body) + BY_SIZE.findAll(body)).sortedBy { it.range.first }.map { it.value.trimEnd('{', ' ') }
            }

        /** The bodies of the `pointerInput(…) { }` blocks of [code]. */
        fun gestureBlocks(code: String): List<String> = Regex("""\bpointerInput\s*\(""").findAll(code).mapNotNull { call ->
            var at = call.range.last
            var depth = 0
            while (at < code.length) {
                when (code[at]) { '(' -> depth++; ')' -> depth-- }
                if (depth == 0) break
                at++
            }
            val open = code.indexOf('{', at).takeIf { it >= 0 && code.substring(at + 1, it).isBlank() } ?: return@mapNotNull null
            depth = 0
            var end = open
            while (end < code.length) {
                when (code[end]) { '{' -> depth++; '}' -> depth-- }
                if (depth == 0) break
                end++
            }
            code.substring(open, end)
        }.toList()
    }
}
