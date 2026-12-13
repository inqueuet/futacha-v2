package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A fake file system that watches writes tells which file is being saved by the name the save is for, never by the end
 * of the path written. Saves write under a hidden name of their own first (`.<name>.partial-…`), so a fake that waited
 * for a path ending in ".zip" never saw the ftutter ZIP being written, and its device tests timed out on a working app.
 */
class TestFakeArchitectureTest {
    @Test fun noWriteHookTellsTheFileByTheEndOfThePathWritten() {
        // Gradle runs unit tests in the module's folder.
        val roots = listOf("../shared/src/test", "src/test", "src/androidTest").map { java.io.File(it) }
        val testFiles = roots.flatMap { root ->
            assertTrue("${root.path} is there", root.isDirectory)
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        assertTrue("the test code is read (${testFiles.size} files)", testFiles.size > 500)
        // The calls the save forms write their hidden files through. A whole-file write (writeString, writeBytes) is
        // given the final name itself, so a hook there may tell the file by its end.
        val hook = Regex("""override\s+suspend\s+fun\s+(writeByteStream|writeIntoNewFile)\s*\(""")
        val byEnd = Regex("""\b(relativePath|path)\s*\.\s*endsWith\s*\(""")
        val hooks = testFiles.flatMap { file ->
            val text = file.readText()
            hook.findAll(text).map { match -> file to bodyAfter(text, match.range.last) }.toList()
        }
        assertTrue("write hooks are found (${hooks.size})", hooks.size >= 5)
        val offenders = hooks.filter { (_, body) -> byEnd.containsMatchIn(body) }.map { (file, _) -> file.name }.distinct()
        assertEquals("write hooks that tell the file by the end of the path written (use savedNameOf)", emptyList<String>(), offenders)
    }

    /**
     * The device journeys close the notification shade only through closeNotificationShade, which checks it closed.
     * A bare `cmd statusbar collapse` leaves the shade open on some phones (a moto g13), and every later journey timed
     * out behind it.
     */
    @Test fun theShadeIsClosedOnlyWhereItIsCheckedToBeClosed() {
        val roots = listOf("../baselineprofile/src", "src/androidTest").map { java.io.File(it) }
        val files = roots.flatMap { root ->
            assertTrue("${root.path} is there", root.isDirectory)
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        val bare = files.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> "statusbar collapse" in line && !line.trimStart().startsWith("*") }
                .map { (index, _) -> "${file.name}:${index + 1}" }
        }
        val helper = files.single { it.name == "SmokeSupport.kt" }.readText()
        val inHelper = helper.substringAfter("internal fun closeNotificationShade(").substringBefore("\n}\n")
        assertEquals("the helper collapses the shade once", 1, Regex("statusbar collapse").findAll(inHelper).count())
        assertEquals("bare collapses outside closeNotificationShade", 1, bare.size)
    }

    /** The function's body: from its first `{` to the brace that closes it (or its `=` expression up to the next line). */
    private fun bodyAfter(text: String, from: Int): String {
        val open = text.indexOf('{', from)
        if (open < 0) return ""
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(open, i + 1)
            }
        }
        return text.substring(open)
    }
}
