package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.SaveLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * A save that waits for a folder runs once, only with the folder picked for it: a screen made again (a new holder),
 * a picker closed without a folder and a second save asked while one was waited for never run a save with a folder
 * that was not picked for it, and never run one twice. Before, a remade screen recorded the folder and dropped the save
 * without a word, and a save left by a closed picker could have run with a later folder.
 */
class ManualSaveWaitsTest {
    private val folder = SaveLocation.TreeUri("content://tree/a")

    /** Asks with a picker that answers [opening]; the number it was opened with. */
    private fun ManualSaveWaits.asked(opening: FolderPickerOpening = FolderPickerOpening.STARTED, save: (SaveLocation?) -> Unit): String {
        var number = ""
        ask(save) { number = it; opening }
        return number
    }

    @Test fun theSaveRunsOnceWithTheFolderPickedForIt() {
        val waits = ManualSaveWaits()
        val saved = mutableListOf<SaveLocation?>()
        val number = waits.asked { saved += it }
        waits.take(number)!!.invoke(folder)
        assertEquals(listOf<SaveLocation?>(folder), saved)
        assertNull(waits.take(number), "a second answer for the same number runs nothing")
    }

    @Test fun aScreenMadeAgainHasNoSaveForTheFolderThatComesBack() {
        val number = ManualSaveWaits().asked { error("the old screen's save ran") }
        assertNull(ManualSaveWaits().take(number))
    }

    @Test fun aSaveLeftByAPickerClosedWithoutAFolderNeverRunsWithALaterOne() {
        val waits = ManualSaveWaits()
        val saved = mutableListOf<String>()
        val first = waits.asked { saved += "first" }
        // The picker closed with nothing: no answer comes. The next save opens it again.
        val second = waits.asked { saved += "second" }
        assertNotEquals(first, second)
        assertNull(waits.take(first))
        waits.take(second)!!.invoke(folder)
        assertEquals(listOf("second"), saved)
    }

    /**
     * Two presses before a frame passes: the picker takes the first and refuses the second, and the first save gets its
     * folder, once. The second replaced it before the picker had answered, and neither ran.
     */
    @Test fun aSecondSaveWhileOneIsWaitedForLeavesTheFirstToRun() {
        for (refused in listOf(FolderPickerOpening.ALREADY_WAITING, FolderPickerOpening.NOT_SHOWN)) {
            val waits = ManualSaveWaits()
            val saved = mutableListOf<SaveLocation?>()
            val first = waits.asked { saved += it }
            val second = waits.asked(refused) { error("the second save ran with the folder picked for the first") }
            assertNull(waits.take(second))
            waits.take(first)!!.invoke(folder)
            assertEquals(listOf<SaveLocation?>(folder), saved)
            assertNull(waits.take(first))
        }
    }

    /** A folder that was not recorded serves the save it was picked for, and is not taken for the setting afterwards. */
    @Test fun aFolderThatWasNotRecordedServesOnlyTheOneSave() = kotlinx.coroutines.runBlocking {
        for (record in SaveFolderRecord.entries) for (waiting in listOf(true, false)) {
            val waits = ManualSaveWaits()
            val saved = mutableListOf<SaveLocation?>()
            val setting = mutableListOf<SaveLocation>()
            var toldNothingSaved = 0
            val number = if (waiting) waits.asked { saved += it } else "of a screen made again"
            finishSaveFolderPick(waits, folder, number, record = { record }, use = { setting += it }, tellNothingSaved = { toldNothingSaved++ })
            val where = "$record, a save waits: $waiting"
            assertEquals(if (waiting) listOf<SaveLocation?>(folder) else emptyList(), saved, where)
            assertEquals(if (record == SaveFolderRecord.RECORDED) listOf(folder) else emptyList(), setting, where)
            // "The folder is set, nothing was saved" is said only when the folder is set.
            assertEquals(if (!waiting && record == SaveFolderRecord.RECORDED) 1 else 0, toldNothingSaved, where)
        }
    }

    @Test fun aFolderWithNoNumberRunsNoSave() {
        val waits = ManualSaveWaits()
        waits.asked { error("ran") }
        assertNull(waits.take(null))
        assertNull(waits.take(""))
    }

    @Test fun numbersAreNotReusedAcrossHolders() {
        val numbers = (1..200).map { ManualSaveWaits().asked { } }
        assertEquals(numbers.size, numbers.toSet().size)
    }
}
