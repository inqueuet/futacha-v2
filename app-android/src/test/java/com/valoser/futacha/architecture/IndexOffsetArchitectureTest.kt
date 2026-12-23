package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An index found by a search (`indexOfFirst`, `indexOfLast`, `indexOf`) is -1 when nothing matches. Used with an offset
 * (`getOrNull(index + 1)`, `list[index - 1]`) without a check, -1 + 1 is the first item: the volume key opened the first
 * tab, and toshiaki showed the first tab as the next of a thread whose tab was gone. The neighbour of an item is taken
 * with `neighborOf` (util/ListNeighbors.kt), or the index is checked within the lines after it.
 */
class IndexOffsetArchitectureTest {
    @Test fun aSearchedIndexIsCheckedBeforeAnOffset() {
        val found = ProductionCode.files.flatMap { file -> unchecked(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("searched indexes used with an offset, unchecked", emptyList<String>(), found.filterNot { it in KEPT })
        assertEquals("stale entries", emptyList<String>(), KEPT.keys.filterNot { it in found })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun moveThread(direction: Int) {
                val index = latestTabs.indexOfFirst { it.key == tabKey }
                latestTabs.getOrNull(index + direction)?.let { open(it) }
            }
            val tabIndex = tabs.indexOfFirst { it.key == tab.key }
            val previousTab = tabs.getOrNull(tabIndex - 1)
        """.trimIndent()
        assertEquals(listOf("index", "tabIndex"), unchecked(earlier))
        val checked = """
            val zero = data.indexOf(0)
            if (zero !in 1..79) throw Invalid()
            val key = data.copyOfRange(zero + 1, data.size)
            val at = items.indexOfFirst { it.id == id }
            if (at < 0) return
            val next = items.getOrNull(at + 1)
            val tab = tabs.neighborOf(1) { it.key == key }
        """.trimIndent()
        assertEquals(emptyList<String>(), unchecked(checked))
    }

    private companion object {
        /** Kept, each with why -1 is meant there. */
        val KEPT = mapOf(
            "RegionStepActions.kt: at" to "none chosen (-1) means the first region: (-1 + 1) % size is 0, as its note says",
        )

        private val SEARCH = Regex("""\bval\s+(\w+)\s*=\s*[\w.?()]*\.(?:indexOfFirst|indexOfLast|indexOf)\s*[({]""")

        /** The names of searched indexes used with an offset in the lines after them, with no check of -1 there. */
        fun unchecked(source: String): List<String> {
            val lines = blankCommentsAndStrings(source).split('\n')
            return lines.indices.mapNotNull { i ->
                val name = SEARCH.find(lines[i])?.groupValues?.get(1) ?: return@mapNotNull null
                val after = lines.subList(i, minOf(lines.size, i + 12)).joinToString("\n")
                val offset = Regex("""(?:getOrNull|elementAtOrNull|subList|removeAt|get)\s*\(\s*$name\s*[+-]|\[\s*$name\s*[+-]|%""")
                    .containsMatchIn(after) && Regex("""\b$name\s*[+-]\s*\w""").containsMatchIn(after)
                val checked = Regex(
                    """\b$name\s*(?:<\s*0|>=\s*0|==\s*-1|!=\s*-1|>\s*-1|>=\s*1|>\s*0|!in\b|\bin\b)|takeIf\s*\{\s*it\s*(?:>=|>|!=)""",
                ).containsMatchIn(after)
                name.takeIf { offset && !checked }
            }
        }
    }
}
