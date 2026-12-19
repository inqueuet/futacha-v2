package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A drag taken over by another gesture (`onDragCancel`) never commits what it changed: it goes back to where it began.
 * The video editor committed an interrupted drag (a box moved or a contour painted half way stayed in the edit and its
 * undo history) while the image editor dropped it; the person did not finish that change.
 */
class DragCancelArchitectureTest {
    @Test fun aCancelledDragCommitsNothing() {
        val cancels = ProductionCode.files.flatMap { file -> cancelBodies(blankCommentsAndStrings(file.text)).map { file.nameWithExtension to it } }
        assertTrue("the editors' cancels are seen", cancels.map { it.first }.containsAll(listOf("VideoEditorDialog.kt", "ImageEditorDialog.kt")))
        val committing = cancels.filter { (_, body) -> COMMITS.containsMatchIn(body) }.map { (name, body) -> "$name: ${body.trim()}" }
        assertEquals("drag cancels that commit", emptyList<String>(), committing)
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        assertEquals(listOf(" commit() "), cancelBodies("detectDragGestures(onDragCancel = { commit() }, onDragEnd = { x() })"))
        assertTrue(COMMITS.containsMatchIn(" history.commit() "))
        assertTrue(!COMMITS.containsMatchIn(" history.cancelGesture() "))
    }

    private val COMMITS = Regex("""\b(commit|onCommit)\s*\(""")

    /** The body of each `onDragCancel = { … }` lambda. */
    private fun cancelBodies(code: String): List<String> = Regex("""onDragCancel\s*=\s*\{""").findAll(code).map { match ->
        var depth = 1
        var at = match.range.last + 1
        while (at < code.length && depth > 0) {
            when (code[at]) { '{' -> depth++; '}' -> depth-- }
            at++
        }
        code.substring(match.range.last + 1, at - 1)
    }.toList()
}
