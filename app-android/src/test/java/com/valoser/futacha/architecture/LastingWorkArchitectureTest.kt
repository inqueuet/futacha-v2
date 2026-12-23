package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Work that must outlive its screen runs on `LastingWork`, which only its own file can make: a scope whose name says it
 * lasts (lasting, long-running, save, app, work) or a holder of such work is never a plain `CoroutineScope`, so a
 * screen's `rememberCoroutineScope()` cannot be handed in where lasting work is asked for. Before, every such scope of
 * the four modes was one (made at the mode's root or on a screen, or the screen's scope as a fallback or a default), and
 * a mode switch, a closed dialog or a screen left stopped a send or a save half way.
 */
class LastingWorkArchitectureTest {
    @Test fun aScopeThatSaysItLastsIsLastingWork() {
        // The screens' code: a repository or a worker keeps its own process-wide scope (an app scope of its own is fine there).
        val plain = ProductionCode.files.filter { "/ui/" in it.path }.flatMap { file ->
            plainLastingScopes(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("scopes that say they last but are plain scopes", emptyList<String>(), plain)
    }

    @Test fun theHoldersOfLastingWorkHoldLastingWork() {
        HOLDERS.forEach { holder ->
            val file = ProductionCode.files.firstOrNull { "class $holder(" in it.text }
            assertTrue("$holder still exists", file != null)
            assertTrue("$holder holds LastingWork", Regex("""class $holder\(val scope: (com\.valoser\.futacha\.shared\.ui\.)?LastingWork\b""").containsMatchIn(file!!.text))
        }
    }

    @Test fun onlyTestsPutLastingWorkOnAScopeOfTheirOwn() {
        val users = ProductionCode.files.filter { "onTheTestsScope(" in blankCommentsAndStrings(it.text) && it.nameWithExtension != "LastingWork.kt" }
            .map { it.nameWithExtension }
        assertEquals(emptyList<String>(), users)
    }

    /**
     * The process's lasting work is named only by its own file (the composition's default): every screen takes it from
     * the composition (`rememberLastingWork()`), so a host or a test decides where it runs. A screen that named it as a
     * fallback or a default ran its work where a test could not run it (a Compose test owns the main dispatcher), and no
     * one could give it other lasting work.
     */
    @Test fun screensTakeLastingWorkFromTheComposition() {
        val users = ProductionCode.files.filter { it.nameWithExtension != "LastingWork.kt" && namesTheProcessWork(blankCommentsAndStrings(it.text)) }
            .map { it.nameWithExtension }
        assertEquals("files naming the process's lasting work", emptyList<String>(), users)
        assertTrue("the rule sees the earlier fallback", namesTheProcessWork("(lastingScope ?: com.valoser.futacha.shared.ui.LastingWork.process).asScope"))
        assertTrue("and a default", namesTheProcessWork("lastingWork: LastingWork = LastingWork.process,"))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            internal fun ToshiakiPostScreen(lastingScope: kotlinx.coroutines.CoroutineScope? = null) {}
            class Inputs(val manualSaveCoroutineScope: CoroutineScope = coroutineScope, val appScope: CoroutineScope?)
        """.trimIndent()
        assertEquals(3, plainLastingScopes(earlier).size)
        assertEquals(0, plainLastingScopes(earlier.replace(Regex("""(kotlinx\.coroutines\.)?CoroutineScope"""), "LastingWork")).size)
    }

    companion object {
        private val HOLDERS = listOf("FutaberAppTasks", "FtutterThreadActions")
        private val LASTING_NAME = Regex(
            """\b((?:lasting|longRunning)\w*|\w*[sS]ave\w*Scope|appScope|workScope)\s*:\s*(?:kotlinx\.coroutines\.)?CoroutineScope\b"""
        )

        fun namesTheProcessWork(source: String): Boolean = Regex("""\bLastingWork\s*\.\s*process\b""").containsMatchIn(source)

        fun plainLastingScopes(source: String): List<String> = LASTING_NAME.findAll(source).map { it.groupValues[1] }.toList()
    }
}
