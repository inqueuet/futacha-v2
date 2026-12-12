package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.*

class CompatCatalogEntryRefreshTest {
    @Test fun entryOnlySeparatesExplicitOpeningFromReturningToACachedCatalog() {
        assertTrue(toshiakiCatalogShouldReload(true, false, true, true, false))
        assertFalse(toshiakiCatalogShouldReload(true, true, true, false, false))
        assertTrue(toshiakiCatalogShouldReload(false, false, true, false, false))
        assertTrue(toshiakiCatalogShouldReload(true, false, true, false, true))
        assertFalse(toshiakiCatalogShouldReload(true, false, false, true, false))
        assertTrue(toshiakiCatalogShouldReload(true, true, false, false, false))
    }
}
