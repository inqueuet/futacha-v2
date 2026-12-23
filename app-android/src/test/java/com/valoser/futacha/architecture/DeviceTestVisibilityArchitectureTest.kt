package com.valoser.futacha.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No code switches a compiler error off to reach an internal declaration: with "invisible" off, the compiler told no
 * other error of the same call either. 232 device tests did so, and ten calls gave a value of the wrong type (a Boolean
 * for what a form answers to a drawing), which compiled and failed on the device, or was never noticed. The device tests
 * are friends of `:shared` instead (`app-android/build.gradle.kts`).
 */
class DeviceTestVisibilityArchitectureTest {
    private val switchedOff = Regex("""@(?:file:)?Suppress\s*\([^)]*"(?:INVISIBLE_|CANNOT_OVERRIDE_INVISIBLE|[A-Z_]*TYPE_MISMATCH|UNRESOLVED_)[A-Z_]*"[^)]*\)""")

    /**
     * A library's own internal class, which no setting of ours makes visible; and two tools of builds nobody installs
     * from the store (the kill points of the debug build, the measuring build's receiver), which are compiled with the
     * app's own code: making them friends would make the app's code one too.
     */
    private val allowed = setOf(
        "TextSelectionGuardInstrumentedTest.kt", "MigrationKillPointProvider.kt", "BenchmarkDetectionReceiver.kt"
    )

    private fun breaches(files: Map<String, String>) = files.filterValues { switchedOff.containsMatchIn(it) }.keys
        .map { it.substringAfterLast('/') }.toSet()

    @Test fun noCompilerErrorIsSwitchedOff() {
        // Every folder of every module: the app, the tests, the debug and measuring builds, the shared fixtures.
        val all = ProductionCode.modules.flatMap { module ->
            File(TestCode.root, "$module/src").walk().filter { it.isFile && it.extension == "kt" }.toList()
        }.associate { it.relativeTo(TestCode.root).invariantSeparatorsPath to it.readText() }
        assertTrue("the device tests are read", all.keys.count { "/androidTest/" in it } > 300)
        assertEquals(allowed, breaches(all) - setOf("DeviceTestVisibilityArchitectureTest.kt"))
    }

    @Test fun theRuleFindsTheEarlierForms() {
        val earlier = mapOf(
            "a/A.kt" to "@file:Suppress(\"INVISIBLE_MEMBER\", \"INVISIBLE_REFERENCE\")",
            "a/B.kt" to "@Suppress(\"DEPRECATION\", \"INVISIBLE_REFERENCE\") fun f() = 1",
            "a/C.kt" to "@file:Suppress(\"DEPRECATION\")",
        )
        assertEquals(setOf("A.kt", "B.kt"), breaches(earlier))
    }
}
