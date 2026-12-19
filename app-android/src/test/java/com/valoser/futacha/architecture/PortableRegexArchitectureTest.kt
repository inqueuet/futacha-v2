package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A regular expression means on the device what it means in the unit tests. The shorthand classes (`\s \S \d \D \w \W
 * \b \B`), the POSIX names (`\p{Alpha}`, `\p{Space}`...) and an inline `(?i)` without `u` mean ASCII on the JVM and
 * Unicode on the device (ICU), so a test passed what the device did otherwise: a URL right after a kanji was not hidden
 * in the stored log, and a search split an ideographic space only on the device. Written instead: `\p{IsWhite_Space}`,
 * `\p{Nd}`, the word class spelled out, an ASCII edge `(?<![A-Za-z0-9_])`, `(?iu)`. Each means the same on both
 * (`RegexPlatformInstrumentedTest`, `PortableRegexClassesTest`). Every string literal of the production code is read,
 * as a regular expression is often a plain string passed on.
 */
class PortableRegexArchitectureTest {
    @Test fun noRegularExpressionMeansOneThingInTheTestsAndAnotherOnTheDevice() {
        val breaking = ProductionCode.files.flatMap { file ->
            stringLiterals(file.text).flatMap(::breaches).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("regular expressions that differ between the JVM and the device", emptyList<String>(), breaking)
        assertTrue("the literals are read", ProductionCode.files.sumOf { stringLiterals(it.text).size } > 1000)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            private val a = Regex("\\s+")
            private val b = Regex(""${'"'}\b([A-Za-z]+)://[^\s]*""${'"'})
            private val c = "(?is)<a\\b[^>]*>"
            private val d = Regex("[\\w-]+\\d{2}")
            private val e = Regex("\\p{Alpha}+")
        """
        assertEquals(
            listOf("\\s", "\\b", "\\s", "(?is)", "\\b", "\\w", "\\d", "\\p{Alpha}"),
            stringLiterals(earlier).flatMap(::breaches)
        )
        val now = """
            private val a = Regex("\\p{IsWhite_Space}+\\\\s\\.")
            private val b = Regex(""${'"'}(?<![A-Za-z0-9_])([A-Za-z]+)://[^\p{IsWhite_Space}]*\\d""${'"'})
            private val c = "(?ius)<a(?![A-Za-z0-9_])[^>]*>"
            private val f = "\\\"" + '\\' + "\n\t${'$'}{x("\\p{Nd}")}"
            // Regex("\\s") in a comment
        """
        assertEquals(emptyList<String>(), stringLiterals(now).flatMap(::breaches))
    }

    /** The regex text of each literal: a regular literal with its Kotlin escapes read, a raw one as it is. */
    private fun stringLiterals(code: String): List<String> {
        val found = mutableListOf<String>()
        var i = 0
        fun literal(start: Int): Int {
            val raw = code.startsWith("\"\"\"", start)
            var at = start + if (raw) 3 else 1
            val text = StringBuilder()
            while (at < code.length) {
                if (raw && code.startsWith("\"\"\"", at)) {
                    while (code.startsWith("\"\"\"\"", at)) { text.append('"'); at++ }
                    found += text.toString(); return at + 3
                }
                if (!raw && code[at] == '"') { found += text.toString(); return at + 1 }
                if (!raw && code[at] == '\\') {
                    val next = code[at + 1]
                    if (next == 'u') { text.append(code.substring(at + 2, at + 6).toInt(16).toChar()); at += 6; continue }
                    text.append(when (next) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; 'b' -> '\b'; else -> next }); at += 2; continue
                }
                if (code.startsWith("\${", at)) {
                    // A template: its code may hold literals of its own; the template ends the text before it.
                    found += text.toString(); text.clear()
                    var depth = 1
                    at += 2
                    while (at < code.length && depth > 0) {
                        when {
                            code[at] == '"' -> { at = literal(at); continue }
                            code[at] == '{' -> depth++
                            code[at] == '}' -> depth--
                        }
                        at++
                    }
                    continue
                }
                text.append(code[at]); at++
            }
            return at
        }
        while (i < code.length) {
            when {
                code.startsWith("//", i) -> i = code.indexOf('\n', i).let { if (it < 0) code.length else it }
                code.startsWith("/*", i) -> i = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
                code[i] == '\'' -> {
                    var at = i + 1
                    at += if (code[at] == '\\') 2 else 1
                    while (at < code.length && code[at] != '\'') at++
                    i = at + 1
                }
                code[i] == '"' -> i = literal(i)
                else -> i++
            }
        }
        return found
    }

    private fun breaches(regex: String): List<String> {
        val found = mutableListOf<String>()
        var at = 0
        while (at < regex.length) {
            if (regex[at] == '\\' && at + 1 < regex.length) {
                val next = regex[at + 1]
                if (next in SHORTHAND) found += "\\$next"
                if (next == 'p' || next == 'P') POSIX.matchAt(regex, at)?.let { found += it.value }
                at += 2
                continue
            }
            INLINE_FLAGS.matchAt(regex, at)?.let { flags ->
                val on = flags.groupValues[1].substringBefore('-')
                if ('i' in on && 'u' !in on) found += flags.value
            }
            at++
        }
        return found
    }

    private companion object {
        const val SHORTHAND = "sSdDwWbB"
        val POSIX = Regex("""\\[pP]\{(?:Is)?(?:Lower|Upper|ASCII|Alpha|Digit|Alnum|Punct|Graph|Print|Blank|Cntrl|XDigit|Space)\}""")
        val INLINE_FLAGS = Regex("""\(\?([imsxdu-]+)[):]""")
    }
}
