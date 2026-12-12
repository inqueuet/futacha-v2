package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.ScreenSources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** audit2 S17B-02: としあき(仮)'s catalog volume-key scroll moves a screen within the list shown now. */
class CompatCatalogVolumeKeyScrollTest {
    @Test
    fun aPressMovesOneScreenWithinTheList() {
        assertEquals(20, toshiakiVolumeKeyScrollTarget(firstVisible = 10, visibleCount = 10, upward = false, itemCount = 100))
        assertEquals(0, toshiakiVolumeKeyScrollTarget(firstVisible = 5, visibleCount = 10, upward = true, itemCount = 100))
        assertEquals(99, toshiakiVolumeKeyScrollTarget(firstVisible = 95, visibleCount = 10, upward = false, itemCount = 100))
        assertEquals(1, toshiakiVolumeKeyScrollTarget(firstVisible = 0, visibleCount = 0, upward = false, itemCount = 100))
        assertEquals(0, toshiakiVolumeKeyScrollTarget(firstVisible = 0, visibleCount = 10, upward = false, itemCount = 0))
    }

    @Test
    fun theHandlerReadsTheListShownWhenTheKeyIsPressed() {
        // The handler is registered once per action, layout and board; it held the first, empty list.
        // The catalog's handler (Phase 14 stage 5: the catalog screen is in its own file).
        // The catalog screen's pieces (Phase 14 readability: its scaffold is in its own file).
        val app = ScreenSources.text(ScreenSources.TOSHIAKI_CATALOG)
        val start = app.indexOf("volumeKeys.register(volumeKeyOwner)")
        assertTrue(start >= 0)
        val handler = app.substring(start, app.indexOf("onDispose { volumeKeys.unregister(volumeKeyOwner) }", start))
        assertTrue("latestDisplayedCount" in handler, handler)
        assertTrue("displayedItems" !in handler, handler)
        assertTrue("val latestDisplayedCount by rememberUpdatedState(displayedItems.size)" in app)
    }
}
