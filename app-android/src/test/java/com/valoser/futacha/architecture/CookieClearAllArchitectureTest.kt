package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every place that shows the Cookie screen is listed with when it offers clearing every cookie (CookieClearAll, a
 * parameter with no default). futacha's offer it always: the WebView's store may hold cookies its list never shows.
 * The frozen modes keep the look they had (only while cookies are listed) until their owner decides; a new place
 * fails here until it is listed.
 */
class CookieClearAllArchitectureTest {
    private val call = Regex("""\bCookieManagementScreen\(""")
    private val choice = Regex("""clearAll\s*=\s*(?:[\w.]+\.)?CookieClearAll\.(\w+)""")

    /** Path end → the choice and why. */
    private val places = mapOf(
        "ui/board/boards/BoardManagementComponents.kt" to ("Always" to "futacha's board list"),
        "ui/board/catalog/CatalogScreenHostComponents.kt" to ("Always" to "futacha's catalog"),
        "ui/board/thread/ThreadScreenOverlayHost.kt" to ("Always" to "futacha's thread"),
        "ui/futaber/FutaberSettingsScreen.kt" to ("WhileListed" to "frozen futaber: its look kept, owner to decide"),
        "ui/ftutter/FtutterSettingsHost.kt" to ("WhileListed" to "frozen ftutter: its look kept, owner to decide"),
    )

    @Test fun everyCookieScreenIsListedWithItsChoice() {
        val found = ProductionCode.files
            .filter { !it.path.endsWith("/CookieManagementScreen.kt") && call.containsMatchIn(it.text) }
            .associate { file ->
                val key = places.keys.firstOrNull { file.path.endsWith(it) } ?: file.path
                key to choice.findAll(file.text).map { it.groupValues[1] }.toList()
            }
        assertEquals(places.mapValues { listOf(it.value.first) }, found)
    }

    @Test fun theRuleFindsAnUnlistedOrChangedChoice() {
        assertEquals(listOf("WhileListed"), choice.findAll("CookieManagementScreen(onBack = b, repository = r, clearAll = com.x.CookieClearAll.WhileListed)").map { it.groupValues[1] }.toList())
        assertEquals(emptyList<String>(), choice.findAll("CookieManagementScreen(onBack = b, repository = r)").map { it.groupValues[1] }.toList())
    }
}
