package com.valoser.futacha.shared.ui.compat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** audit2 S17B-02: としあき(仮)'s catalog volume-key scroll moves a screen within the list shown now. */
class CompatCatalogVolumeKeyScrollTest {
    @Test
    fun aPressMovesOneScreenWithinTheList() {
        assertEquals(20, compatVolumeKeyScrollTarget(firstVisible = 10, visibleCount = 10, upward = false, itemCount = 100))
        assertEquals(0, compatVolumeKeyScrollTarget(firstVisible = 5, visibleCount = 10, upward = true, itemCount = 100))
        assertEquals(99, compatVolumeKeyScrollTarget(firstVisible = 95, visibleCount = 10, upward = false, itemCount = 100))
        assertEquals(1, compatVolumeKeyScrollTarget(firstVisible = 0, visibleCount = 0, upward = false, itemCount = 100))
        assertEquals(0, compatVolumeKeyScrollTarget(firstVisible = 0, visibleCount = 10, upward = false, itemCount = 0))
    }

    @Test
    fun theHandlerReadsTheListShownWhenTheKeyIsPressed() {
        // The handler is registered once per action, layout and board; it held the first, empty list.
        val app = File("src/main/kotlin/ui/compat/CompatibilityApp.kt").readText()
        val start = app.indexOf("CompatVolumeKeyBus.register(volumeKeyOwner)")
        assertTrue(start >= 0)
        val handler = app.substring(start, app.indexOf("onDispose { CompatVolumeKeyBus.unregister(volumeKeyOwner) }", start))
        assertTrue("latestDisplayedCount" in handler, handler)
        assertTrue("displayedItems" !in handler, handler)
        assertTrue("val latestDisplayedCount by rememberUpdatedState(displayedItems.size)" in app)
    }
}
