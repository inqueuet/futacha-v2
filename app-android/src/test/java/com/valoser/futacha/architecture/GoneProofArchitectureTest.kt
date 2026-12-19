package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A record kept for a thread (hidden, watched, marked) is removed as gone only on proof: a probe that answered "gone"
 * (`ConfirmedGoneThreads`). A thread missing from a fetched catalog is not gone: the catalog may have been read in part,
 * cut at the count asked for, or sorted another way. ふたったー's hidden threads were removed for every thread its catalog did
 * not list, so a cell the parser could not read, or lowering the count from 500 to 50, removed the records of live threads.
 *
 * The rule: a function named for gone threads (prune, fallen, gone, dropped, dead, vanished) that takes a fetched catalog
 * (`List<CatalogItem>`, `CatalogPageContent`) either asks the server (`ThreadPresence`) or only lists candidates to ask about
 * (`…Candidates`), or returns only a view of the catalog (`List<CatalogItem>`, what is shown). Removal takes the proof.
 */
class GoneProofArchitectureTest {
    @Test fun noRecordIsRemovedAsGoneForBeingMissingFromAFetchedList() {
        val functions = ProductionCode.files.flatMap { file -> goneFunctions(blankCommentsAndStrings(file.text)).map { file.nameWithExtension to it } }
        assertTrue("the hidden-thread prune is seen", functions.any { it.second.name == "ftutterPruneHiddenThreads" })
        val breaking = functions.filter { (_, function) -> breaks(function) }.map { (file, function) -> "$file: ${function.name}" }
        assertEquals("removals of gone threads decided by a fetched list", emptyList<String>(), breaking)
    }

    /**
     * としあき(仮)'s own-post marks of a reference that went are removed only by the store, which checks the references in the
     * transaction that removes them. The screen computed the removals from what it saw a second earlier, and a tab closed
     * into the history whose row came later lost its marks.
     */
    @Test fun marksOfAReferenceThatWentAreRemovedOnlyByTheStore() {
        val callers = ProductionCode.files.filter { file ->
            Regex("""\bclassicDroppedReferencePreferenceDeletions\s*\(""").containsMatchIn(blankCommentsAndStrings(file.text)) &&
                !Regex("""\bfun\s+classicDroppedReferencePreferenceDeletions\b""").containsMatchIn(file.text)
        }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("ClassicStore.kt", "AndroidCompatibilityStore.kt"), callers)
    }

    @Test fun theCheckFindsTheEarlierForm() {
        val earlier = """
            internal fun ftutterPruneHiddenThreads(hidden: List<String>, boardUrl: String, loaded: List<CatalogItem>): List<String> {
            internal fun ftutterPrunedHiddenValue(stored: String?, boardUrl: String, loaded: List<CatalogItem>, cutShort: Boolean): StoredRewrite? {
            internal fun ftutterHiddenGoneCandidates(hidden: List<String>, page: CatalogPageContent, loaded: List<CatalogItem>): List<String> {
            internal suspend fun probeVanishedThreadsGone(vanished: List<CatalogItem>, probe: suspend (CatalogItem) -> ThreadPresence): Set<String> =
            internal fun ftutterPruneHiddenThreads(hidden: List<String>, gone: ConfirmedGoneThreads): List<String> =
        """
        assertEquals(listOf("ftutterPruneHiddenThreads", "ftutterPrunedHiddenValue"), goneFunctions(earlier).filter(::breaks).map { it.name })
        // A view of the catalog (what is shown, with the dropped threads after it) removes nothing.
        assertEquals(emptyList<String>(), goneFunctions(
            "fun appendCompatDroppedCatalogItems(current: List<CatalogItem>, dropped: List<ClassicDroppedCatalogItem>): List<CatalogItem> {"
        ).filter(::breaks).map { it.name })
    }

    private class Function(val name: String, val parameters: String, val returns: String)

    private fun breaks(function: Function): Boolean =
        FETCHED.containsMatchIn(function.parameters) && !function.name.endsWith("Candidates") && "ThreadPresence" !in function.parameters &&
            !VIEW.matches(function.returns.trim())

    private val VIEW = Regex("""List<\s*(\w+\.)*CatalogItem\s*>""")

    private val FETCHED = Regex("""List<\s*(\w+\.)*CatalogItem\s*>|\bCatalogPageContent\b""")
    private val NAMED_FOR_GONE = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w*(?:Prune|prune|Fallen|fallen|Gone|gone|Dropped|dropped|Dead|dead|Vanished|vanished)\w*)\s*\(""")

    /** Each function named for gone threads, with its parameter list (nested parentheses of function types included). */
    private fun goneFunctions(code: String): List<Function> = NAMED_FOR_GONE.findAll(code).map { match ->
        var depth = 1
        var at = match.range.last + 1
        while (at < code.length && depth > 0) {
            when (code[at]) { '(' -> depth++; ')' -> depth-- }
            at++
        }
        val returns = Regex("""^\s*:\s*([^{=\n]+)""").find(code.substring(at, minOf(code.length, at + 200)))?.groupValues?.get(1).orEmpty()
        Function(match.groupValues[1], code.substring(match.range.last + 1, at - 1), returns)
    }.toList()
}
