package com.valoser.futacha.shared.ui.ftutter

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * audit2 S14B-02: FtutterTheme draws an opaque band of the navigation bar's height over the bottom. The gesture, tablet,
 * hidden/NG, NG-type and NG-list screens kept no room for it, so their last row stayed under the band.
 */
class FtutterNavigationBarRoomSourceTest {
    private fun source(name: String) = File("src/main/kotlin/ui/ftutter/$name").readText()

    @Test
    fun theFiveListsKeepRoomForTheNavigationBar() {
        val unpadded = Regex("""LazyColumn\(Modifier\.fillMaxSize\(\)(?!\.navigationBarsPadding\(\))""")
        for (name in listOf("FtutterSettingsScreens.kt", "FtutterNg.kt", "FtutterCatalog.kt")) {
            assertEquals(emptyList(), unpadded.findAll(source(name)).map { it.value }.toList(), name)
        }
        val padded = Regex("""LazyColumn\(Modifier\.fillMaxSize\(\)\.navigationBarsPadding\(\)""")
        assertEquals(2, padded.findAll(source("FtutterSettingsScreens.kt")).count())
        assertEquals(2, padded.findAll(source("FtutterNg.kt")).count())
        assertEquals(1, padded.findAll(source("FtutterCatalog.kt")).count())
    }
}
