package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A search screen's pass over a whole list (filtering, merging the fetched rows with the history) runs off the main
 * thread, inside `withContext`, once per change of its inputs: called from a composable, it ran again on every
 * recomposition, a focus or a suggestion change too. The functions that pass over a whole search list are named in the
 * table; a call of one outside a `withContext` block, or outside another of them, fails.
 */
class SearchListOffMainArchitectureTest {
    @Test fun aWholeSearchListIsWorkedOffTheMainThread() {
        val breaking = ProductionCode.files.flatMap { file ->
            breaches(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("whole search list passes outside withContext", emptyList<String>(), breaking)
        TABLE.forEach { name ->
            assertTrue("$name still exists", ProductionCode.files.any { Regex("""fun (\w+\.)?$name\(""").containsMatchIn(it.text) })
        }
    }

    @Test fun theCheckFindsTheEarlierForm() {
        val earlier = """
            val results = filterCompatArchiveSearchItems(visibleSource, query, mode.name, terms)
            scope.launch { val merged = mergeCompatArchiveSearchItems(fetched, history, scope) }
        """
        assertEquals(2, breaches(earlier).size)
        val now = """
            LaunchedEffect(inputs) { val rows = withContext(AppDispatchers.parsing) { inputs.archiveSearchRows() } }
            fun archiveSearchRows(): List<ArchiveSearchItem> { return filterCompatArchiveSearchItems(source, query, mode, terms) }
            val merged = withContext(AppDispatchers.parsing) { mergeCompatArchiveSearchItems(fetched, history, scope) }
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    private fun breaches(code: String): List<String> {
        val allowed = mutableListOf<IntRange>()
        Regex("""withContext\([^{]*\{""").findAll(code).forEach { allowed += block(code, it.range.last) }
        TABLE.forEach { name ->
            Regex("""fun (\w+\.)?$name\([^{]*\{""").findAll(code).forEach { allowed += block(code, it.range.last) }
        }
        return TABLE.flatMap { name ->
            Regex("""\b$name\(""").findAll(code)
                .filterNot { call -> DEFINITION.containsMatchIn(code.substring(maxOf(0, call.range.first - 60), call.range.first)) }
                .filter { call -> allowed.none { call.range.first in it } }
                .map { name }
                .toList()
        }
    }

    private fun block(code: String, open: Int): IntRange {
        var depth = 0
        for (at in open until code.length) {
            when (code[at]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return open..at } }
        }
        return open until code.length
    }

    private companion object {
        val DEFINITION = Regex("""fun\s+(?:[\w<>, ]+\.)?$""")

        /** Each passes over a whole list (search rows, history or bodies, or a MIX's rows against its picture rules). */
        val TABLE = listOf(
            "planMixImageNgCandidates",
            "filterCompatArchiveSearchItems",
            "mergeCompatArchiveSearchItems",
            "archiveSearchRows",
            "mergeCompatCacheSearchResultsByTermMatches",
            "toshiakiCacheSearchTermMatchIndices",
            "cacheSearchRows",
        )
    }
}
