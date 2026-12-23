package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.CatalogNavEntryId
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.model.ThreadMenuEntryId
import com.valoser.futacha.shared.model.ThreadMenuEntryPlacement
import com.valoser.futacha.shared.model.defaultCatalogNavEntries
import com.valoser.futacha.shared.model.defaultThreadMenuEntries
import com.valoser.futacha.shared.model.normalizeCatalogNavEntries
import com.valoser.futacha.shared.model.normalizeThreadMenuEntries
import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsCatalogMenuInputs
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsThreadMenuInputs
import com.valoser.futacha.shared.ui.board.settings.buildGlobalSettingsCatalogMenuCallbacks
import com.valoser.futacha.shared.ui.board.settings.buildGlobalSettingsThreadMenuCallbacks
import com.valoser.futacha.shared.ui.board.settings.moveThreadMenuEntryWithinPlacement
import com.valoser.futacha.shared.ui.board.settings.resolveCatalogMenuConfigState
import com.valoser.futacha.shared.ui.board.settings.resolveThreadMenuConfigState
import com.valoser.futacha.shared.ui.menuEntriesWrite
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** ↑/↓ taps on a menu list made faster than the store echoes each write back. */
class MenuEntriesEditsTest {
    private val stored0 = resolveThreadMenuConfigState(defaultThreadMenuEntries()).allEntries

    /** A write that waits: each one asked is kept with its answer, to be answered (and echoed) when the test says. */
    private class HeldWrites<T> : MenuEntriesWrite<T> {
        val asked = mutableListOf<Pair<List<T>, (Boolean) -> Unit>>()
        override fun write(entries: List<T>, written: (Boolean) -> Unit) { asked += entries to written }
    }

    private fun moveSaveUp(entries: List<ThreadMenuEntryConfig>) =
        resolveThreadMenuConfigState(moveThreadMenuEntryWithinPlacement(entries, ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)).allEntries

    @Test fun aTapAfterAnEarlierTapsEchoKeepsTheTapBetween() {
        val edits = EditsOverStored(stored0)
        val writes = HeldWrites<ThreadMenuEntryConfig>()
        val callbacks = buildGlobalSettingsThreadMenuCallbacks(GlobalSettingsThreadMenuInputs(edits, writes))
        callbacks.moveWithinPlacement(ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)
        callbacks.moveWithinPlacement(ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)
        // The first tap's echo comes between the second and the third tap.
        edits.storedNow(writes.asked[0].first)
        callbacks.moveWithinPlacement(ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)
        val threeMoves = moveSaveUp(moveSaveUp(moveSaveUp(stored0)))
        assertNotEquals(moveSaveUp(moveSaveUp(stored0)), threeMoves, "the third move must change the list")
        assertEquals(threeMoves, writes.asked[2].first, "the third write keeps the second move")
        assertEquals(threeMoves, edits.shown)
        // The rest answer and echo, in order: the list shown is the last one asked all along.
        writes.asked.forEach { (_, written) -> written(true) }
        edits.storedNow(writes.asked[1].first)
        assertEquals(threeMoves, edits.shown)
        edits.storedNow(writes.asked[2].first)
        assertEquals(threeMoves, edits.shown)
    }

    @Test fun aRefusedWriteShowsTheStoredListAgain() {
        val edits = EditsOverStored(stored0)
        val writes = HeldWrites<ThreadMenuEntryConfig>()
        val callbacks = buildGlobalSettingsThreadMenuCallbacks(GlobalSettingsThreadMenuInputs(edits, writes))
        callbacks.moveWithinPlacement(ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)
        writes.asked[0].second(false)
        assertEquals(stored0, edits.shown)
        // Refused while a later step is in flight: the later step (which carries the refused move) stays shown until it
        // is answered; taken and echoed, it is the stored list.
        callbacks.moveWithinPlacement(ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)
        callbacks.moveWithinPlacement(ThreadMenuEntryId.Save, -1, ThreadMenuEntryPlacement.BAR)
        writes.asked[1].second(false)
        assertEquals(writes.asked[2].first, edits.shown)
        writes.asked[2].second(true)
        edits.storedNow(writes.asked[2].first)
        assertEquals(writes.asked[2].first, edits.shown)
    }

