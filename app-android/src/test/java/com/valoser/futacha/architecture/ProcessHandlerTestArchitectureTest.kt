package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A unit test that puts a handler of uncaught errors on its whole JVM puts the earlier one back. The persistent log's
 * crash recorder and Crashlytics end the process when nothing is under them, so an error on any later test's own
 * thread ended the whole run part way (the shared suite stopped after about 330 classes, twice, with Gradle saying only
 * that the test executor ended with a non-zero value; the classes after it never ran).
 *
 * Calls that put one on: `Thread.setDefaultUncaughtExceptionHandler(`, `initializeAndroidPersistentLogging(` and a
 * real `FirebaseApp.initializeApp(`. Put back: `stopPersistentLoggingForTest(handlerBefore)` or
 * `Thread.setDefaultUncaughtExceptionHandler(handlerBefore)`, with `handlerBefore` taken before.
 */
class ProcessHandlerTestArchitectureTest {
    private val roots = listOf("shared/src/test", "app-android/src/test", "app-wear/src/test", "core-wearable/src/test")
    private fun root(path: String) = listOf(File(path), File("../$path")).firstOrNull { it.isDirectory }

    private val installs = Regex("""(?<![\w"])(Thread\.setDefaultUncaughtExceptionHandler|initializeAndroidPersistentLogging|FirebaseApp\.initializeApp)(\(|\s*\{)""")
    private val putBack = Regex("""(stopPersistentLoggingForTest|Thread\.setDefaultUncaughtExceptionHandler)\(\s*handlerBefore\s*\)""")
    private val taken = Regex("""handlerBefore\s*=\s*Thread\.getDefaultUncaughtExceptionHandler\(\)""")

    private fun problem(name: String, text: String): String? {
        val code = text.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.joinToString("\n")
        val calls = installs.findAll(code).filterNot { putBack.matches(code.substring(it.range.first).substringBefore(')') + ")") }.toList()
        if (calls.isEmpty()) return null
        return if (taken.containsMatchIn(code) && putBack.containsMatchIn(code)) null else name
    }

    @Test fun theTestsThatPutAHandlerOnAreFound() {
        val found = roots.mapNotNull(::root).flatMap { dir -> dir.walk().filter { it.extension == "kt" }.toList() }
            .filter { installs.containsMatchIn(it.readText()) }.map { it.name }.toSet()
        assertTrue("found: $found", setOf("SecretLogTest.kt", "FirebaseStartLockOrderTest.kt").all { it in found })
    }

    @Test fun everyTestThatPutsAHandlerOnPutsTheEarlierOneBack() {
        val problems = roots.mapNotNull(::root).flatMap { dir -> dir.walk().filter { it.extension == "kt" }.toList() }
            .filter { it.name != "ProcessHandlerTestArchitectureTest.kt" }
            .mapNotNull { problem(it.name, it.readText()) }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun theRuleFindsTheEarlierTest() {
        val earlier = """
            class SecretLogTest {
                @Test fun log() {
                    initializeAndroidPersistentLogging(app)
                    Logger.e("t", "m")
                }
            }
        """.trimIndent()
        assertEquals("SecretLogTest.kt", problem("SecretLogTest.kt", earlier))
    }
}
