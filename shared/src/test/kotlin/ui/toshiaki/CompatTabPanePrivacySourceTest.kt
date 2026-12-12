package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompatTabPanePrivacySourceTest {
    @Test
    fun theTabPaneImagesFollowThePrivacyMode() {
        // Before: the tab pane drew the thumbnails as they are (1447423691).
        val root = java.io.File("src/main/kotlin/ui/toshiaki")
        val selector = java.io.File(root, "ToshiakiTabSelector.kt").readText()
        assertTrue(selector.contains(".toshiakiPrivacyImageEffect(privacyAlpha)"))
        val app = CompatAppSources.text()
        // Both the catalog's and the thread's tab pane get the value.
        assertEquals(2, Regex("""ToshiakiTabSelector\(\s*tabs = tabs,[^)]*?privacyAlpha = if \(\w+PrivacyEnabled\)""").findAll(app).count())
    }
}
