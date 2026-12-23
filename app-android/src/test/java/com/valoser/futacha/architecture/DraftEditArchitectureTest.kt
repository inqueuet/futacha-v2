package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A reply or new-thread draft changed from what is stored goes through the store's one change (editDraft,
 * editBuildDraft), never a load followed by a save. Between the two, the form wrote the draft, and the save put the
 * older copy back over it (the AI reply draft, the reply opened with a quote, the drawing).
 *
 * Each function (its local functions apart) that loads a draft must not save one; the store itself is the one place
 * that reads and writes in a change.
 */
class DraftEditArchitectureTest {
    private val loads = Regex("""\.(loadDraft|loadBuildDraft)\(""")
    private val saves = Regex("""\.(saveDraft|saveBuildDraft)\(""")

    private fun ownText(function: KoFunctionDeclaration): String =
        function.localFunctions.fold(function.text) { text, local -> text.replace(local.text, "") }

    private fun loadsThenSaves(text: String) = loads.containsMatchIn(text) && saves.containsMatchIn(text)

    @Test fun noDraftIsChangedFromACopyReadBefore() {
        val functions = ProductionCode.files
            .filterNot { it.nameWithExtension == "AndroidCompatibilityStore.kt" }
            .flatMap { file -> file.functions(includeNested = true, includeLocal = true).map { file.nameWithExtension to it } }
        assertTrue("no draft writers found", functions.any { (_, function) -> saves.containsMatchIn(ownText(function)) })
        val found = functions.filter { (_, function) -> loadsThenSaves(ownText(function)) }
            .map { (file, function) -> "$file: ${function.name}" }
        assertEquals("functions that load a draft and save one (use editDraft)", emptyList<String>(), found)
    }

    /** The rule sees a load and a save in one function, and not across two. */
    @Test fun theRuleSeesALoadThenASave() {
        assertTrue(loadsThenSaves("val old = store.loadDraft(key)\nstore.saveDraft(old.copy(comment = c))"))
        assertTrue(!loadsThenSaves("store.saveDraft(draft)"))
        assertTrue(!loadsThenSaves("store.editDraft(key) { it }"))
    }
}
