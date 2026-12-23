package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A board's catalog settings are stored whole, so a write must start from the stored ones. The としあき(仮) screen held the
 * defaults until its read came back, and when that read failed, the next change of one setting stored the defaults over all
 * the others. The screen's writes go through `ToshiakiCatalogLoadState.storePreference`, which refuses until they are read.
 */
class CatalogPreferenceWriteArchitectureTest {
    /** The files that write the settings, with what makes the written value start from the stored one. */
    private val writers = mapOf(
        "ToshiakiCatalogStates.kt" to "storePreference refuses until the stored settings are read",
        "ToshiakiCatalogExtraMode.kt" to "copies the settings it was given by a read of the store",
        "ToshiakiBackupSupport.kt" to "copies the settings read from the store in the same step",
        "FutaberCatalogModes.kt" to "offers a change only once its own read of the store gave the settings",
        "FutachaCatalogFeatures.kt" to "changes the settings its own read of the store gave",
    )

    @Test fun theCatalogSettingsAreWrittenOnlyFromTheStoredOnes() {
        val found = ProductionCode.files
            .filter { file -> "/classic/" !in file.path && "/state/classicstore/" !in file.path && Regex("""\bsaveCatalogPreference\s*\(""").containsMatchIn(blankCommentsAndStrings(file.text)) }
            .map { it.nameWithExtension }.toSet()
        assertEquals(writers.keys, found)
    }
}
