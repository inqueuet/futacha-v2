package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A draft is written only from what its writer owns, decided against the row as it is in the same write:
 *
 * - The clear after a send takes the draft only while it still holds the sent text, in every mode that clears one
 *   (ふたったー's `clearSent`, ふたばー風's `futaberDiscardSentDraft`, としあき(仮)'s `removeSentToshiakiDraft`).
 *   Before, each took whatever the draft held by then.
 * - ふたったー's sheet does not write back the draft it opened with unchanged (`storedAtOpen`).
 * - ふたちゃ's draft write goes only through `changeDraft` / `changeBuildDraft`, where the delete key and a picture the
 *   form did not change are the row's as it is. Before, it saved its own copy read earlier over them.
 */
class SentDraftClearArchitectureTest {
    private fun file(name: String) = ProductionCode.files.single { it.nameWithExtension == name }.text

    @Test fun aClearAfterASendTakesOnlyTheSentText() {
        val emptySaves = ProductionCode.files.filter { it.text.contains(Regex("""\.save\(FtutterDraft\(\)""")) }.map { it.nameWithExtension }
        assertEquals("ふたったー's clears that write an empty draft over whatever is stored", emptyList<String>(), emptySaves)
        val hosts = file("FtutterAppHosts.kt")
        assertTrue("the app's saver clears only the sent draft", hosts.contains("override suspend fun clearSent(sent: FtutterDraft)") && hosts.contains("ftutterDraftStillSent("))
        // An open sheet and one that is gone both clear through it, so the record of the send ends there, for both.
        val clear = hosts.substringAfter("override suspend fun clearSent(").substringBefore("override val storedAtOpen")
        assertTrue("the clear ends the record of the send itself", clear.contains("sentDraftCleared("))
        assertEquals("other ends of the record in ふたったー", 1, ProductionCode.files.filter { "/ui/ftutter/" in it.path.replace('\\', '/') }
            .sumOf { Regex("""sentDraftCleared\(""").findAll(it.text).count() })
        assertTrue("what the send found stored is the last draft kept, not the one read at the opening", hosts.contains("storedAtSend[0] = knownStored[0]"))
        assertTrue("the app's saver says what it opened with", hosts.contains("override val storedAtOpen"))
        assertTrue("the sheet's autosave starts from what was stored", file("FtutterPost.kt").contains("FtutterDraftAutosave(currentSaveDraft.storedAtOpen)"))
        val futaber = file("FutaberApp.kt")
        assertTrue("ふたばー風 clears only the sent draft", futaber.contains("futaberDiscardSentDraft(") && !futaber.contains("futaberDiscardDraft("))
        val toshiaki = file("ToshiakiPostActions.kt")
        assertTrue("としあき(仮) clears only the sent draft", toshiaki.contains("removeSentToshiakiDraft(store,"))
        assertTrue("としあき(仮) removes no draft by hand", !Regex("""store\.delete(Build)?Draft\(""").containsMatchIn(toshiaki))
    }

    @Test fun futachaWritesItsDraftOnlyAgainstTheRowAsItIs() {
        val persistence = file("FutachaDraftPersistence.kt")
        val direct = Regex("""\.(saveDraft|saveBuildDraft|deleteDraft|deleteBuildDraft)\(""").findAll(persistence).map { it.value }.toList()
        assertEquals("ふたちゃ's draft writes that do not see the row", emptyList<String>(), direct)
        assertTrue(persistence.contains("store.changeDraft(") && persistence.contains("store.changeBuildDraft("))
    }
}
