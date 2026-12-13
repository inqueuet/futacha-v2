package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A whole file is read only with a limit (readBytesWithin / readStringWithin / readTextWithin, util/BoundedRead.kt).
 * A file the app stored may be damaged, one the user or another app gave may be anything: read whole without a limit,
 * it could fill the memory. Each reader used to check the size in its own way (or not at all, or only after the
 * read); now the limit is part of the call, and this test refuses a whole-file read without one.
 */
class BoundedReadArchitectureTest {
    private val files by lazy {
        Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files +
            Konsist.scopeFromProduction(moduleName = "app-android", sourceSetName = "main").files
    }

    /** Calls that read a whole file (FileSystem, java.io.File, AtomicFile, streams) with no limit of their own. */
    private val wholeRead = Regex("""\.(readString|readBytes|readText|readFully|readLines)\(""")

    /** The few left, each with the reason it needs no limit. */
    private val allowed: Map<String, String> = mapOf(
        "SharedResourceFiles.kt" to "assets packed in the reference app, not data from outside",
        "PickedPicture.kt" to "a temporary file this process wrote a moment before from bytes it held",
        "SanitizedAttachment.kt" to "a temporary file this process wrote a moment before from bytes it held",
    )

    /** Reads of the reference app's own assets. */
    private val assetRead = Regex("""SharedResourceFiles\.readBytes\(""")

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("Konsist reads both modules (${files.size} files)", files.size > 1000)
        assertTrue("BoundedRead.kt is in scope", files.any { it.nameWithExtension == "BoundedRead.kt" })
    }

    @Test fun noWholeFileIsReadWithoutALimit() {
        val unbounded = files.filter { it.nameWithExtension !in allowed }.flatMap { file ->
            val code = blankCommentsAndStrings(file.text).replace(assetRead, "")
            wholeRead.findAll(code).map { match ->
                val line = code.substring(0, match.range.first).count { it == '\n' } + 1
                "${file.nameWithExtension}:$line ${match.value}"
            }.toList()
        }
        assertEquals("whole-file reads without a limit (use readBytesWithin and the like)", emptyList<String>(), unbounded)
    }

    /**
     * The app reads through readByteStream only (above), so a test wrapper ("FileSystem by ...") that hooks readString or
     * readBytes watches a call that never comes: its fault, count or hold does nothing and the test passes untested.
     */
    /**
     * What comes from outside (a picked file, a document, a file in a folder) is gathered by the shared bounded read,
     * never into a buffer of its own: the image picker's own buffer grew and copied itself, and ran out of memory where
     * memory was already in use, after the shared read had been fixed for it. A ByteArrayOutputStream stays for what
     * the app makes itself (a compressed picture, encoded text), in files that read nothing from outside.
     */
    @Test fun noOutsideInputIsGatheredIntoABufferOfItsOwn() {
        val reads = Regex("""\bopenInputStream\s*\(|\breadByteStream\s*\(|\breadSome\s*\(|\.read\s*\(\s*\w+""")
        val found = files.filter { file ->
            val text = blankCommentsAndStrings(file.text)
            "ByteArrayOutputStream" in text && reads.containsMatchIn(text)
        }.map { it.nameWithExtension }
        assertEquals("files gathering outside input into a ByteArrayOutputStream", emptyList<String>(), found)
    }

    @Test fun noTestWrapperHooksAWholeFileRead() {
        // Gradle runs unit tests in the module's folder.
        val roots = listOf("../shared/src/test", "src/test", "src/androidTest").map { java.io.File(it) }
        val testFiles = roots.flatMap { root ->
            assertTrue("${root.path} is there", root.isDirectory)
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        assertTrue("the test code is read (${testFiles.size} files)", testFiles.size > 500)
        val wrapper = Regex("""(?:class|object)\b[^{}]*?:\s*[\w.]*\bFileSystem\s+by\b[^{}]*$""")
        val hook = Regex("""override\s+suspend\s+fun\s+(readString|readBytes)\(""")
        val dead = testFiles.flatMap { file ->
            val code = blankCommentsAndStrings(file.readText())
            hook.findAll(code).mapNotNull { match ->
                val body = enclosingBodyStart(code, match.range.first) ?: return@mapNotNull null
                val headerStart = maxOf(
                    code.lastIndexOf('}', body - 1),
                    code.lastIndexOf('{', body - 1),
                    code.lastIndexOf(';', body - 1),
                ) + 1
                if (!wrapper.containsMatchIn(code.substring(headerStart, body))) return@mapNotNull null
                val line = code.substring(0, match.range.first).count { it == '\n' } + 1
                "${file.name}:$line ${match.groupValues[1]}"
            }.toList()
        }
        assertEquals("test wrappers hooking a read the app no longer makes (hook readByteStream)", emptyList<String>(), dead)
    }

    /** Where the body holding [at] opens (its '{'), or null at the top level. */
    private fun enclosingBodyStart(code: String, at: Int): Int? {
        var depth = 0
        for (index in at - 1 downTo 0) {
            when (code[index]) {
                '}' -> depth++
                '{' -> if (depth == 0) return index else depth--
            }
        }
        return null
    }

    @Test fun theAllowedFilesStillNeedTheirException() {
        val stale = allowed.keys.filter { name ->
            val file = files.singleOrNull { it.nameWithExtension == name } ?: return@filter true
            !wholeRead.containsMatchIn(blankCommentsAndStrings(file.text))
        }
        assertEquals("exceptions no longer needed (remove them)", emptyList<String>(), stale)
    }
}
