package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every file that shows a body with hidden text (あいもげ, [withAimogeDecorations]) gives its Text the shared semantics
 * ([aimogeHiddenTextSemantics]), as many times as it decorates: the text alone is read as mask characters, and there is
 * no way to reveal it without a finger on the run.
 */
class HiddenTextSemanticsArchitectureTest {
    private val decorates = Regex("""\.withAimogeDecorations\(""")
    private val describes = Regex("""\.aimogeHiddenTextSemantics\(""")

    @Test
    fun everyDecoratedBodyIsDescribedForAScreenReader() {
        // The part itself declares both (an extension's declaration reads as a call here).
        val files = ProductionCode.files.filter { it.text.contains(decorates) && !it.path.endsWith("/ui/board/AimogeBodyDecorations.kt") }
        assertEquals(4, files.size)
        files.forEach { file ->
            val decorated = decorates.findAll(file.text).count()
            val described = describes.findAll(file.text).count()
            assertTrue("${file.path}: $decorated decorated bodies, $described described", described >= decorated)
        }
    }
}
