package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An item called ブラウザ opens the browser. としあき(仮)'s thread handed its menus the opener of a link in a post, which
 * shows a thread of a registered board in the app, so 「URL → ブラウザ」 only opened the tab the person was in. Where a screen
 * has such an opener (`onOpenInlineUrl`), its menus take the browser as a type of its own (`BrowserOpener`), and this
 * checks that each browser item uses it.
 */
class BrowserItemArchitectureTest {
    private val item = Regex("""("url_browser" ->|onBrowser = )""")

    @Test
    fun everyBrowserItemOfTheThreadScreenOpensTheBrowser() {
        val items = ProductionCode.files.filter { it.name.startsWith("ToshiakiThread") }
            .flatMap { file -> file.text.lines().filter { item.containsMatchIn(it) }.map { file.name to it.trim() } }
        assertEquals("the browser items this test knows: $items", 2, items.size)
        assertEquals(emptyList<Any>(), items.filterNot { "openInBrowser(" in it.second })
    }
}
