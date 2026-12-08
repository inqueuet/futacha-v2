package com.valoser.futacha.shared.ui.futaber

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * L-B10: what the screens leave to the system. Android's Back closes the board list (S27) and the manage panel (G36)
 * (look plan §1.6), and the catalog's menus are futaber's popovers (V29),
 * not Material's drop-down menu. The panel's dates are this mode's own form (V35), the shared one stays as it is.
 */
class FutaberPanelDrawerSourceTest {
    private fun source(name: String) = File("src/main/kotlin/ui/futaber/$name").readText()

    @Test
    fun androidBackClosesTheBoardListAndThePanel() {
        val app = source("FutaberApp.kt")
        assertTrue("if (drawerOpen) BackHandler(enabled = true) { drawerOpen = false }" in app)
        val panel = source("FutaberManagePanel.kt")
        assertTrue("FutaberBackHandler(onBack = onClose)" in panel)
        assertTrue(!Regex("(?<!Futaber)BackHandler\\(onBack = onClose\\)").containsMatchIn(panel))
    }

    @Test
    fun theCatalogMenusArePopoversAndThePanelDatesAreThisModesOwn() {
        val catalog = source("FutaberCatalog.kt")
        assertTrue("DropdownMenu" !in catalog)
        assertTrue("FutaberPopover(" in catalog)
        assertTrue("formatLastVisited" !in source("FutaberManagePanel.kt"))
        assertTrue("futaberPanelDate(" in source("FutaberManagePanel.kt"))
        // The board list's dialogs are futaber's alerts; Material's AlertDialog is gone from it.
        val drawer = source("FutaberBoardDrawer.kt")
        assertTrue("AlertDialog" !in drawer)
        assertTrue("FutaberAlert(" in drawer)
    }
}
