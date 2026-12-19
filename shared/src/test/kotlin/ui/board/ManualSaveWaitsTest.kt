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

    @Test fun theSaveRunsOnceWithTheFolderPickedForIt() {
        val waits = ManualSaveWaits()
        val saved = mutableListOf<SaveLocation?>()
        val number = waits.ask { saved += it }
        waits.take(number)!!.invoke(folder)
        assertEquals(listOf<SaveLocation?>(folder), saved)
        assertNull(waits.take(number), "a second answer for the same number runs nothing")
    }

    @Test fun aScreenMadeAgainHasNoSaveForTheFolderThatComesBack() {
        val number = ManualSaveWaits().ask { error("the old screen's save ran") }
        assertNull(ManualSaveWaits().take(number))
    }

    @Test fun aSaveLeftByAPickerClosedWithoutAFolderNeverRunsWithALaterOne() {
        val waits = ManualSaveWaits()
        val saved = mutableListOf<String>()
        val first = waits.ask { saved += "first" }
        // The picker closed with nothing: no answer comes. The next save opens it again.
        val second = waits.ask { saved += "second" }
        assertNotEquals(first, second)
        assertNull(waits.take(first))
        waits.take(second)!!.invoke(folder)
        assertEquals(listOf("second"), saved)
    }

    /** The picker refuses a second opening and keeps the first one's number: that folder runs no save, and it is told. */
    @Test fun aSecondSaveWhileOneIsWaitedForRunsNeitherWithTheFirstFolder() {
        val waits = ManualSaveWaits()
        val first = waits.ask { error("the first save ran after a second was asked") }
        waits.ask { error("the second save ran with the folder picked for the first") }
        assertNull(waits.take(first))
    }

    @Test fun aFolderWithNoNumberRunsNoSave() {
        val waits = ManualSaveWaits()
        waits.ask { error("ran") }
        assertNull(waits.take(null))
        assertNull(waits.take(""))
    }

    @Test fun numbersAreNotReusedAcrossHolders() {
        val numbers = (1..200).map { ManualSaveWaits().ask { } }
        assertEquals(numbers.size, numbers.toSet().size)
    }
}
