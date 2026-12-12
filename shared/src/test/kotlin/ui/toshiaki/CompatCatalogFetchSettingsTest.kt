package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.classic.classicCatalogFetchSettings

class CompatCatalogFetchSettingsTest {
    @Test
    fun mapsLegacyThreadChoicesToTwentyFiveRows() {
        val settings = classicCatalogFetchSettings(800)

        assertEquals(32, settings.columns)
        assertEquals(25, settings.rows)
        assertEquals(256, settings.titleLines)
        assertEquals(800, settings.approximateThreadCount)
    }

    @Test
    fun mapsTheFullLegacyRangeWithoutFallingBackToFiveColumns() {
        val settings = classicCatalogFetchSettings(3_000)

        assertEquals(120, settings.columns)
        assertEquals(25, settings.rows)
        assertEquals(3_000, settings.approximateThreadCount)
    }

    @Test
    fun preservesReferenceIntegerDivisionForNonMultipleOfTwentyFive() {
        val settings = classicCatalogFetchSettings(801)

        assertEquals(32, settings.columns)
        assertEquals(25, settings.rows)
        assertEquals(800, settings.approximateThreadCount)
    }

    @Test
    fun clampsInvalidPreferenceValuesToTheLegacyRange() {
        assertEquals(50, classicCatalogFetchSettings(1).approximateThreadCount)
        assertEquals(3_000, classicCatalogFetchSettings(9_999).approximateThreadCount)
    }
}
