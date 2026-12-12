package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatBackgroundUnmeteredTest {
    private val update = "compat.background.backgroundThreadUpdateCheck"
    private val exist = "compat.background.backgroundThreadExistCheck"

    @Test fun onlyWifiOnlyPartsWaitForAnUnmeteredNetwork() {
        assertTrue(classicBackgroundNeedsOnlyUnmetered(mapOf(update to "wifi")))
        assertTrue(classicBackgroundNeedsOnlyUnmetered(mapOf(update to "wifi", exist to "wifi")))
        assertFalse(classicBackgroundNeedsOnlyUnmetered(mapOf(update to "wifi", exist to "usually")))
        assertFalse(classicBackgroundNeedsOnlyUnmetered(mapOf(update to "usually")))
        // Nothing to do: no special constraint.
        assertFalse(classicBackgroundNeedsOnlyUnmetered(emptyMap()))
    }
}
