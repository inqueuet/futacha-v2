package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A file of a save location is written whole or not at all: through replaceFile, writeByteStreamReplacing, writeNewFile,
 * writeNewByteStream or writeNewInPlace (util/), never by a plain write of the location under the file's own name. A
 * chosen folder writes in place: a plain write that failed, or a process killed during it, left a cut index, record or
 * page under the name, read the next time as the saved one. The few plain writes left say why on the line before them
 * (`// In place: ...`).
 */
class LocationWriteArchitectureTest {
    private val files by lazy {
        Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files +
            Konsist.scopeFromProduction(moduleName = "app-android", sourceSetName = "main").files
    }

    /** The file systems themselves and the shared writers that make a write whole. */
    private val writers = setOf(
        "FileSystem.kt", "AndroidFileSystem.kt", "FileReplaceSupport.kt", "NewFileWriter.kt", "WriteJournal.kt",
    )

    private val plainWrite = Regex("""\.(writeString|writeBytes|writeByteStream|appendBytes)\(""")

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("Konsist reads both modules (${files.size} files)", files.size > 1000)
        assertTrue("FileReplaceSupport.kt is in scope", files.any { it.nameWithExtension == "FileReplaceSupport.kt" })
    }

    @Test fun noFileOfALocationIsWrittenInPlaceWithoutAReason() {
        val found = files.filter { it.nameWithExtension !in writers }.flatMap { file ->
            val raw = file.text
            val code = blankCommentsAndStrings(raw)
            plainWrite.findAll(code).filter { match ->
                !code.substring(maxOf(0, match.range.first - 9), match.range.first).endsWith("override") &&
                    isLocationWrite(code, match)
            }.filterNot { match ->
                val lineStart = raw.lastIndexOf('\n', match.range.first)
                val before = raw.substring(0, maxOf(0, lineStart)).lines().takeLast(3)
                before.any { it.trim().startsWith("// In place:") }
            }.map { match ->
                val line = code.substring(0, match.range.first).count { it == '\n' } + 1
                "${file.nameWithExtension}:$line ${match.value}"
            }.toList()
        }
        assertEquals("plain writes of a location's file (use replaceFile and the like)", emptyList<String>(), found)
    }

    /**
     * The location forms take one argument more than the path forms (the location before the path): three, or two and a
     * trailing block for writeByteStream.
     */
    private fun isLocationWrite(code: String, match: MatchResult): Boolean {
        var depth = 0
        var arguments = 1
        var i = match.range.last + 1
        while (i < code.length) {
            when (code[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth == 0) break else depth--
                ',' -> if (depth == 0) arguments++
            }
            i++
        }
        val trailingBlock = code.substring(minOf(code.length, i + 1)).trimStart().startsWith("{")
        return arguments >= 3 || (match.groupValues[1] == "writeByteStream" && arguments == 2 && trailingBlock)
    }

    /** The rule finds what it is for: the earlier in-place writes of the saved-thread index and the thread's pages. */
    @Test fun theRuleFindsAPlainWrite() {
        val code = blankCommentsAndStrings(
            """
            fun a() { fileSystem.writeString(resolvedSaveLocation, relativePath, jsonString).getOrThrow() }
            fun b() { fileSystem.writeByteStream(target.saveLocation, target.relativePath) { sink -> sink.write(x) } }
            fun c() { fileSystem.writeString(path, content) }
            """.trimIndent()
        )
        val hits = plainWrite.findAll(code).filter { isLocationWrite(code, it) }.count()
        assertEquals(2, hits)
    }
}
