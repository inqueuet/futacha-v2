package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The "ファイルに保存／写真に保存" choice, pressed with no frame in between (a disabled button is drawn only at the next). */
class PhotoSaveChoiceTest {
    private fun request(name: String) = PhotoSaveRequest("https://example.invalid/$name") {}

    /** Every pair of presses on one dialog starts one save, and never both ways. */
    @Test fun twoPressesBeforeAFrameStartOneSave() {
        val presses = mapOf<String, (PhotoSaveChoice, PhotoSaveRequest) -> Boolean>(
            "file" to { choice, request -> choice.takeForFile(request) },
            "photo" to { choice, request -> choice.startPhoto(request) },
        )
        for ((first, pressFirst) in presses) for ((second, pressSecond) in presses) {
            val choice = PhotoSaveChoice()
            val asked = request("1.jpg").also(choice::ask)
            assertTrue(pressFirst(choice, asked), first)
            assertFalse(pressSecond(choice, asked), "$first, then $second")
        }
    }

    /** The dialog closes while the gallery has not answered; the save goes on, and its end closes no other dialog. */
    @Test fun aSaveThatNeverAnswersDoesNotHoldTheScreenAndItsEndClosesOnlyItsOwn() {
        val choice = PhotoSaveChoice()
        val slow = request("slow.jpg").also(choice::ask)
        assertTrue(choice.startPhoto(slow))
        choice.close(slow)
        assertNull(choice.shown)
        assertSame(slow, choice.saving)

        val next = request("next.jpg").also(choice::ask)
        assertSame(next, choice.shown)
        // One picture at a time goes into the gallery; as a file it can go at once.
        assertFalse(choice.startPhoto(next))
        choice.ended(slow)
        assertSame(next, choice.shown, "the end of the first closed the dialog of the second")
        assertNull(choice.saving)
        assertTrue(choice.startPhoto(next))
        choice.ended(next)
        assertEquals(listOf(null, null), listOf(choice.shown, choice.saving))
    }

    @Test fun aClosedDialogStartsNothing() {
        val choice = PhotoSaveChoice()
        val asked = request("1.jpg").also(choice::ask)
        choice.close(asked)
        assertFalse(choice.takeForFile(asked))
        assertFalse(choice.startPhoto(asked))
    }
}
