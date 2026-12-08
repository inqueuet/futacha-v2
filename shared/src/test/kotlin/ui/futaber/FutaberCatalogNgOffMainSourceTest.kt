package com.valoser.futacha.shared.ui.futaber

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * PST-02 / audit2 S12-02: the catalog NG rules (with ふたったー風 regular expressions) are applied on the parsing
 * dispatcher, never in composition - for the visible list and for 「消えたスレ」 alike.
 */
class FutaberCatalogNgOffMainSourceTest {
    private val catalog = File("src/main/kotlin/ui/futaber/FutaberCatalog.kt").readText()

    @Test
    fun everyCatalogRuleApplicationRunsOnTheParsingDispatcher() {
        val calls = Regex("futaberApplyCatalogRules\\(").findAll(catalog).map { it.range.first }.toList()
        assertEquals(2, calls.size, "the visible list and 消えたスレ")
        for (at in calls) {
            val before = catalog.substring(maxOf(0, at - 200), at)
            assertTrue("withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing)" in before, before)
        }
        assertTrue("val droppedItems = remember(" !in catalog)
    }
}
