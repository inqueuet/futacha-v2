package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every structural test reads all the production code ([ProductionCode], or Konsist's whole production scope), or says
 * here which modules it leaves out and why. Five tests read only `:shared` and `:app-android`: the same ways in, in the
 * watch, the wearable core and the AI runtime, were never checked. A module given production sources is listed in
 * [ProductionCode.modules], or this fails.
 */
class ScanScopeArchitectureTest {
    private fun dir(path: String) = listOf(File(path), File("../$path")).first { it.isDirectory }
    private val tests by lazy { dir("app-android/src/test/java/com/valoser/futacha/architecture").listFiles().orEmpty().filter { it.name.endsWith("ArchitectureTest.kt") } }

    private val allModules = setOf("shared", "app-android", "app-wear", "core-wearable", "ai-ort", "feature_ai", "baselineprofile")

    /** Tests that read some modules only, on purpose. */
    private val narrowOnPurpose = mapOf(
        // The phone's own activities, workers and database gate: no other module has them.
        "BackgroundDatabaseGateArchitectureTest.kt" to setOf("app-android"),
        "EntryActivitiesArchitectureTest.kt" to setOf("app-android"),
        // The posting attachments, and the package layers, exist only in the shared code.
        "AttachmentSanitizationArchitectureTest.kt" to setOf("shared"),
        "PackageCycleArchitectureTest.kt" to setOf("shared"),
        // The watch's snapshot store.
        "WatchSnapshotPublishArchitectureTest.kt" to setOf("app-wear"),
        // The rule that classic and toshiaki names do not say Compat: that code is in these two modules only. Its count
        // of audit IDs in comments (quality/audit-id-comments.txt) reads every module, through ProductionCode.
        "ReadabilityArchitectureTest.kt" to setOf("shared", "app-android"),
        // Finds the one FileSystem interface (shared/util); its rules read every module through scopeFromProduction().
        "FileSystemArchitectureTest.kt" to setOf("shared"),
    )

    @Test fun everyModuleWithProductionSourcesIsRead() {
        val root = dir("shared").parentFile
        val withSources = root.listFiles().orEmpty().filter { module ->
            File(module, "build.gradle.kts").isFile && module.name != "baselineprofile" && module.name != "build-logic" &&
                // The Lint checks run on the app's code at build time; they are not the app's code.
                module.name != "lint-rules" &&
                File(module, "src/main").walk().any { it.extension == "kt" }
        }.map { it.name }.toSet()
        assertEquals(withSources, ProductionCode.modules.toSet())
    }

    @Test fun everyStructuralTestReadsAllTheProductionCodeOrSaysWhy() {
        val narrow = tests.filter { it.name != "ScanScopeArchitectureTest.kt" }.mapNotNull { file ->
            val text = file.readText()
            // Named one by one, or in a list read module by module (moduleName = it / module).
            val listed = if (Regex("""moduleName = (it|module)\b""").containsMatchIn(text)) {
                Regex("""listOf\(("[\w-]+"(?:,\s*"[\w-]+")*)\)""").findAll(text)
                    .flatMap { Regex(""""([\w-]+)"""").findAll(it.groupValues[1]).map { m -> m.groupValues[1] } }
                    .filter { it in allModules }.toSet()
            } else {
                emptySet()
            }
            val named = Regex("""moduleName = "([\w-]+)"""").findAll(text).map { it.groupValues[1] }.toSet() + listed
            val readsAll = named.containsAll(ProductionCode.modules) || named.isEmpty()
            if (readsAll || narrowOnPurpose[file.name] == named) null else "${file.name}: $named"
        }
        assertEquals("structural tests that read part of the production code without saying why", emptyList<String>(), narrow)
    }

    private val losesASameName = Regex("""\.associate(?:By)?\s*\{\s*it\.nameWithExtension\b|nameWithExtension to [^\n]*(?:\n[^\n]*)?\.toMap\(\)""")

    /** A map by file name keeps the last of two files of one name: the rule never read the other ([byName], [sumByName]). */
    @Test fun noRuleLosesAFileToAnotherOfItsName() {
        val lost = tests.filter { it.name != "ScanScopeArchitectureTest.kt" && losesASameName.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals("rules that keep one of two files of the same name", emptyList<String>(), lost)
        assertTrue(losesASameName.containsMatchIn("ProductionCode.files.associate { it.nameWithExtension to it.text }"))
        assertTrue(losesASameName.containsMatchIn("files.map { it.nameWithExtension to n(it.text) }\n    .filter { it.second > 0 }.toMap()"))
        val read = ProductionCode.files.byName { it }
        for (text in listOf("threadScreenReadAloudDependencies(", "package com.valoser.futacha.wear.screens")) {
            assertTrue("both files of the name are read", text in read.getValue("ThreadScreen.kt"))
        }
    }

    @Test fun theRuleFindsTheEarlierTests() {
        assertTrue(tests.size > 20)
        val earlier = "Konsist.scopeFromProduction(moduleName = \"shared\", sourceSetName = \"main\").files +\n" +
            "    Konsist.scopeFromProduction(moduleName = \"app-android\", sourceSetName = \"main\").files"
        val named = Regex("""moduleName = "([\w-]+)"""").findAll(earlier).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("shared", "app-android"), named)
        assertTrue(!named.containsAll(ProductionCode.modules) && narrowOnPurpose["BoundedReadArchitectureTest.kt"] == null)
    }
}
