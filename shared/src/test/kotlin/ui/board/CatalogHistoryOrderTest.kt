package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.ui.board.catalog.CatalogUiState
import com.valoser.futacha.shared.ui.board.catalog.catalogHistoryListFor
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * futacha keeps and saves a catalog as the history of the order now chosen only when it was loaded in that order: right
 * after the order changes the screen still holds the earlier order's list, which was saved under the new order.
 */
class CatalogHistoryOrderTest {
    @Test fun onlyAFinishedListLoadedInTheOrderNowChosenIsKept() {
        for (chosen in CatalogMode.entries) for (loaded in CatalogMode.entries) for (partial in listOf(false, true)) {
            val state = CatalogUiState.Success(CatalogPageContent(emptyList()), loadedFor = loaded, partial = partial)
            val expected = state.takeIf { loaded == chosen && !partial }
            assertEquals(expected, catalogHistoryListFor(state, chosen), "chosen $chosen, loaded $loaded, partial $partial")
        }
        assertEquals(null, catalogHistoryListFor(CatalogUiState.Loading, CatalogMode.default))
        assertEquals(null, catalogHistoryListFor(CatalogUiState.Error(), CatalogMode.default))
    }
}
