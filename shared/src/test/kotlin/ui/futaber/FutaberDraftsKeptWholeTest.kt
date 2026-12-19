package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.shared.SingleMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ふたばー風's own drafts are the person's unsent words. Before, a save cut the body at 2,500
 * characters and the subject at 100 (the field took the whole text, so the cut showed only after closing), pushed the
 * oldest draft out from the seventh on or when the stored size ran over, and opening the writing alone gave an old draft
 * the time of now.
 *
 * Now nothing is cut or pushed out; past [FUTABER_DRAFT_STORE_MAX_CHARS] the change is refused whole and the person is
 * told, and a save of the same text changes nothing.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberDraftsKeptWholeTest {
    private val boards = SingleMode.boards
    private val may = SingleMode.may

    /** A comment length that makes the stored list of one draft with key "k" exactly [chars] long. */
    private fun commentFilling(chars: Int): String {
        val overhead = encodeFutaberDrafts(listOf(FutaberDraft("k", comment = "x"))).length - 1
        return "x".repeat(chars - overhead)
    }

    private class Editor(var stored: String?) {
        var saved = 0
        var notSaved = 0
        val notices = mutableListOf<String>()

        fun drafts(transform: (List<FutaberDraft>) -> List<FutaberDraft>) {
            // The editor with no store reads the preferences map: give it what is stored now.
            val now = stored
            futaberEditDrafts(
                editPreference = { key, change, afterSaved, afterNotSaved ->
                    futaberEditPreferenceThenAction(
                        mediaServices = null,
                        notify = { notices += it },
                        preferenceMutex = Mutex(),
                        preferences = mapOf(key to now).filterValues { it != null }.mapValues { it.value!! },
                        savePreference = { _, value -> stored = value },
                        scope = CoroutineScope(Dispatchers.Unconfined),
                    )(key, change, { saved++; afterSaved() }, { notSaved++; afterNotSaved() })
                },
                onDropped = {},
                transform = transform
            )
        }
    }

    @Test
    fun aSaveUpToTheLimitGoesAndOnePastItIsRefusedWholeAndTold() {
        for (size in listOf(FUTABER_DRAFT_STORE_MAX_CHARS - 1, FUTABER_DRAFT_STORE_MAX_CHARS)) {
            val editor = Editor(null)
            editor.drafts { futaberUpsertDraft(it, FutaberDraft("k", comment = commentFilling(size))) }
            assertEquals(size, editor.stored?.length, "up to the limit is kept")
            assertEquals(1, editor.saved)
        }
        val before = encodeFutaberDrafts(listOf(FutaberDraft("old", comment = "前からある下書き")))
        val editor = Editor(before)
        editor.drafts { futaberUpsertDraft(it, FutaberDraft("k", comment = commentFilling(FUTABER_DRAFT_STORE_MAX_CHARS + 1))) }
        assertEquals(before, editor.stored, "nothing written: the older draft is still there, nothing pushed out")
        assertEquals(listOf(FUTABER_DRAFT_NOT_SAVED_NOTICE), editor.notices)
        assertEquals(0, editor.saved)
        assertEquals(1, editor.notSaved, "the caller's not-saved action runs")
    }

    @Test
    fun aChangeThatMakesFullDraftsSmallerStillGoes() {
        val full = encodeFutaberDrafts(
            listOf(FutaberDraft("a", comment = "x".repeat(FUTABER_DRAFT_STORE_MAX_CHARS)), FutaberDraft("b", comment = "送った"))
        )
        val editor = Editor(full)
        editor.drafts { drafts -> drafts.filterNot { it.key == "b" } }
        assertEquals(listOf("a"), decodeFutaberDrafts(editor.stored).map { it.key }, "a sent draft can always leave")
        assertTrue(editor.notices.isEmpty())
    }

    @Test
    fun theSameTextChangesNothingNotEvenTheTime() {
        val target = FutaberPostTarget.Reply(may.id, "1", "t")
        val drafts = futaberDraftsWithText(emptyList(), target, boards, "題", "古い本文", nowEpochMillis = 10)
        // The writing opened again (the debounced save sends the text it shows): the draft keeps its time.
        assertTrue(futaberDraftsWithText(drafts, target, boards, "題", "古い本文", nowEpochMillis = 99) === drafts)
        val edited = futaberDraftsWithText(drafts, target, boards, "題", "新しい本文", nowEpochMillis = 99)
        assertEquals(99, futaberDraftForTarget(edited, target, boards)?.updatedAt)
        assertNull(futaberDraftForTarget(futaberDraftsWithText(emptyList(), target, boards, "", "", 5), target, boards))
    }

    /**
     * The limit is what the real store keeps: drafts exactly at it are written and read back whole, one more character is
     * refused by the store too (before, the limit was set above the store's, and the tests used only the editor with no
     * store, so a save the store refuses looked kept).
     */
    @Test
    fun theLimitIsWhatTheRealStoreKeeps() = SingleMode.withStores { compat, _ ->
        val atLimit = encodeFutaberDrafts(listOf(FutaberDraft("k", comment = commentFilling(FUTABER_DRAFT_STORE_MAX_CHARS))))
        assertEquals(FUTABER_DRAFT_STORE_MAX_CHARS, atLimit.length)
        compat.savePreference(com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys.DRAFTS, atLimit)
        assertEquals(atLimit, compat.loadPreference(com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys.DRAFTS))
        val over = encodeFutaberDrafts(listOf(FutaberDraft("k", comment = commentFilling(FUTABER_DRAFT_STORE_MAX_CHARS + 1))))
        assertTrue(runCatching { compat.savePreference(com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys.DRAFTS, over) }.isFailure)
        assertEquals(atLimit, compat.loadPreference(com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys.DRAFTS))
    }
}
