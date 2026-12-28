package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/** A window the modes share (「板をまとめて見る」) hides by the NG of the mode it is opened in: each root names its own. */
class SharedWindowNgArchitectureTest {
    private val root = Regex("""PrivacyModeHost\([^\n]*ngPolicy = [\w.]*MixModePolicy\.(\w+)""")

    @Test fun everyModesRootNamesItsOwnNg() {
        val told = ProductionCode.files.flatMap { file -> root.findAll(file.text).map { file.nameWithExtension to it.groupValues[1] } }.sortedBy { it.first }
        assertEquals(listOf("FtutterRuntimeHost.kt" to "FTUTTER", "FutaberRuntimeHost.kt" to "FUTABER", "FutachaSharedFeatures.kt" to "FUTACHA", "ToshiakiApp.kt" to "COMPAT"), told)
    }
}
