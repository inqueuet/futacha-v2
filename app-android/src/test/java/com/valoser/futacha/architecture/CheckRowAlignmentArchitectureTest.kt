package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A row holding a check box, a radio button or a switch says how its parts line up. A `Row` puts them at the top unless
 * told, and the control is taller than its words (48 dp to press), so the words stood above the box.
 */
class CheckRowAlignmentArchitectureTest {
    private val row = Regex("""(?<![\w.])Row\s*([({])""")
    private val control = Regex("""(?<![\w.])(?:Checkbox|TriStateCheckbox|RadioButton|Switch)\(""")

    /** The lines of the rows that hold a control of their own (not one in a row or column inside) and do not say. */
    private fun unsaid(source: String): List<Int> {
        val code = blankCommentsAndStrings(source)
        return row.findAll(code).mapNotNull { match ->
            var at = match.range.last
            var arguments = ""
            if (code[at] == '(') {
                val end = closing(code, at, '(', ')')
                arguments = code.substring(at, end)
                at = code.indexOfFirstFrom(end + 1) { !it.isWhitespace() }
                if (code.getOrNull(at) != '{') return@mapNotNull null
            }
            val body = code.substring(at + 1, closing(code, at, '{', '}'))
            val own = Regex("""(?<![\w.])(?:Row|Column|Box|FlowRow)\s*(?:\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\))?\s*\{""").find(body)
                ?.let { body.substring(0, it.range.first) } ?: body
            val holds = control.containsMatchIn(own) || Regex("""\bSwitch\(""").containsMatchIn(body) && "weight(" in body && "Row" !in body
            if (holds && "verticalAlignment" !in arguments) code.substring(0, match.range.first).count { it == '\n' } + 1 else null
        }.toList()
    }

    private fun closing(code: String, open: Int, left: Char, right: Char): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == left) depth++
            if (code[i] == right && --depth == 0) return i
        }
        return code.length
    }

    private inline fun String.indexOfFirstFrom(start: Int, test: (Char) -> Boolean): Int {
        for (i in start until length) if (test(this[i])) return i
        return length
    }

    @Test fun aRowWithACheckSaysHowItsPartsLineUp() {
        val rows = ProductionCode.files.flatMap { file -> unsaid(file.text).map { "${file.nameWithExtension}:$it" } }
        assertEquals(emptyList<String>(), rows)
        assertTrue(ProductionCode.files.count { control.containsMatchIn(it.text) } > 20)
    }

    @Test fun theCheckFindsTheEarlierRows() {
        assertEquals(listOf(1), unsaid("Row {\n Checkbox(follow, onFollowChange)\n Text(\"追従\")\n}"))
        assertEquals(listOf(1), unsaid("Row(Modifier.toggleable(on, onValueChange = { on = it })) { Checkbox(on, null); Text(\"a\") }"))
        assertEquals(listOf(1), unsaid("Row(Modifier.fillMaxWidth()) { Column(Modifier.weight(1f)) { Text(\"a\") }\n Switch(on, {}) }"))
        assertEquals(emptyList<Int>(), unsaid("Row(verticalAlignment = Alignment.Top) { RadioButton(on, {}) }\nRow { Text(\"a\") }"))
        assertEquals(emptyList<Int>(), unsaid("Row {\n Column { Row(verticalAlignment = Alignment.Top) { Switch(on, {}) } }\n}"))
    }
}
