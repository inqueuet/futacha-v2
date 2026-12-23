package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Text that opens a reply screen replaces an unsent body only where the person chose "上書き" (the one button of the
 * selection dialog). Every other way in (a quick quote, an added quote) goes after it. Before, the quick quote replaced
 * the body without being asked.
 */
class OpeningTextPlacementArchitectureTest {
    private val replacing = Regex("""\bREPLACING_BY_THE_PERSONS_CHOICE\b""")

    @Test fun onlyThePersonsOverwriteChoiceReplacesTheUnsentBody() {
        val uses = ProductionCode.files.filter { it.nameWithExtension != "ClassicPostActions.kt" }.mapNotNull { file ->
            val count = replacing.findAll(blankCommentsAndStrings(file.text)).count()
            if (count == 0) null else file.nameWithExtension to count
        }.sumByName()
        assertEquals(mapOf("ToshiakiThreadDialogs.kt" to 1), uses)
        val dialogs = ProductionCode.files.single { it.nameWithExtension == "ToshiakiThreadDialogs.kt" }.text
        val overwrite = dialogs.substringAfter("onOverwrite = {").substringBefore("onAppend = {")
        assertEquals("the one use is the 上書き button", 1, replacing.findAll(overwrite).count())
    }
}
