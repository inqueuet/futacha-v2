package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Text that opens a reply screen takes an unsent writing away only where the person chose so: "上書き" of the selection
 * dialog (the body), and 「消して引用だけにする」 of the quick quote (the whole writing). Every other way in goes after it.
 * Before, the quick quote replaced the body without being asked.
 */
class OpeningTextPlacementArchitectureTest {
    private val replacing = Regex("""\b(?:REPLACING|NEW_WRITING)_BY_THE_PERSONS_CHOICE\b""")

    @Test fun onlyThePersonsChoiceTakesTheUnsentWritingAway() {
        val uses = ProductionCode.files.filter { it.nameWithExtension != "ClassicPostActions.kt" }.mapNotNull { file ->
            val count = replacing.findAll(blankCommentsAndStrings(file.text)).count()
            if (count == 0) null else file.nameWithExtension to count
        }.sumByName()
        assertEquals(mapOf("ToshiakiThreadDialogs.kt" to 1, "ToshiakiQuickReply.kt" to 1), uses)
        fun text(name: String) = ProductionCode.files.single { it.nameWithExtension == name }.text
        val overwrite = text("ToshiakiThreadDialogs.kt").substringAfter("onOverwrite = {").substringBefore("onAppend = {")
        assertEquals("one use is the 上書き button", 1, replacing.findAll(overwrite).count())
        val chosen = text("ToshiakiQuickReply.kt").lineSequence().single { "QuickReplyUnsent.QUOTE_ONLY ->" in it }
        assertEquals("the other is the choice of the quick quote", 1, replacing.findAll(chosen).count())
    }
}
