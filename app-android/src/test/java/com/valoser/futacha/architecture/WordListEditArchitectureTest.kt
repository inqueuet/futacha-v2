package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The app's own edits of the NG and watch word lists go through the store's update... (or decide...), which re-applies
 * the edit to the latest stored list under one lock. A whole list written with set... after reading it lost a change made
 * in between (an AI command's add against a word removed in the sheet, the catalog title NG against another screen).
 * The store's set... stay for tests and imports, which do not start from the stored list.
 */
class WordListEditArchitectureTest {
    private val wholeWrite = Regex("""\.(setNgHeaders|setNgWords|setCatalogNgWords|setWatchWords|setBoardWatchWords)\(""")

    /** The store itself, and its storage under it. */
    private val allowed = setOf("AppStateStore.kt", "AppStatePreferenceOperationsSupport.kt")

    @Test fun noWordListIsWrittenWholeOutsideTheStore() {
        val found = ProductionCode.files.filter { it.nameWithExtension !in allowed }.flatMap { file ->
            val text = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(file.text)
            wholeWrite.findAll(text).map { "${file.nameWithExtension}:${it.groupValues[1]}" }.toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val words = inputs.stateStore.watchWords.first().appendDistinct(word)
            inputs.stateStore.setWatchWords(words)
            stateStore.setBoardWatchWords(keys, perBoard.boardSetting(keys).orEmpty().futaberAppendDistinct(effect.word))
            store.setCatalogNgWords(result.words)
        """
        assertEquals(listOf("setWatchWords", "setBoardWatchWords", "setCatalogNgWords"),
            wholeWrite.findAll(earlier).map { it.groupValues[1] }.toList())
    }
}
