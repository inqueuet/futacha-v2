package com.valoser.futacha.shared.util

import androidx.compose.runtime.saveable.SaverScope
import com.valoser.futacha.shared.ui.board.FutachaDraftFields
import com.valoser.futacha.shared.ui.board.FutachaFormAtRead
import com.valoser.futacha.shared.ui.board.mergeFutachaDraftFields
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A body is never cut by the saved state: a long one comes back whole after the process was killed (from its private
 * file), and when it cannot, the text says how much was lost. A search word may be cut, never in half a character.
 */
class SavedTextFilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = SaverScope { true }
    private lateinit var folder: File

    @Before fun install() {
        folder = temporary.newFolder("saved-texts")
        SavedTextFiles.install(folder)
        idle()
    }

    @After fun uninstall() = SavedTextFiles.uninstall()

    private fun idle() = runBlocking { SavedTextFiles.idle() }
    private fun save(text: String): List<*> = with(BoundedSavedText) { scope.save(text) } as List<*>

    /** What a killed process leaves: the saved state only (its own copy of the text is gone). */
    private fun killed(saved: List<*>) { OversizedSavedValues.take(saved[1] as String) }

    private fun body(length: Int) = buildString { while (this.length < length) append("返信本文😀") }.take(length)

    @Test fun aLongBodyComesBackWholeAfterAKillAtEveryLengthAroundTheLimit() {
        for (length in listOf(SAVED_TEXT_MAX_CHARS + 1, SAVED_TEXT_MAX_CHARS + 2, 5_000, SavedTextFiles.MAX_CHARS)) {
            val text = body(length)
            val saved = save(text)
            idle()
            killed(saved)
            assertEquals(text, BoundedSavedText.restore(saved), "length $length")
        }
        // Up to the limit it is saved as itself.
        for (length in listOf(1, SAVED_TEXT_MAX_CHARS - 1, SAVED_TEXT_MAX_CHARS)) {
            val text = body(length)
            assertEquals(text, with(BoundedSavedText) { scope.save(text) })
        }
    }

    @Test fun aBodyTooLongForAFileSaysWhatWasLostAfterAKill() {
        val text = body(SavedTextFiles.MAX_CHARS + 1)
        val saved = save(text)
        idle()
        killed(saved)
        val restored = BoundedSavedText.restore(saved)!!
        assertEquals(text.take(SAVED_TEXT_MAX_CHARS), startOfTextWithLostRest(restored))
        assertEquals(0, folder.listFiles().orEmpty().size, "nothing was written for it")
        // The length is checked before the text is hashed: no key is made for a text no file will keep (the hash of a
        // pasted million characters ran on the main thread at each save).
        assertNull(saved[2], "no file key")
        for (length in listOf(SavedTextFiles.MAX_CHARS + 1, 1_000_000)) assertNull(SavedTextFiles.keep(body(length)), "length $length")
        assertTrue(SavedTextFiles.keep(body(SavedTextFiles.MAX_CHARS)) != null)
    }

    private fun saveSecret(text: String): Any? = with(SecretSavedText) { scope.save(text) }

    /** A password or a delete key is never written to a file, at any length; past the limit it is never cut either. */
    @Test fun aSecretIsNeverWrittenToAFileAndNeverComesBackCut() {
        for (length in listOf(1, SAVED_TEXT_MAX_CHARS, SAVED_TEXT_MAX_CHARS + 1, 5_000, SavedTextFiles.MAX_CHARS, SavedTextFiles.MAX_CHARS + 1)) {
            val text = body(length)
            val saved = saveSecret(text)
            idle()
            assertEquals(0, folder.listFiles().orEmpty().size, "length $length: no file")
            if (length <= SAVED_TEXT_MAX_CHARS) {
                assertEquals(text, saved, "length $length: saved as itself")
                continue
            }
            val form = saved as List<*>
            assertFalse(form.any { it is String && it.isNotEmpty() && text.startsWith(it) }, "length $length: no part of it is saved")
            assertEquals(text, SecretSavedText.restore(form), "length $length: whole in the same process")
            val again = saveSecret(text) as List<*>
            killed(again)
            assertEquals("", SecretSavedText.restore(again), "length $length: empty after a kill, never cut")
        }
    }

    @Test fun withoutItsFileTheBodySaysWhatWasLostAndNeverSplitsACharacter() {
        val text = "あ".repeat(SAVED_TEXT_MAX_CHARS - 1) + "😀" + "続き".repeat(100)
        val saved = save(text)
        idle()
        killed(saved)
        File(folder, SavedTextFiles.keyOf(text) + ".txt").delete()
        val restored = BoundedSavedText.restore(saved)!!
        val start = startOfTextWithLostRest(restored)!!
        assertEquals("あ".repeat(SAVED_TEXT_MAX_CHARS - 1), start, "the emoji is not split in two")
        assertTrue(restored.endsWith(savedTextLostNote(text.length - start.length)))
    }

    /** A file cut by a kill, or other content under the name, is never taken for the text. */
    @Test fun aFileThatIsNotTheWholeTextIsNeverTaken() {
        val text = body(10_000)
        val named = File(folder, SavedTextFiles.keyOf(text) + ".txt")
        val others = listOf(
            "" to "empty",
            text.take(1) to "one character",
            text.take(text.length / 2) to "half",
            text.dropLast(1) to "all but one",
            text.reversed() to "same length, other characters",
            text + "x" to "one more",
        )
        for ((content, what) in others) {
            val saved = save(text)
            idle()
            killed(saved)
            named.writeText(content)
            val restored = BoundedSavedText.restore(saved)!!
            assertTrue(startOfTextWithLostRest(restored) != null, "$what was taken for the text")
        }
    }

    @Test fun aFileLeftHalfWrittenIsTidiedAtTheNextStartAndNeverTaken() {
        val text = body(3_000)
        val cut = File(folder, "tmp_123.tmp").apply { writeText(text.take(100)) }
        SavedTextFiles.install(folder)
        idle()
        assertFalse(cut.exists())
        assertNull(SavedTextFiles.read(SavedTextFiles.keyOf(text), text.length))
    }

    /** The process keeps at most 8 long values; one pushed out still comes back whole from its file. */
    @Test fun aBodyPushedOutOfTheProcessComesBackFromItsFile() {
        val text = body(4_000)
        val saved = save(text)
        idle()
        repeat(OVERSIZED_SAVED_VALUES_MAX + 1) { OversizedSavedValues.put("other $it") }
        assertEquals(text, BoundedSavedText.restore(saved))
    }

    @Test fun aSentOrClearedBodyLeavesNoFile() {
        val text = body(4_000)
        val _ = save(text)
        idle()
        val named = File(folder, SavedTextFiles.keyOf(text) + ".txt")
        assertTrue(named.exists())
        SavedTextFiles.forget(text)
        idle()
        assertTrue(named.exists(), "another form may hold the same text")
        SavedTextFiles.install(folder) { System.currentTimeMillis() + SavedTextFiles.FORGOTTEN_AGE_MILLIS / 2 }
        idle()
        assertTrue(named.exists())
        SavedTextFiles.install(folder) { System.currentTimeMillis() + SavedTextFiles.FORGOTTEN_AGE_MILLIS + 60_000 }
        idle()
        assertFalse(named.exists(), "it goes a day later")
    }

    /** Two forms hold the same long text and one is sent: the other still gets it back whole after a kill. */
    @Test fun aTextSentInOneFormIsStillTheOtherFormsText() {
        val text = "同じ本文".repeat(1_000)
        val other = boundedSavedText(text) as List<*>
        SavedTextFiles.forget(text)
        idle()
        OversizedSavedValues.take(other[1] as String)
        assertEquals(text, restoredText(other))
    }

    @Test fun filesGoAfterTheirTimeAndBeyondTheirCount() {
        val now = 10L * SavedTextFiles.MAX_AGE_MILLIS
        val old = File(folder, "a".repeat(64) + ".txt").apply { writeText("x"); setLastModified(now - SavedTextFiles.MAX_AGE_MILLIS - 1_000) }
        val recent = (0 until SavedTextFiles.MAX_FILES + 2).map { index ->
            File(folder, index.toString(16).padStart(64, '0') + ".txt").apply { writeText("y"); setLastModified(now - index * 1_000L) }
        }
        SavedTextFiles.install(folder) { now }
        idle()
        assertFalse(old.exists())
        assertEquals(SavedTextFiles.MAX_FILES, recent.count { it.exists() })
        assertTrue(recent.first().exists() && !recent.last().exists(), "the oldest go first")
    }

    @Test fun aSearchWordIsCutAfterAKillNeverInHalfACharacter() {
        val word = "あ".repeat(SAVED_TEXT_MAX_CHARS - 1) + "😀"
        val saved = with(CuttableSavedText) { scope.save(word) } as List<*>
        OversizedSavedValues.take(saved[1] as String)
        assertEquals("あ".repeat(SAVED_TEXT_MAX_CHARS - 1), CuttableSavedText.restore(saved))
    }

    /**
     * With 「下書きを端末に保存」 on, a body restored without its rest was joined after the stored whole one and the body
     * doubled; the stored one is taken now. A body restored whole is the stored one, or more.
     */
    @Test fun aBodyRestoredWithoutItsRestIsNotJoinedToTheStoredWholeOne() {
        val whole = body(2_500)
        val stored = FutachaDraftFields(comment = whole)
        val lost = whole.take(SAVED_TEXT_MAX_CHARS) + savedTextLostNote(500)
        for (form in listOf<(FutachaDraftFields) -> FutachaFormAtRead>({ FutachaFormAtRead.Restored(it) }, FutachaFormAtRead::TypedWhileReading)) {
            assertEquals(whole, mergeFutachaDraftFields(stored, form(FutachaDraftFields(comment = lost))).comment)
            assertEquals(whole, mergeFutachaDraftFields(stored, form(FutachaDraftFields(comment = whole))).comment)
            assertEquals(whole + "追記", mergeFutachaDraftFields(stored, form(FutachaDraftFields(comment = whole + "追記"))).comment)
        }
    }

    /** The same for a subject: one restored without its rest was taken over the stored whole one. */
    @Test fun aSubjectRestoredWithoutItsRestTakesTheStoredWholeOne() {
        val whole = body(2_500)
        val stored = FutachaDraftFields(subject = whole, comment = "本文")
        val lost = whole.take(SAVED_TEXT_MAX_CHARS) + savedTextLostNote(500)
        for (form in listOf<(FutachaDraftFields) -> FutachaFormAtRead>({ FutachaFormAtRead.Restored(it) }, FutachaFormAtRead::TypedWhileReading)) {
            assertEquals(whole, mergeFutachaDraftFields(stored, form(FutachaDraftFields(subject = lost, comment = "本文"))).subject)
        }
    }

    /** A sent or cleared reply takes the files of every long text it clears, the subject's as well as the body's. */
    @Test fun aClearedReplyTakesTheFilesOfEveryTextItClears() {
        val draft = com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft(
            name = body(2_100), email = body(2_200), subject = body(2_300), comment = body(2_400)
        )
        fun keepAll() {
            listOf(draft.name, draft.email, draft.subject, draft.comment).forEach { save(it) }
            idle()
            assertEquals(4, folder.listFiles().orEmpty().size)
        }
        keepAll()
        com.valoser.futacha.shared.ui.board.thread.clearThreadReplyDraftAfterSubmit(draft)
        idle()
        // The name and the mail stay in the form after a send, so their files stay their whole time.
        assertEquals(setOf(SavedTextFiles.keyOf(draft.subject), SavedTextFiles.keyOf(draft.comment)), forgotten())
        keepAll()
        com.valoser.futacha.shared.ui.board.thread.clearThreadReplyDialog(
            com.valoser.futacha.shared.ui.board.thread.ThreadReplyDialogState(draft = draft)
        )
        idle()
        assertEquals(4, forgotten().size)
    }

    /** The files given up: made older, so each goes within about a day unless another field still names it. */
    private fun forgotten() = folder.listFiles().orEmpty()
        .filter { it.lastModified() < System.currentTimeMillis() - SavedTextFiles.MAX_AGE_MILLIS / 2 }.map { it.name.removeSuffix(".txt") }.toSet()
}
