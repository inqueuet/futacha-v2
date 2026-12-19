package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A backup file that holds a part of the store is taken out of the store's data before its size is checked
 * (`exportSettingsBackupPart`). Splitting the whole store's file, encoded once under the size limit, let a large part
 * of the other file stop it, and dropped the tab marks first.
 *
 * The rule, over the production code: no file of the store's whole export is decoded to be split
 * (`decodeCompatSettingsBackup(…exportSettingsBackup())`).
 */
class BackupPartsArchitectureTest {
    private val wholeThenSplit = Regex("""decodeCompatSettingsBackup\s*\(\s*[\w.]*exportSettingsBackup\s*\(\s*\)""")

    private fun found(name: String, text: String) = wholeThenSplit.findAll(text).map { "$name: ${it.value}" }.toList()

    @Test
    fun aPartOfTheStoreIsTakenOutBeforeItsSizeIsChecked() {
        assertEquals(emptyList<String>(), ProductionCode.files.flatMap { found(it.nameWithExtension, blankCommentsAndStrings(it.text)) })
    }

    @Test
    fun theRuleFindsTheEarlierForm() {
        assertEquals(1, found("X.kt", "encodeCompatSettingsBackup(decodeCompatSettingsBackup(store.exportSettingsBackup()).settingsOnly())").size)
        assertEquals(1, found("X.kt", "encodeCompatWatchNgBackup(decodeCompatSettingsBackup(store.exportSettingsBackup()))").size)
        assertEquals(0, found("X.kt", "store.exportSettingsBackupPart(SettingsBackupPart.SETTINGS)").size)
    }
}
