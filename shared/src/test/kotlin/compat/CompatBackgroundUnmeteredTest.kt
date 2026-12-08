package com.valoser.futacha.shared.compat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatBackgroundUnmeteredTest {
    private val update = "compat.background.backgroundThreadUpdateCheck"
    private val exist = "compat.background.backgroundThreadExistCheck"

    @Test fun onlyWifiOnlyPartsWaitForAnUnmeteredNetwork() {
        assertTrue(compatBackgroundNeedsOnlyUnmetered(mapOf(update to "wifi")))
        assertTrue(compatBackgroundNeedsOnlyUnmetered(mapOf(update to "wifi", exist to "wifi")))
        assertFalse(compatBackgroundNeedsOnlyUnmetered(mapOf(update to "wifi", exist to "usually")))
        assertFalse(compatBackgroundNeedsOnlyUnmetered(mapOf(update to "usually")))
        // Nothing to do: no special constraint.
        assertFalse(compatBackgroundNeedsOnlyUnmetered(emptyMap()))
    }
}
