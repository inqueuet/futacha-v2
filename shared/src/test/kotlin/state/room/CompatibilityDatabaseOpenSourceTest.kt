package com.valoser.futacha.shared.state.room

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 12-S1 (design part 2, 1-2 and 2-4): in the product, a compatibility file newer than 14 is never opened by today's
 * helper. The downgrade acceptance (acceptCompatibilityDatabaseDowngrade) and the set-aside-and-start-empty of an
 * incompatible newer file (setAsideIncompatibleCompatibilityDatabase) stay as functions with their unit test
 * (CompatibilityDatabaseDowngradeTest), but no product source calls them. FutachaDatabase is built only by the opening
 * sequence (and the in-memory R8 probe), so nothing opens the user's file around it.
 */
class CompatibilityDatabaseOpenSourceTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val testSourceSet = Regex("""(?i)^(test|androidTest|.*Test.*|.*Fixtures)$""")

    private fun productSources(): Map<String, List<String>> = root.listFiles().orEmpty()
        .filter { it.isDirectory && File(it, "src").isDirectory && !it.name.startsWith(".") }
        .flatMap { module -> File(module, "src").listFiles().orEmpty().filter { it.isDirectory && !testSourceSet.matches(it.name) } }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
        .associate { it.relativeTo(root).path to it.readLines() }

    private fun callers(call: Regex, declaration: Regex): Map<String, Int> = productSources()
        .mapValues { (_, lines) -> lines.filterNot { declaration.containsMatchIn(it) || it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }.sumOf { call.findAll(it).count() } }
        .filterValues { it > 0 }

    @Test fun theProductNeverAcceptsANewerFileAsFourteen() {
        assertEquals(
            emptyMap(),
            callers(Regex("""\bacceptCompatibilityDatabaseDowngrade\("""), Regex("""fun SQLiteDatabase\.acceptCompatibilityDatabaseDowngrade\(""")),
            "acceptCompatibilityDatabaseDowngrade is called from the product",
        )
    }

    @Test fun theProductNeverSetsANewerFileAsideToStartEmpty() {
        assertEquals(
            emptyMap(),
            callers(Regex("""\bsetAsideIncompatibleCompatibilityDatabase\("""), Regex("""fun setAsideIncompatibleCompatibilityDatabase\(""")),
            "setAsideIncompatibleCompatibilityDatabase is called from the product",
        )
    }

    @Test fun onlyTheOpeningSequenceAndTheProbeBuildFutachaDatabase() {
        assertEquals(
            mapOf(
                "shared/src/main/kotlin/state/room/compat/CompatDatabaseOpener.kt" to 1,
                "shared/src/main/kotlin/state/room/compat/FutachaDatabaseProbe.kt" to 1,
            ),
            callers(Regex("""FutachaDatabase::class"""), Regex("""^$""")),
        )
    }
}
