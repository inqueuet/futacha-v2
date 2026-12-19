package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every process of every app is watched in a debug build: the main thread's disk and network use (StrictMode). The AI
 * process returned before StrictMode was installed, and the watch app had none, so neither was ever watched (the list
 * of what the watches do not see is in docs/v2-phase14-result.md).
 */
class MonitoringArchitectureTest {
    private val applications by lazy {
        Konsist.scopeFromProduction().files.filter { file ->
            Regex("""class\s+\w+\s*(\([^)]*\))?\s*:\s*(android\.app\.)?Application\s*\(""").containsMatchIn(file.text)
        }
    }

    @Test fun everyApplicationInstallsStrictMode() {
        val names = applications.map { it.name }
        assertTrue("the phone's and the watch's Application were found: $names", "FutachaApplication" in names && "FutachaWearApplication" in names)
        val unwatched = applications.filter { "StrictMode.setThreadPolicy" !in it.text }.map { it.name }
        assertEquals("Applications that never install StrictMode", emptyList<String>(), unwatched)
    }

    /**
     * A process that leaves onCreate early (the light AI process, the saved-HTML viewer's) installs it before it leaves:
     * every return of onCreate comes right after configureDebugStrictMode().
     */
    @Test fun anEarlyReturnFromStartIsWatchedToo() {
        val phone = applications.single { it.name == "FutachaApplication" }
        val code = blankCommentsAndStrings(phone.text)
        val start = onCreateBody(code)
        assertTrue("the early returns were found", Regex("""\breturn\b(?!@)""").findAll(start).count() >= 2)
        assertEquals("returns not right after StrictMode", emptyList<String>(), returnsWithoutStrictMode(start))
    }

    @Test fun theRuleFindsAnEarlyReturnWithoutStrictMode() {
        assertEquals(1, returnsWithoutStrictMode("if (a) {\n configureDebugStrictMode()\n return\n}\nif (b) {\n return\n}").size)
        assertEquals("a lambda's labelled return leaves no start", 0, returnsWithoutStrictMode("run {\n return@run\n}").size)
    }

    private fun onCreateBody(code: String): String {
        val open = code.indexOf("{", code.indexOf("override fun onCreate()"))
        var depth = 0
        var end = open
        while (end < code.length) {
            when (code[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
            end++
        }
        return code.substring(open, end)
    }

    private fun returnsWithoutStrictMode(start: String): List<String> =
        Regex("""\breturn\b(?!@)""").findAll(start).filterNot { found ->
            start.substring(0, found.range.first).trimEnd().endsWith("configureDebugStrictMode()")
        }.map { start.substring(maxOf(0, it.range.first - 60), it.range.last + 1) }.toList()
}
