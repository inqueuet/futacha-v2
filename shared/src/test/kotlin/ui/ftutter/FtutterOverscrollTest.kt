package com.valoser.futacha.shared.ui.ftutter

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FtutterOverscrollTest {
    @Test
    fun onlyAndroidLosesItsEdgeEffect() {
        assertTrue(ftutterRemovesOverscroll(disableStretch = true))
        assertFalse(ftutterRemovesOverscroll(disableStretch = false))
    }
}
