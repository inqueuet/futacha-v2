package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.CatalogItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.catalog.planCatalogHeadMetadataBatch

/** audit2 S06-03: the titles on screen are completed batch after batch, not only the first 12. */
class CatalogHeadMetadataBatchTest {
    private fun item(id: String) = CatalogItem(id, "https://may.2chan.net/b/res/$id.htm", null, null, null, replyCount = 1)

    @Test
    fun everyVisibleTitleIsTriedOnceInBatchesOfTwelve() {
        val visible = (1..30).map { "$it" }
        val byId = visible.associateWith(::item)
        val resolved = setOf("3", "4")
        val attempted = HashSet<String>()
        val batches = mutableListOf<List<String>>()
        while (true) {
            val batch = planCatalogHeadMetadataBatch(visible, byId, attempted) { it.id !in resolved }
            if (batch.isEmpty()) break
            batch.forEach { attempted += it.id }
            batches += batch.map(CatalogItem::id)
        }
        assertEquals(listOf(12, 12, 4), batches.map { it.size })
        assertEquals(visible - resolved, batches.flatten())
    }

    @Test
    fun aTitleThatStaysUnresolvedIsNotTriedAgainInTheSameStop() {
        val byId = mapOf("1" to item("1"))
        assertEquals(listOf("1"), planCatalogHeadMetadataBatch(listOf("1"), byId, emptySet()) { true }.map { it.id })
        assertTrue(planCatalogHeadMetadataBatch(listOf("1"), byId, setOf("1")) { true }.isEmpty())
    }
}
