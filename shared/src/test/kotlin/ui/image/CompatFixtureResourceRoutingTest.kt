package com.valoser.futacha.shared.ui.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompatFixtureResourceRoutingTest {
    private val pkg = "com.valoser.futacha"

    // Audit 40: every image address was turned into a string and split, though only this app's resource addresses
    // are ever served by the fixture fetcher.
    @Test fun onlyThisAppsResourceAddressesAreTakenApart() {
        assertEquals("drawable" to "tutorial_board", compatFixtureResourceTypeAndName("android.resource://$pkg/drawable/tutorial_board", pkg))
        assertNull(compatFixtureResourceTypeAndName("https://may.2chan.net/b/src/1.jpg", pkg))
        assertNull(compatFixtureResourceTypeAndName("content://media/external/images/1", pkg))
        assertNull(compatFixtureResourceTypeAndName("android.resource://other.app/drawable/x", pkg))
        assertNull(compatFixtureResourceTypeAndName("android.resource://$pkg.evil/drawable/x", pkg))
        assertNull(compatFixtureResourceTypeAndName("android.resource://$pkg/2131230720", pkg))
        assertNull(compatFixtureResourceTypeAndName("android.resource://$pkg/drawable/", pkg))
        assertNull(compatFixtureResourceTypeAndName("android.resource://$pkg/drawable/a/b", pkg))
    }
}
