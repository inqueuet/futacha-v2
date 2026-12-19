package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A history open is written only with a request the store made when the person asked (`HistoryOpenRequest`): the old
 * optional number let two callers leave it out, so a deletion made after the open was undone by its late write. The
 * request's one kind is private to the store's history operations; Kotlin lets any file of the same package add another
 * kind of a sealed interface, so this test fails one.
 */
class HistoryOpenRequestArchitectureTest {
    private val declaration = Regex("""\b(?:class|object)\s+(\w+)""")
    private val supertype = Regex("""[:,]\s*(?:[\w.]+\.)?HistoryOpenRequest\b""")

    /** The supertypes of the class declared at [start]: its header with the constructor's parameters taken out. */
    private fun supertypes(code: String, start: Int): String {
        val out = StringBuilder()
        var depth = 0
        var i = start
        while (i < code.length) {
            val c = code[i]
            if (depth == 0 && (c == '{' || code.startsWith("\n\n", i))) break
            when (c) {
                '(', '<' -> depth++
                ')', '>' -> depth--
                else -> if (depth == 0) out.append(c)
            }
            i++
        }
        return out.toString()
    }

    @Test fun theStoreAloneMakesARequest() {
        val kinds = ProductionCode.files.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            declaration.findAll(code)
                .filter { supertype.containsMatchIn(supertypes(code, it.range.last + 1)) }
                .map { "${file.name}: ${it.groupValues[1]}" }
                .toList()
        }
        assertEquals(listOf("AppStateHistoryOperationsSupport: AskedHistoryOpen"), kinds)
    }

    @Test fun theCheckFindsAKindDeclaredOverSeveralLines() {
        val code = "private class Made(\n    val at: Long,\n    val r: HistoryOpenRequest,\n) : HistoryOpenRequest\n"
        val notAKind = "class Holder(val r: HistoryOpenRequest) : Other\n"
        assertEquals(true, supertype.containsMatchIn(supertypes(code, declaration.find(code)!!.range.last + 1)))
        assertEquals(false, supertype.containsMatchIn(supertypes(notAKind, declaration.find(notAKind)!!.range.last + 1)))
    }
}
