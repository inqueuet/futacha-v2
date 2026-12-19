package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A canvas edited by dragging also offers its edits without touch (custom actions a screen reader or a switch reaches):
 * the image and video editors' regions could be chosen, moved and sized only by touch. A canvas listed below says why it
 * needs none.
 */
class TouchCanvasAlternativeArchitectureTest {
    /** File → why its dragged canvas has no actions of its own. */
    private val withoutActions = emptyMap<String, String>()

    @Test fun aDraggedCanvasHasActionsWithoutTouch() {
        val dragged = ProductionCode.files.flatMap { file ->
            canvasArguments(blankCommentsAndStrings(file.text)).filter { "detectDragGestures" in it }.map { file.nameWithExtension to it }
        }
        assertTrue("the editors and the colour picker are seen",
            dragged.map { it.first }.containsAll(listOf("ImageEditorDialog.kt", "VideoEditorDialog.kt", "FtutterColorPicker.kt")))
        val missing = dragged.filter { (name, args) -> "customActions" !in args && name !in withoutActions }.map { it.first }
        assertEquals("dragged canvases with no actions without touch", emptyList<String>(), missing)
        assertEquals("listed files with no dragged canvas", emptySet<String>(), withoutActions.keys - dragged.map { it.first }.toSet())
    }

    @Test fun theCheckReadsACanvasesArguments() {
        assertEquals(listOf("Modifier.pointerInput(x) { detectDragGestures { } }"),
            canvasArguments("Canvas(Modifier.pointerInput(x) { detectDragGestures { } }) { drawRect() }"))
    }

    /** The argument list of each `Canvas(…)` call, up to its closing parenthesis. */
    private fun canvasArguments(code: String): List<String> = Regex("""\bCanvas\(""").findAll(code).map { match ->
        var depth = 1
        var at = match.range.last + 1
        while (at < code.length && depth > 0) {
            when (code[at]) { '(' -> depth++; ')' -> depth-- }
            at++
        }
        code.substring(match.range.last + 1, at - 1)
    }.toList()
}
