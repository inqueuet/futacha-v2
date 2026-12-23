package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every folder of code in the project is either read by the structural tests ([ProductionCode]) or listed here with why
 * not. The debug and benchmark builds' code (installed on phones) was outside every rule; a new source set (a `release`
 * folder, a new module's code) fails here until it is read or given a reason.
 */
class SourceSetScopeArchitectureTest {
    /** Folders of code no structural test reads, and why. */
    private val notRead = mapOf(
        "shared/src/test" to "tests",
        "shared/src/httpTestFixtures" to "test fixtures (a fake server)",
        "shared/src/composeTestFixtures" to "test fixtures (time and failures for Compose tests)",
        "shared/src/inferenceTestFixtures" to "test fixtures",
        "shared/src/videoTestFixtures" to "test fixtures",
        "app-android/src/test" to "tests",
        "app-android/src/androidTest" to "tests on a device",
        "app-wear/src/test" to "tests",
        "core-wearable/src/test" to "tests",
        "core-wearable/src/testFixtures" to "test fixtures",
        "baselineprofile/src/main" to "a test of the app on a device (macrobenchmark), never installed with the app",
        "lint-rules/src/main" to "the Lint rules, run by the build, never in the app",
        "lint-rules/src/test" to "tests",
        "build-logic/convention/src/main" to "the build's own plugins, never in the app",
        "build-logic/convention/src/test" to "tests",
        "quality/repro/text-selection-fix/unpatched/src/main" to "a separate project kept as evidence (docs/text-selection-fix-2026-09-07.md)",
        "quality/repro/text-selection-fix/unpatched/src/androidTest" to "its tests",
    )

    @Test fun everyFolderOfCodeIsReadOrListed() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val read = ProductionCode.modules.map { "$it/src/main" } +
            ProductionCode.otherSourceSets.map { (module, set) -> "$module/src/$set" }
        val found = root.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" && it.name != ".claude" && it.name != "node_modules" }
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .mapNotNull { file -> sourceSetOf(file.relativeTo(root).invariantSeparatorsPath) }
            .toSortedSet()
        assertEquals("read it (ProductionCode) or say why not (notRead)", emptyList<String>(), found.filter { it !in read && it !in notRead })
        assertEquals("listed folders that no longer have code", emptyList<String>(), (read + notRead.keys).filter { it !in found })
    }

    /** `module/src/set` of a source file, or null for a file outside a source folder. */
    private fun sourceSetOf(path: String): String? = Regex("""^(.+?/src/[^/]+)/""").find(path)?.groupValues?.get(1)
}
