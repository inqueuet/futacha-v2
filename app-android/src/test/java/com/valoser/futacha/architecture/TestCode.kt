package com.valoser.futacha.architecture

import java.io.File

/** One function of a test file: [body] with comments and the text of strings blanked, from `fun` to its end. */
internal data class TestFunction(val name: String, val annotations: String, val line: Int, val body: String) {
    val isTest get() = Regex("""@(?:org\.junit\.|kotlin\.test\.)?Test\b""").containsMatchIn(annotations)
}

/** The code of the tests, read for the rules about the tests themselves. The folders come from the modules, as in [ProductionCode]. */
internal object TestCode {
    val root: File by lazy { listOf(File("CLAUDE.md"), File("../CLAUDE.md")).first { it.isFile }.absoluteFile.parentFile }

    /** Each test file (any source set but `main` and the app's installed builds) of each module, by its path. */
    val files: Map<String, String> by lazy {
        ProductionCode.modules.flatMap { module ->
            File(root, "$module/src").listFiles().orEmpty()
                .filter { it.isDirectory && it.name.contains("test", ignoreCase = true) }
                .flatMap { set -> set.walk().filter { it.extension == "kt" }.toList() }
        }.associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
    }

    /** The tests that run on a device or an emulator. */
    val onDevice: Map<String, String> by lazy { files.filterKeys { "/src/androidTest/" in it } }

    private val blanked = HashMap<String, String>()

    @Synchronized fun code(text: String): String = blanked.getOrPut(text) { AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(text) }

    fun lineAt(code: String, index: Int): Int = code.substring(0, index).count { it == '\n' } + 1

    private val declaration = Regex("""\bfun\s+(?:<[^>\n]*>\s*)?(?:[\w<>?.*, ]+\.)?(`[^`\n]+`|\w+)\s*\(""")

    /** Every function of [text], nested ones too. */
    fun functions(text: String): List<TestFunction> {
        val code = code(text)
        return declaration.findAll(code).map { match ->
            val before = code.substring(0, match.range.first)
            // What stands between the end of the last declaration or statement and this `fun`: its annotations and modifiers.
            val annotations = Regex("""(?:@[\w.:]+(?:\([^()]*(?:\([^()]*\)[^()]*)*\))?\s+|\b(?:private|internal|suspend|inline|override|operator|open|protected|public)\s+)*$""")
                .find(before)?.value.orEmpty()
            TestFunction(match.groupValues[1].trim('`'), annotations, lineAt(code, match.range.first), code.substring(match.range.first, endOf(code, match.range.last)))
        }.toList()
    }

    /** The index just past the function whose parameters open at [open]: past its closing brace, or its expression. */
    private fun endOf(code: String, open: Int): Int {
        var i = closing(code, open, '(', ')') + 1
        while (i < code.length && code[i] != '{' && code[i] != '=') {
            // Two line ends without a body: a function of an interface.
            if (code[i] == '\n' && code.substring(i + 1).substringBefore('\n').isBlank()) return i
            i++
        }
        if (i >= code.length) return code.length
        if (code[i] == '{') return minOf(closing(code, i, '{', '}') + 1, code.length)
        // An expression: up to the first line end outside every bracket, once something was written.
        var depth = 0
        var written = false
        i++
        while (i < code.length) {
            when (val c = code[i]) {
                '(', '{', '[' -> { depth++; written = true }
                ')', '}', ']' -> { if (depth == 0) return i; depth-- }
                '\n' -> if (depth == 0 && written && !code.substring(i + 1).trimStart().startsWithAny(".", "?", "&&", "||", ":")) return i
                else -> if (!c.isWhitespace()) written = true
            }
            i++
        }
        return code.length
    }

    private fun String.startsWithAny(vararg starts: String) = starts.any { startsWith(it) }

    private fun closing(code: String, open: Int, opening: Char, close: Char): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == opening) depth++
            if (code[i] == close && --depth == 0) return i
        }
        return code.length - 1
    }
}
