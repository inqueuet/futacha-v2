package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A plan of what to remove (a trim, a prune, a purge, an eviction, a sweep) decides over every row, or not at all
 * (CLAUDE.md, ownership 4). A read cut by a limit before the decision decides from part of the rows: the tab trim read
 * the newest 20,000 tabs and took the oldest of those, while older tabs it never read stayed. A limited read inside such a
 * function reads one row past its limit and refuses when it got more (`limit = X + 1` and `.size > X`); a call of a read
 * whose limit has a default, with no `limit =`, is a cut read too. A removal that
 * decides in SQL over the whole table (`DELETE … NOT IN (SELECT … LIMIT ?)`) is no read into the code and is not looked at.
 */
class RemovalPlanReadsWholeArchitectureTest {
    private val removalPlan = Regex("""\bfun\s+(?:[\w.<>]+\.)?((?:trim|prune|purge|evict|sweep)\w*|plan\w*(?:Trim|Prune|Purge|Removal)\w*)\s*\(""")
    private val limitedRead = Regex("""\b\w+\([^()]*\blimit\s*=\s*([^,()]+?)\s*[,)]""")
    private val defaultLimit = Regex("""\bfun\s+(?:[\w.<>]+\.)?(\w+)\s*\([^)]*\blimit\s*:\s*Int\??\s*=""")

    /** "<file>:<plan>: <call>" → why the read is no removal's decision. */
    private val known = mapOf(
        "AndroidCompatibilityStore.kt:pruneCatalogGenerationsAndCountReplies: readTabs()" to
            "the read only updates each tab's reply count from the catalog, row by row, after the SQL removals; a row past " +
            "the screens' read is never shown",
    )

    private val code get() = ProductionCode.files.filter { it.extension == "kt" }

    private val readsWithADefaultLimit: Set<String> by lazy {
        code.flatMap { file -> defaultLimit.findAll(file.text).map { it.groupValues[1] } }.toSet()
    }

    private fun offenders(name: String, text: String, defaultLimited: Set<String> = readsWithADefaultLimit): List<String> =
        removalPlan.findAll(text).flatMap { plan ->
            val body = body(text, plan.range.last)
            val at = "$name:${plan.groupValues[1]}"
            val cut = limitedRead.findAll(body).mapNotNull { read ->
                val limit = read.groupValues[1].trim()
                val past = Regex("""^(\w+)\s*\+\s*1$""").find(limit)?.groupValues?.get(1)
                val refuses = past != null && Regex("""\.size\s*>\s*$past\b""").containsMatchIn(body)
                "$at: ${read.value.trim()}".takeUnless { refuses }
            }
            val byDefault = defaultLimited.asSequence().flatMap { read ->
                Regex("""\b$read\(([^()]*)\)""").findAll(body).filterNot { "limit" in it.groupValues[1] }.map { "$at: ${it.value}" }
            }
            cut + byDefault
        }.toList()

    @Test fun aRemovalPlanNeverDecidesFromACutRead() {
        val found = code.flatMap { offenders(it.nameWithExtension, it.text) }
        assertEquals("removal plans deciding from a read cut by a limit", emptyList<String>(), found - known.keys)
        assertEquals("known reads that are gone (take them off)", emptyList<String>(), (known.keys - found.toSet()).toList())
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            private fun ClassicSql.planTabTrim(extraExempt: Set<String> = emptySet()): Set<String> {
                val tabs = readTabs(limit = MAX_COMPAT_TAB_TRIM_READ_ROWS)
                return planSharedTabTrim(tabs, exempt, limit, views)
            }
        """.trimIndent()
        assertEquals(1, offenders("X.kt", earlier).size)
        val readsOnePast = """
            private fun ClassicSql.planTabTrim(): Set<String> {
                val tabs = readTabs(limit = rows + 1)
                if (tabs.size > rows) return emptySet()
                return planSharedTabTrim(tabs)
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), offenders("X.kt", readsOnePast))
        val onePastWithoutTheRefusal = """
            private fun ClassicSql.pruneRows(): Set<String> {
                val rows = readRows(limit = cap + 1)
                return rows.drop(10).toSet()
            }
        """.trimIndent()
        assertEquals(1, offenders("X.kt", onePastWithoutTheRefusal).size)
        val byTheDefault = """
            private fun ClassicSql.trimRows(): Set<String> = planRemoval(readRows())
        """.trimIndent()
        assertEquals(1, offenders("X.kt", byTheDefault, defaultLimited = setOf("readRows")).size)
    }

    /** The body of the function whose parameter list opens at [open]: a block, or an expression body to the next line start. */
    private fun body(text: String, open: Int): String {
        val afterParameters = closing(text, open, '(', ')') + 1
        val start = text.indexOfAny(charArrayOf('{', '='), afterParameters).takeIf { it >= 0 } ?: return ""
        if (text[start] == '{') return text.substring(start, closing(text, start, '{', '}'))
        val end = Regex("""\n(?=[A-Za-z@/])""").find(text, start)?.range?.first ?: text.length
        return text.substring(start, end)
    }

    private fun closing(text: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        for (i in start until text.length) {
            when (text[i]) { open -> depth++; close -> if (--depth == 0) return i }
        }
        return text.length - 1
    }
}
