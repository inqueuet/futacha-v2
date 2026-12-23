package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.util.savedTextLostNote
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A form that comes back from the saved state, after it had been compared with the stored draft, holds that draft and
 * every edit since. Its stored draft may be older (the last edit was not written yet when the process went). The form is
 * taken as it is: an edit in the middle of the text was joined after the stored text, and the text doubled.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDraftRestoredFormTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)
    private val fieldsSaver = listSaver<FutachaDraftFields, String>(
        save = { listOf(it.name, it.email, it.subject, it.comment) },
        restore = { FutachaDraftFields(it[0], it[1], it[2], it[3]) }
    )

    @Test
    fun aFormBackFromTheSavedStateEditedInTheMiddleIsNotDoubled() = afterAKill(
        edited = { it.copy(subject = "", comment = "一行目\n変えた二行目") },
        expected = FutachaDraftFields(subject = "", comment = "一行目\n変えた二行目"),
    )

    /** Emptied, and the app ended before that was written: the draft does not come back. */
    @Test
    fun aFormEmptiedJustBeforeTheAppEndedStaysEmpty() =
        afterAKill(edited = { FutachaDraftFields() }, expected = FutachaDraftFields())

    /** Another mode wrote the draft after the form was emptied: that one is newer, and comes back. */
    @Test
    fun aDraftAnotherModeWroteAfterTheFormWasEmptiedComesBack() = afterAKill(
        edited = { FutachaDraftFields() },
        whileGone = { it.saveDraft(ClassicReplyDraft(tabKey, comment = "他モード", updatedAtEpochMillis = Long.MAX_VALUE / 2)) },
        expected = FutachaDraftFields(comment = "他モード"),
    )

    @Test
    fun aStoredTextThatIsNotTheOneLostIsTold() {
        val start = "あ".repeat(20)
        val form = FutachaFormAtRead.Restored(FutachaDraftFields(comment = start + savedTextLostNote(5)), heldPicture = false)
        for ((stored, earlier) in listOf(start + "いろはにほ" to false, start + "いろ" to true, "別の本文" to false)) {
            assertEquals(earlier, takesAnEarlierText(FutachaDraftFields(comment = stored), form), stored)
        }
    }

    private fun afterAKill(
        edited: (FutachaDraftFields) -> FutachaDraftFields,
        whileGone: suspend (com.valoser.futacha.shared.classic.ClassicStore) -> Unit = {},
        expected: FutachaDraftFields,
    ) {
        val directory = Files.createTempDirectory("futacha-draft-restored").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
                store.saveDraft(ClassicReplyDraft(tabKey, subject = "題名", comment = "一行目\n二行目", updatedAtEpochMillis = 1L))
            }
            var enabled by mutableStateOf(true)
            var edit: ((FutachaDraftFields) -> Unit)? = null
            var shownForm: FutachaDraftFields? = null
            val restoration = StateRestorationTester(compose)
            restoration.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                var fields by rememberSaveable(stateSaver = fieldsSaver) { mutableStateOf(FutachaDraftFields()) }
                shownForm = fields
                edit = { changed: FutachaDraftFields -> fields = changed }
                val form = remember { FutachaDraftFormBinding(sendRecord = FutachaSendRecord(), read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { null }) }
                FutachaDraftPersistenceEffect(store, fileSystem, FutachaDraftOwner.Reply(tabKey), enabled = enabled, form = form, onMessage = {})
            }}
            compose.waitUntil(5_000) { shownForm?.comment == "一行目\n二行目" }
            // Edited in the middle and the subject emptied; the process goes before the edit is written (switched off
            // here so nothing is written on the way out, as after a kill).
            edit!!.invoke(edited(shownForm!!))
            compose.waitForIdle()
            enabled = false
            compose.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            assertEquals("一行目\n二行目", runBlocking { store.loadDraft(tabKey)?.comment }, "the stored draft is the older one")
            runBlocking { whileGone(store) }
            enabled = true
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.answer { } }
            compose.waitForIdle()

            assertEquals(expected, shownForm)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    /** A stored picture that joins words typed before it was read is told of; one the form held, or none, is not. */
    @Test fun aPictureThatJoinsNewWordsIsTold() {
        val picture = com.valoser.futacha.shared.util.ImageData(byteArrayOf(1), "a.jpg")
        val words = FutachaDraftFields(comment = "新しい文")
        val stored = FutachaDraftFields(comment = "前の文", image = picture)
        kotlin.test.assertEquals(FUTACHA_DRAFT_ATTACHMENT_JOINED_NOTICE, joinedPictureNotice(stored, FutachaFormAtRead.TypedWhileReading(words)))
        kotlin.test.assertEquals(FUTACHA_DRAFT_ATTACHMENT_REPLACED_NOTICE,
            joinedPictureNotice(stored, FutachaFormAtRead.TypedWhileReading(words.copy(image = picture))))
        kotlin.test.assertNull(joinedPictureNotice(stored, FutachaFormAtRead.Restored(words, heldPicture = true)))
        kotlin.test.assertNull(joinedPictureNotice(stored.copy(image = null), FutachaFormAtRead.TypedWhileReading(words)))
    }
}
