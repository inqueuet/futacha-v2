package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The あいもげ repository sends its reads through one step (`asked`), which knows the pause the site asked for: a read
 * sent past it went out in the background while the site had said to wait. Every read a screen or a background run can
 * make is in the sweep of the pause, and every worker that reads boards marks its run as a background one.
 */
class SiteReadsArchitectureTest {
    private val repository by lazy {
        blankCommentsAndStrings(ProductionCode.files.single { it.nameWithExtension == "AimogeBoardRepository.kt" }.text)
    }

    private val reads = "catalog|boardSummary|thread|threadState|archiveSnapshot|boards"

    private fun sentPastTheStep(code: String) = code.lines().filter { line ->
        Regex("""\bapi\.(?:$reads)\(""").containsMatchIn(line) && !Regex("""\basked\([^{]*\)\s*\{[^}]*\bapi\.""").containsMatchIn(line)
    }.map(String::trim)

    @Test fun everyReadOfTheSiteGoesThroughTheStepThatKnowsThePause() {
        assertTrue("the reads were found", Regex("""\bapi\.(?:$reads)\(""").findAll(repository).count() >= 8)
        assertEquals(emptyList<String>(), sentPastTheStep(repository))
        assertEquals(1, sentPastTheStep("val body = api.catalog(slug, sort, size, page, seed)").size)
        assertEquals(0, sentPastTheStep("val body = asked(slug, ofBoard = true) { api.catalog(slug, sort, size, page, seed) }").size)
    }

    @Test fun everyReadIsInTheSweepOfThePause() {
        val sweep = File(TestCode.root, "shared/src/test/kotlin/repo/aimoge/AimogeBackgroundPauseTest.kt").readText()
        val made = Regex("""\n    (?:override )?suspend fun (get\w+|probe\w+|boards)\(""").findAll(repository).map { it.groupValues[1] }.toSet()
        assertTrue("the reads were found: $made", made.size >= 9)
        val missing = made.filterNot { "\"$it\" to" in sweep }.toSet()
        assertEquals("reads the sweep does not try", WITH_A_REASON.keys, missing)
    }

    @Test fun everyWorkerThatReadsBoardsIsMarkedAsABackgroundRun() {
        val workers = ProductionCode.files.filter { file ->
            Regex("""\)\s*:\s*(?:CoroutineWorker|ListenableWorker)\(""").containsMatchIn(file.text) &&
                Regex("""oardRepository|istoryRefresher""").containsMatchIn(blankCommentsAndStrings(file.text))
        }
        assertTrue("the workers were found", workers.isNotEmpty())
        assertEquals(emptyList<String>(), workers.filterNot { "withBackgroundSiteReads(" in it.text }.map { it.nameWithExtension })
    }

    private companion object {
        val WITH_A_REASON = mapOf(
            "getThreadDelta" to "asks nothing without a copy at hand (AimogeDeltaTest)",
            "getPostingCapabilities" to "a form a person opened asks what may be attached; no background run does",
        )
    }
}
