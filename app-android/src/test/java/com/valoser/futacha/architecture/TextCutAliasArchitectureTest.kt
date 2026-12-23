package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A text is cut only by its shared name (`cutText`, `cutTextMarked`, `cutTextEnd`, `takeCharacters` in TextCut.kt),
 * never through a function of another name that only calls one of them. The checks that keep written text and input
 * fields whole find a cut by its name (WrittenTextCutArchitectureTest, the Lint check CutFieldEdit), and an alias hid
 * it: toshiaki's `takeWithoutSplittingSurrogatePair` cut the name, mail and subject as they were typed and when a draft
 * came back, and passed both. The four aliases (`takeWithoutSplittingSurrogatePair`, `toshiakiTakeChars`,
 * `futaberTakeChars`, `cutForWatch`) are gone; a new one fails here, as does an import of a cut under another name.
 */
class TextCutAliasArchitectureTest {
    private val alias = Regex(
        """\bfun\s+(?:[\w.<>?]+\.)?(\w+)\s*\([^)]*\)\s*(?::\s*[\w.<>?]+\s*)?""" +
            """(?:=\s*|\{\s*return\s+)(?:this\s*\.\s*)?[\w.()]*?\b(?:cutText|cutTextMarked|cutTextEnd|takeCharacters)\s*\([^()]*(?:\([^()]*\)[^()]*)*\)""" +
            // Nothing more is done with the cut: no call or operation after it, on the same line or the next.
            """(?!\s*[.?+\-*/:])"""
    )
    private val renamedImport = Regex("""^import\s+[\w.]+\.(?:cutText|cutTextMarked|cutTextEnd|takeCharacters)\s+as\s+\w+""", RegexOption.MULTILINE)

    private fun found(name: String, code: String): List<String> {
        val blanked = blankCommentsAndStrings(code) + "\n"
        return alias.findAll(blanked).map { "$name: ${it.groupValues[1]}" }.toList() +
            renamedImport.findAll(blanked).map { "$name: import as" }.toList()
    }

    @Test fun aTextIsCutOnlyByTheSharedNames() {
        val all = ProductionCode.files.filter { it.nameWithExtension != "TextCut.kt" }.flatMap { found(it.name, it.text) }
        assertEquals("a function only calls a shared cut: call the cut by its own name", emptyList<String>(), all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        assertEquals(
            listOf("X: takeWithoutSplittingSurrogatePair", "X: cutForWatch", "X: toshiakiTakeChars"),
            found(
                "X",
                """
                internal fun String.takeWithoutSplittingSurrogatePair(maxLength: Int): String = cutText(maxLength)
                internal fun String.cutForWatch(maxChars: Int): String = cutTextMarked(maxChars)
                internal fun String.toshiakiTakeChars(limit: Int): String { return this.cutText(limit) }
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("X: import as"), found("X", "import com.valoser.futacha.shared.util.cutText as take8"))
        // A function that does more than cut is not an alias: its own name says what it is for.
        assertEquals(emptyList<String>(), found("X", "fun clean(value: String): String = value.trim().cutText(20).trim()"))
        assertEquals(emptyList<String>(), found("X", "private fun String.id(): String {\n    return cutText(MAX * 4)\n        .trim()\n}"))
    }
}