    @Test fun aChangeFromElsewhereIsShownWhenNoStepIsInFlight() {
        val edits = EditsOverStored(stored0)
        val elsewhere = moveSaveUp(stored0)
        edits.storedNow(elsewhere)
        assertEquals(elsewhere, edits.shown)
        // While a step is in flight, the step (a whole list written after it) stays shown.
        val step = edits.step { moveSaveUp(it) }!!
        edits.storedNow(stored0)
        assertEquals(step, edits.shown)
        // A step that changes nothing writes nothing.
        assertNull(edits.step { it })
    }

    @Test fun aTakenWriteOfTheStoredListEndsWithoutAnEcho() {
        val edits = EditsOverStored(stored0)
        val up = edits.step { moveSaveUp(it) }!!
        edits.storedNow(up)
        val back = edits.step { stored0 }!!
        assertEquals(stored0, back)
        // The store took it but emits nothing new; a change from elsewhere is still shown after it.
        edits.written(back, taken = true)
        edits.storedNow(stored0)
        val elsewhere = moveSaveUp(moveSaveUp(stored0))
        edits.storedNow(elsewhere)
        assertEquals(elsewhere, edits.shown)
    }

    /** The store normalizes what it is given: its echo must equal what was sent, or no echo would end its step. */
    @Test fun theStoresListOfAStepIsTheStepItself() {
        var shown = stored0
        repeat(4) {
            shown = moveSaveUp(shown)
            assertEquals(shown, resolveThreadMenuConfigState(normalizeThreadMenuEntries(shown)).allEntries)
        }
        val catalogEdits = EditsOverStored(resolveCatalogMenuConfigState(defaultCatalogNavEntries()).allEntries)
        val writes = HeldWrites<CatalogNavEntryConfig>()
        val catalog = buildGlobalSettingsCatalogMenuCallbacks(GlobalSettingsCatalogMenuInputs(catalogEdits, writes))
        catalog.moveEntry(CatalogNavEntryId.RefreshCatalog, -1)
        catalog.moveEntry(CatalogNavEntryId.RefreshCatalog, -1)
        writes.asked.forEach { (sent, _) -> assertEquals(sent, resolveCatalogMenuConfigState(normalizeCatalogNavEntries(sent)).allEntries) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun everyWayAWriteEndsIsAnsweredOnce() = runTest {
        val answers = mutableListOf<Boolean>()
        val work = LastingWork.onTheTestsScope(this)
        menuEntriesWrite<ThreadMenuEntryConfig>(work) { true }.write(stored0) { answers += it }
        menuEntriesWrite<ThreadMenuEntryConfig>(work) { false }.write(stored0) { answers += it }
        menuEntriesWrite<ThreadMenuEntryConfig>(work) { throw java.io.IOException("disk full") }.write(stored0) { answers += it }
        advanceUntilIdle()
        assertEquals(listOf(true, false, false), answers)
        // Cancelled before it started: no line of it runs, and it still answers "not taken".
        val stopped = TestScope(StandardTestDispatcher(testScheduler))
        var cancelledAnswers = 0
        var cancelledAnswer: Boolean? = null
        menuEntriesWrite<ThreadMenuEntryConfig>(LastingWork.onTheTestsScope(stopped)) { true }
            .write(stored0) { cancelledAnswers++; cancelledAnswer = it }
        stopped.coroutineContext[Job]!!.cancel()
        advanceUntilIdle()
        assertEquals(1, cancelledAnswers)
        assertEquals(false, cancelledAnswer)
    }
}
