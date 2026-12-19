package com.valoser.futacha.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests read the name of the running thread only through currentThreadName(), which drops what the coroutine debug agent
 * adds (" @coroutine#n"). Read raw, the name of a caller's thread running a coroutine never equals the name the test gave
 * it, and "nothing ran on the caller's thread" passed with every call on it.
 */
class TestThreadNameArchitectureTest {
    private fun testFiles(): List<File> = ProductionCode.modules.flatMap { module ->
        listOf(File(module), File("../$module")).firstOrNull { it.isDirectory }?.let { root ->
            File(root, "src").listFiles().orEmpty().filter { it.name.contains("test", ignoreCase = true) }
                .flatMap { set -> set.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
        }.orEmpty()
    }

    @Test fun aThreadsNameIsReadOnlyThroughTheHelper() {
        val files = testFiles()
        assertTrue("the test sources are seen", files.size > 100)
        val found = files.filter { it.name != "TestThreadNames.kt" && it.name != "TestThreadNameArchitectureTest.kt" && RAW_NAME.containsMatchIn(it.readText()) }
            .map { it.name }
        assertEquals("raw thread names in tests", emptyList<String>(), found)
    }

    @Test fun theCheckFindsTheEarlierForm() {
        assertTrue(RAW_NAME.containsMatchIn("threads += Thread.currentThread().name"))
        assertTrue(RAW_NAME.containsMatchIn("Thread.currentThread().getName()"))
    }

    private companion object {
        val RAW_NAME = Regex("""currentThread\(\)\s*\.\s*(name\b|getName\s*\()""")
    }
}
