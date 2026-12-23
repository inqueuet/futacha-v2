package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every Compose test runs its effects as the app does. The first test entry points (`junit4.createComposeRule`,
 * `runComposeUiTest` outside `v2`) run them on an unconfined dispatcher: after a `withContext`, the rest of a
 * `LaunchedEffect` went on on the worker thread, so a list was scrolled from the parsing thread while the test laid it
 * out (toshiaki's gesture record failed now and then with two different errors), and code that is wrong only off the
 * main thread was never tried where the app runs it. The `v2` entry points queue the effects like the app's dispatcher.
 * Read in every module's test folders (unit and device), as the list of modules gives them.
 */
class ComposeTestDispatcherArchitectureTest {
    private val firstEntryPoints = Regex(
        """^import androidx\.compose\.ui\.test\.(junit4\.(createComposeRule|createAndroidComposeRule|createEmptyComposeRule)|runComposeUiTest|runAndroidComposeUiTest|runEmptyComposeUiTest)\b""",
        RegexOption.MULTILINE,
    )

    private fun root(): File = listOf(File("CLAUDE.md"), File("../CLAUDE.md")).first { it.isFile }.absoluteFile.parentFile

    /** Each test file (any source set but `main` and the app's installed builds) of each module, by its path. */
    private fun testFiles(): Map<String, String> = ProductionCode.modules.flatMap { module ->
        File(root(), "$module/src").listFiles().orEmpty()
            .filter { it.isDirectory && it.name.contains("test", ignoreCase = true) }
            .flatMap { set -> set.walk().filter { it.extension == "kt" }.toList() }
    }.associate { it.relativeTo(root()).path to it.readText() }

    /** Each `setContent` call's line and its content (the block, or what is passed), with comments and strings blanked. */
    private fun screensShown(text: String): List<Pair<Int, String>> {
        val code = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(text)
        return Regex("""\.setContent\s*([({])""").findAll(code).map { match ->
            val open = match.groups[1]!!.range.first
            val (opening, closing) = if (code[open] == '{') '{' to '}' else '(' to ')'
            var depth = 0
            var end = open
            while (end < code.length) {
                if (code[end] == opening) depth++
                if (code[end] == closing && --depth == 0) break
                end++
            }
            (code.substring(0, match.range.first).count { it == '\n' } + 1) to code.substring(open, minOf(end + 1, code.length))
        }.toList()
    }

    private fun givesLastingWork(content: String): Boolean =
        Regex("""\bWithTestLastingWork\b|\bLocalLastingWork\s+provides\b""").containsMatchIn(content)

    private fun usingTheFirstOnes(files: Map<String, String>): List<String> =
        files.filterValues { firstEntryPoints.containsMatchIn(it) }.keys.sorted()

    @Test fun everyComposeTestRunsItsEffectsAsTheAppDoes() {
        val files = testFiles()
        assertTrue("no test files read", files.size > 500)
        assertTrue("no Compose tests read", files.values.count { "junit4.v2." in it } > 100)
        assertEquals("Compose tests on the unconfined entry points (use androidx.compose.ui.test.junit4.v2)", emptyList<String>(), usingTheFirstOnes(files))
    }

    /**
     * Every screen a JVM Compose test shows is given lasting work the test drives (`WithTestLastingWork`, or its own
     * `LocalLastingWork`). Without it a screen's lasting work goes to the process's, on `Dispatchers.Main`, which a
     * Compose test never runs: a save moved onto lasting work was waited for until the test timed out (the futaber catalog
     * preference test, 2026-12-22), and a test that does not wait for the work passes having tried nothing. Device tests
     * are left out: there the process's lasting work runs on the real main thread.
     */
    @Test fun everyComposeScreenOnTheJvmIsGivenLastingWorkTheTestDrives() {
        val unit = testFiles().filterKeys { path ->
            "/androidTest" !in path && "/androidInstrumentedTest" !in path && withoutLastingWork.keys.none { path.startsWith("$it/") }
        }
        val shown = unit.mapValues { (_, text) -> screensShown(text) }
        assertTrue("no Compose screens read", shown.values.sumOf { it.size } > 100)
        val bare = shown.flatMap { (path, screens) -> screens.filterNot { givesLastingWork(it.second) }.map { "$path:${it.first}" } }
        assertEquals("Compose screens without lasting work the test drives (wrap them in WithTestLastingWork)", emptyList<String>(), bare)
    }

    /** Modules whose screens cannot start lasting work, and why; each one's own code still never names it. */
    private val withoutLastingWork = mapOf(
        "app-wear" to "the watch app does not depend on :shared, where LastingWork lives",
    )

    @Test fun aModuleLeftOutOfTheLastingWorkRuleHasNoLastingWork() {
        val named = withoutLastingWork.keys.flatMap { module ->
            File(root(), "$module/src/main").walk().filter { it.extension == "kt" && "LastingWork" in it.readText() }
                .map { it.relativeTo(root()).path }.toList()
        }
        assertEquals("modules left out of the lasting work rule that name LastingWork", emptyList<String>(), named)
    }

    @Test fun theLastingWorkRuleFindsABareScreen() {
        val text = """
            compose.setContent { Screen(onSave = { lastingWork.launch { save("}") } }) }
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Screen() } }
            composition.setContent(content)
            compose.setContent { WithTestLastingWork(content) }
            compose.setContent {
                // a comment naming WithTestLastingWork is no wrapper
                Theme { CompositionLocalProvider(LocalLastingWork provides work) { Screen() } }
            }
            compose.setContent { Other() }
        """.trimIndent()
        assertEquals(listOf(1, 3, 9), screensShown(text).filterNot { givesLastingWork(it.second) }.map { it.first })
    }

    @Test fun theRuleFindsTheFirstEntryPointsAndLeavesV2Alone() {
        val files = mapOf(
            "a" to "import androidx.compose.ui.test.junit4.createComposeRule\n",
            "b" to "import androidx.compose.ui.test.junit4.createAndroidComposeRule\n",
            "c" to "import androidx.compose.ui.test.runComposeUiTest\n",
            "d" to "import androidx.compose.ui.test.junit4.v2.createComposeRule\n",
            "e" to "import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule\n",
            "f" to "import androidx.compose.ui.test.v2.runComposeUiTest\n",
            "g" to "import androidx.compose.ui.test.junit4.createComposeRuleHelper\n",
        )
        assertEquals(listOf("a", "b", "c"), usingTheFirstOnes(files))
    }
}
