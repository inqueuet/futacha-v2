package com.valoser.futacha.shared.util

import android.os.Parcel
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import com.valoser.futacha.shared.ui.FutachaNavigationState
import com.valoser.futacha.shared.ui.board.CreateThreadDraft
import com.valoser.futacha.shared.ui.board.HistoryViewSettings
import com.valoser.futacha.shared.ui.board.catalog.CreateThreadDraftSaver
import com.valoser.futacha.shared.ui.futaber.FutaberPostTarget
import com.valoser.futacha.shared.ui.futaber.FutaberPostTargetSaver
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRefSaver
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a BoundedSaver writes into the saved state stays small however long its value is, measured in a real Parcel (the
 * form the saved state crosses Binder in), and the value comes back: whole in the same process, its saved prefix after
 * the process was killed.
 */
@RunWith(RobolectricTestRunner::class)
class BoundedSavedStateTest {
    private val scope = SaverScope { true }
    private val huge = "検".repeat(1_000_000)

    private fun parcelBytes(saved: Any?): Int {
        val parcel = Parcel.obtain()
        try {
            parcel.writeValue(saved)
            return parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    private fun <T> save(saver: Saver<T, Any>, value: T): Any? = with(saver) { scope.save(value) }

    /** A text field's saved form: at most the limit's characters (2 bytes each) and a short key. */
    private val oneTextBytes = SAVED_TEXT_MAX_CHARS * 2 + 512

    @Test
    fun everyBoundedSaverSavesAMillionCharacterValueSmall() {
        val cases: List<Pair<String, () -> Any?>> = listOf(
            "text" to { save(BoundedSavedText, huge) },
            "text or none" to { save(BoundedSavedNullableText, huge) },
            "search word" to { save(CuttableSavedText, huge) },
            "list of texts" to { save(BoundedSavedTextList, List(1_000) { huge.take(1_000) }) },
            "history settings" to {
                save(HistoryViewSettings.Saver, HistoryViewSettings(boardKey = huge, titleQuery = huge))
            },
            "navigation" to {
                save(
                    FutachaNavigationState.Saver,
                    FutachaNavigationState(
                        selectedBoardId = huge, selectedBoardName = huge, selectedThreadId = huge,
                        selectedThreadTitle = huge, selectedThreadThumbnailUrl = huge, selectedThreadUrl = huge,
                        selectedMixId = huge,
                    ),
                )
            },
            "thread draft" to { save(CreateThreadDraftSaver, CreateThreadDraft(huge, huge, huge, huge, huge)) },
            "futaber thread" to {
                save(FutaberThreadRefSaver, FutaberThreadRef(huge, huge, huge, huge, 1, 2, huge, 3, 4, huge, true))
            },
            "futaber post target" to { save(FutaberPostTargetSaver, FutaberPostTarget.Reply(huge, huge, huge)) },
        )
        for ((name, saved) in cases) {
            val bytes = parcelBytes(saved())
            // The largest form (the futaber thread's 11 fields, 7 of them long) at the limit, with room for the rest.
            assertTrue(bytes <= 11 * oneTextBytes, "$name saved $bytes bytes")
        }
    }

    @Test
    fun aTextJustBelowAtAndAboveTheLimitComesBackWholeInTheSameProcess() {
        for (length in listOf(1, SAVED_TEXT_MAX_CHARS - 1, SAVED_TEXT_MAX_CHARS, SAVED_TEXT_MAX_CHARS + 1, 1_000_000)) {
            val text = "a".repeat(length)
            val saved = save(BoundedSavedText, text)!!
            if (length <= SAVED_TEXT_MAX_CHARS) assertEquals(text, saved, "a text of $length is saved as itself")
            assertEquals(text, BoundedSavedText.restore(saved), "length $length")
        }
    }

    @Test
    fun afterTheProcessIsKilledALongTextWithNoFileSaysWhatWasLost() {
        SavedTextFiles.uninstall()
        val saved = save(BoundedSavedText, huge)!!
        // A killed process keeps nothing: the value it kept is gone, as when the key was taken before.
        val key = (saved as List<*>)[1] as String
        OversizedSavedValues.take(key)
        val restored = BoundedSavedText.restore(saved)!!
        assertEquals(huge.take(SAVED_TEXT_MAX_CHARS), startOfTextWithLostRest(restored))
        assertTrue(restored.endsWith(savedTextLostNote(huge.length - SAVED_TEXT_MAX_CHARS)), restored.takeLast(60))
    }

    @Test
    fun afterTheProcessIsKilledASearchWordComesBackAsItsSavedStart() {
        val saved = save(CuttableSavedText, huge)!!
        OversizedSavedValues.take((saved as List<*>)[1] as String)
        assertEquals(huge.take(SAVED_TEXT_MAX_CHARS), CuttableSavedText.restore(saved))
    }

    @Test
    fun aKeySavedByAnEarlierProcessNeverTakesAValueOfThisOne() {
        // Each process starts its count again: the earlier one saved its first long value, the new one puts its own first.
        val earlierProcess = OversizedSavedValueStore()
        val savedBeforeTheKill = earlierProcess.put("the earlier process's text")
        val thisProcess = OversizedSavedValueStore()
        val mine = thisProcess.put("this process's text")
        assertNull(thisProcess.take(savedBeforeTheKill))
        assertEquals("this process's text", thisProcess.take(mine))
    }

    @Test
    fun aLongListComesBackWholeInTheSameProcessAndIsMadeAnewAfterAKill() {
        val short = List(SAVED_LIST_MAX_CHARS / 10) { "0123456789" }
        assertEquals(short, BoundedSavedTextList.restore(save(BoundedSavedTextList, short)!!))
        val long = short + "x"
        val saved = save(BoundedSavedTextList, long)!!
        assertEquals(long, BoundedSavedTextList.restore(saved))
        // Taken once: a second restore of the same key (or one after a kill) gets nothing, and the screen makes it anew.
        assertNull(BoundedSavedTextList.restore(saved))
    }

    @Test
    fun theProcessKeepsAtMostItsCapOfLongValues() {
        val keys = List(OVERSIZED_SAVED_VALUES_MAX + 3) { OversizedSavedValues.put("v$it") }
        assertTrue(OversizedSavedValues.size() <= OVERSIZED_SAVED_VALUES_MAX)
        assertNull(OversizedSavedValues.take(keys.first()), "the oldest goes first")
        assertEquals("v${keys.lastIndex}", OversizedSavedValues.take(keys.last()))
    }

    @Test
    fun aStateSavedByTheEarlierVersionStillComesBack() {
        assertEquals("query", BoundedSavedText.restore("query"))
        assertEquals(listOf("a", "b"), BoundedSavedTextList.restore(arrayListOf("a", "b")))
        val draft = CreateThreadDraftSaver.restore(listOf("n", "e", "t", "c", "p"))!!
        assertEquals(CreateThreadDraft("n", "e", "t", "c", "p"), draft)
        val ref = FutaberThreadRefSaver.restore(listOf("b", "t", "title", "u", "1", "2", "p", "3", "4", "s", "true"))
        assertEquals("title", ref!!.title)
        val settings = HistoryViewSettings.Saver.restore(listOf("LastVisited", "Descending", false, "All", "b", "q"))!!
        assertEquals("q", settings.titleQuery)
    }
}
