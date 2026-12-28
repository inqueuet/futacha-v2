package com.valoser.futacha.shared.ui.toshiaki

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A setting ふたちゃ's settings show is read by ふたちゃ too. The two modes share one table of settings, so one added for
 * としあき（仮） appears in ふたちゃ as well, where changing it did nothing.
 */
class SharedCatalogSettingsReadTest {
    private val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }.associate { it.invariantSeparatorsPath to it.readText() }

    /** The table itself, the help, and the reading of old backups name every key without acting on it. */
    private val tables = listOf("ToshiakiSettingsModel.kt", "SettingsHelp.kt", "ClassicLegacyBackup.kt")

    private fun readOutsideToshiaki(key: String): Boolean {
        val constants = sources.values.flatMap { Regex("const val (\\w+)(?:: String)? = \"${Regex.escape(key)}\"").findAll(it).map { m -> m.groupValues[1] } }
        val named = Regex((listOf("\"(?:compat\\.\\w+\\.)?${Regex.escape(key)}\"") + constants.filter { it != "KEY" }.map { "\\b$it\\b" }).joinToString("|"))
        return sources.any { (path, text) ->
            "/ui/toshiaki/" !in path && tables.none(path::endsWith) &&
                text.lineSequence().any { (named.containsMatchIn(it) && "const val" !in it && !it.startsWith("import")) } ||
                // A key kept inside its own type is named by the type.
                "/ui/toshiaki/" !in path && "KEY" in constants && "ui/CatalogListPictureScale.kt" !in path && "CatalogListPictureScale.KEY" in text
        }
    }

    @Test fun everyCatalogAndThreadSettingFutachaShowsIsReadByIt() {
        val shown = listOf("catalog", "thread", "control").flatMap { path ->
            toshiakiSettingsGroups(path, modernPresentation = true).flatMap { it.second }.mapNotNull { it.preferenceKey }
        }.toSet()
        check(shown.size > 40) { "only ${shown.size} settings found" }
        assertEquals(READ_THROUGH_A_SHARED_PART, shown.filterNot(::readOutsideToshiaki).toSet())
    }

    private companion object {
        /** ふたちゃ calls the part of としあき（仮） that reads it: the reload on opening, and the shared picture viewer. */
        val READ_THROUGH_A_SHARED_PART = setOf("catalogThreadOpenWithReload", "controlViewerDoubleTapZoom")
    }
}
