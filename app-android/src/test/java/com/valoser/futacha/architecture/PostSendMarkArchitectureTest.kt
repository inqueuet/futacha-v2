package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every post sent from a screen goes through the one record of sends ([com.valoser.futacha.shared.ui.picker.PostSendMarks]),
 * in every mode, and the form tells at its next opening what an earlier process left. Before, only futacha's forms had a
 * mark, and futacha's was written by watching the form (the request did not wait for it), so ふたったー・としあき・ふたばー
 * gave the text back after a kill with nothing said, and a second press posted it twice.
 *
 * - A screen file that sends a post (createThread, replyToThread, performThreadReplyAction) sends it under the record
 *   (`whileSending`), unless it is the helper that every reply send calls ([helpers]).
 * - Each mode's key is used both by the send and by the opening's read, so the two name the same form.
 * - Each mode ends an accepted send's record once its draft is cleared (`sentDraftCleared`): without it, every post
 *   that went is told as "sent" at the next opening.
 */
class PostSendMarkArchitectureTest {
    private val sends = Regex("""\.createThread\(|\.replyToThread\(|(?<!fun )performThreadReplyAction\(""")
    private val recorded = Regex("""whileSending(Throwing)?\s*[({]""")

    /** The reply helper: its callers send under the record. */
    private val helpers = setOf("ThreadActionRunnerSupport.kt")

    /** Each mode's key function, and how its opening reads the record. */
    private val keyFunctions = mapOf(
        "ftutter" to "ftutterPostSendKey(",
        "toshiaki" to "toshiakiPostSendKey(",
        "futaber" to "futaberPostSendKey(",
    )

    /** Each mode's folder: an accepted send's record is ended there. */
    private val modeFolders = listOf("/kotlin/ui/ftutter/", "/kotlin/ui/toshiaki/", "/kotlin/ui/futaber/", "/kotlin/ui/board/")

    private val screenFiles by lazy {
        ProductionCode.files.filter { it.path.replace('\\', '/').contains("/kotlin/ui/") }
    }

    @Test fun everyPostFromAScreenIsRecorded() {
        val sending = screenFiles.filter { sends.containsMatchIn(it.text) }
        assertTrue("found only ${sending.size} send files", sending.size >= 6)
        val unrecorded = sending.filterNot { it.nameWithExtension in helpers || recorded.containsMatchIn(it.text) }
            .map { it.nameWithExtension }
        assertEquals("screen files that send a post unrecorded", emptyList<String>(), unrecorded)
        val names = sending.map { it.nameWithExtension }.toSet()
        assertEquals("helpers in the table that no longer send", emptySet<String>(), helpers - names)
    }

    @Test fun eachModeTellsTheFormItsRecordNames() {
        val missing = keyFunctions.flatMap { (mode, key) ->
            val users = screenFiles.filter { it.text.contains(key) }.map { it.text }
            listOfNotNull(
                "$mode: no send uses $key".takeUnless { users.any { text -> Regex("""whileSending\(\s*${Regex.escape(key)}""").containsMatchIn(text) } },
                "$mode: no opening notice uses $key".takeUnless { users.any { text -> Regex("""PostSendLeftoverNotice\([^\n]*${Regex.escape(key)}""").containsMatchIn(text) } },
            )
        }
        assertEquals(emptyList<String>(), missing)
        // futacha: the send records through the form's record, which its draft persistence fills and reads.
        val persistence = screenFiles.single { it.nameWithExtension == "FutachaDraftPersistence.kt" }.text
        assertTrue("futacha's persistence fills the form's record", persistence.contains("record.keptBy(sendMarks"))
        assertTrue("futacha's persistence reads what an earlier process left", persistence.contains(".leftover(sendKey)"))
    }

    /**
     * futacha's sends go through the record of their screen, which the form's draft persistence fills: a record made
     * anywhere else is one nothing fills, and the send would go unrecorded.
     */
    @Test fun futachaSendsUseTheirScreensRecord() {
        val makers = screenFiles.filter { it.text.contains("FutachaSendRecord()") }.map { it.nameWithExtension }.toSet()
        assertEquals("files that make a send record", setOf("ThreadScreen.kt", "CatalogScreen.kt"), makers)
        for (name in listOf("ThreadScreenReplyExecutionSupport.kt", "CatalogScreenExecutionSupport.kt")) {
            assertTrue("$name sends through its screen's record", screenFiles.single { it.nameWithExtension == name }.text.contains("sendRecord.whileSending"))
        }
    }

    @Test fun eachModeEndsAnAcceptedSendsRecord() {
        val missing = modeFolders.filterNot { folder ->
            screenFiles.any { it.path.replace('\\', '/').contains(folder) && it.text.contains("sentDraftCleared(") }
        }
        assertEquals("modes that never end an accepted send's record", emptyList<String>(), missing)
    }
}
