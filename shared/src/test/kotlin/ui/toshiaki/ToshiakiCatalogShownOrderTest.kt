package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.model.CatalogItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The catalog's list is shown only for the order the person has asked for now: a load for an order left since (the
 * cache, a refresh, its committed snapshot, an earlier generation) never replaces the list of the order now chosen,
 * whichever of them ends last.
 */
class ToshiakiCatalogShownOrderTest {
    private val orders = ClassicCatalogSort.entries.flatMap { sort ->
        (listOf<ToshiakiCatalogExtraMode?>(null) + ToshiakiCatalogExtraMode.entries).map { ToshiakiCatalogOrder(sort, it) }
    }

    private fun listOf(order: ToshiakiCatalogOrder) = listOf(
        CatalogItem(id = "$order", threadUrl = "https://may.2chan.net/b/res/1.htm", title = null, thumbnailUrl = null, fullImageUrl = null, replyCount = 0),
    )

    @Test fun aLoadShowsItsListOnlyForTheOrderAskedForNow() {
        for (asked in orders) for (loaded in orders) {
            val state = ToshiakiCatalogLoadState(ClassicCatalogPreference("may/b"))
            state.askedOrder = { asked }
            val before = listOf(asked)
            state.showIfAsked(asked, before)
            var alongside = 0
            val shown = state.showIfAsked(loaded, listOf(loaded)) { alongside++ }
            assertEquals(asked == loaded, shown, "asked $asked, loaded $loaded")
            assertEquals(if (shown) listOf(loaded) else before, state.items, "asked $asked, loaded $loaded")
            assertEquals(if (shown) 1 else 0, alongside, "the fields shown with the list follow it: asked $asked, loaded $loaded")
        }
    }

    /** Refresh in A, pick B (shown from its cache with no load queued), then A's result and its snapshot land. */
    @Test fun anEarlierOrdersRefreshEndingAfterAPickLeavesThePickedList() {
        val a = ToshiakiCatalogOrder(ClassicCatalogSort.CATALOG, null)
        val b = ToshiakiCatalogOrder(ClassicCatalogSort.NEW, null)
        var asked = a
        val state = ToshiakiCatalogLoadState(ClassicCatalogPreference("may/b"))
        state.askedOrder = { asked }
        assertTrue(state.showIfAsked(a, listOf(a)))
        asked = b
        assertTrue(state.showIfAsked(b, listOf(b)), "B's cache")
        assertFalse(state.showIfAsked(a, listOf(a)), "A's refresh")
        assertFalse(state.showIfAsked(a, listOf(a)), "A's committed snapshot")
        assertEquals(listOf(b), state.items)
    }

    @Test fun nothingIsShownBeforeTheScreenSaysWhatIsAsked() {
        val state = ToshiakiCatalogLoadState(ClassicCatalogPreference("may/b"))
        for (order in orders) assertFalse(state.showIfAsked(order, listOf(order)))
        assertEquals(emptyList(), state.items)
    }
}
