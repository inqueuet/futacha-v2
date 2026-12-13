package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A count of things in use (calls a stuck app holds, threads a provider keeps) is kept only by CountedPlaces, whose place
 * is given back once and never taken past the cap; and every pool of threads has a limit of its own. A count kept by
 * hand (add one, check, take one back; give back in a finally and again on cancel) went below 0 when a late cancel gave
 * an ended call's place back a second time, and the pool behind it had no limit but that count.
 */
class CountedPlacesArchitectureTest {
    private val files by lazy {
        Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files +
            Konsist.scopeFromProduction(moduleName = "app-android", sourceSetName = "main").files
    }

    /** A cap checked after counting: `n.incrementAndGet() > MAX` or `>= MAX`. */
    private val handKeptCap = Regex("""incrementAndGet\(\)\s*>=?\s*[A-Za-z_]""")

    /** A pool of threads whose largest size is unlimited. */
    private val unlimitedPool = Regex("""ThreadPoolExecutor\(\s*\d+\s*,\s*Int\.MAX_VALUE|newCachedThreadPool\(""")

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("Konsist reads both modules (${files.size} files)", files.size > 1000)
        assertTrue("CountedPlaces.kt is in scope", files.any { it.nameWithExtension == "CountedPlaces.kt" })
    }

    @Test fun noCapIsKeptByHand() = assertNone(handKeptCap, "caps kept by hand (use CountedPlaces)")

    @Test fun everyPoolOfThreadsHasALimit() = assertNone(unlimitedPool, "pools of threads with no limit (use limitedOwnThreads)")

    private fun assertNone(pattern: Regex, what: String) {
        val found = files.filter { it.nameWithExtension != "CountedPlaces.kt" }.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            pattern.findAll(code).map { match ->
                "${file.nameWithExtension}:${code.substring(0, match.range.first).count { it == '\n' } + 1}"
            }.toList()
        }
        assertEquals(what, emptyList<String>(), found)
    }
}
