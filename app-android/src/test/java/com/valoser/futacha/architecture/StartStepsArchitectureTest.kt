package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The storage steps of a process start live in one list (AppStorageStart). The app runs it, and so do the device tests
 * on HiltTestApplication, which stand in for FutachaApplication. Twice a step was added to the app only: the tests'
 * own copy missed it and they stopped with the app's error. Here the steps may be called only from that list, in the
 * app and in those tests; a new step goes into the list and reaches both.
 */
class StartStepsArchitectureTest {
    /** A test class carrying the annotation (not a file that only names it in a comment, such as the runner). */
    private fun isHiltTest(file: java.io.File) = hiltAnnotation.containsMatchIn(blankCommentsAndStrings(file.readText()))
    private val hiltAnnotation = Regex("""(?m)^\s*@HiltAndroidTest\b""")

    private val step = Regex("""\b(CompatDatabases\.start|installSavedThreadIndexChoice|startBoardStoreChoice)\(""")

    // Gradle runs unit tests in the module's folder.
    private fun kotlinFiles(root: String) = java.io.File(root).also { assertTrue("$root is there", it.isDirectory) }
        .walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test fun theStartStepsAreCalledOnlyFromTheirList() {
        val app = kotlinFiles("src/main/java")
        val hiltTests = kotlinFiles("src/androidTest/java").filter(::isHiltTest)
        assertTrue("the Hilt tests are found (${hiltTests.size})", hiltTests.size >= 2)
        val outside = (app + hiltTests).filter { it.name != "AppStorageStart.kt" }.flatMap { file ->
            val code = blankCommentsAndStrings(file.readText())
            step.findAll(code).map { "${file.name}:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1} ${it.value}" }.toList()
        }
        assertEquals("start steps outside AppStorageStart (add them to its list)", emptyList<String>(), outside)
    }

    /**
     * Every Hilt test stands in for FutachaApplication (HiltTestApplication has none of its start): one that opens no
     * screen still builds the app's services, which need the storage steps (the network services test waited for ever
     * without them). So each runs the list.
     */
    @Test fun everyHiltTestRunsTheList() {
        val missing = kotlinFiles("src/androidTest/java")
            .filter { isHiltTest(it) && "AppStorageStart.all(" !in it.readText() }
            .map { it.name }
        assertEquals("Hilt tests without the app's start steps", emptyList<String>(), missing)
    }
}
