package com.valoser.futacha.shared.ui.board

import kotlinx.coroutines.*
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

    /** The setting: unset or unknown asks as before it; a fixed place is used unless it cannot be carried out. */
    @Test fun aSaveGoesWhereTheSettingSaysAndAsksWhenItSaysNothing() {
        fun now(stored: String?, gallery: Boolean = true, canFetch: Boolean = true) = photoSavePlaceNow(
            if (stored == null) emptyMap() else mapOf("compat.storage.$PHOTO_SAVE_PLACE_PREFERENCE_KEY" to stored), gallery, canFetch
        )
        for (unset in listOf(null, "", "unknown", "ask", "毎回選ぶ")) assertEquals(PhotoSavePlace.ASK, now(unset), "$unset")
        for (place in PhotoSavePlace.entries) {
            assertEquals(place, now(place.stored))
            assertEquals(place, now(place.label), "an older record may hold the shown words")
            assertEquals(PhotoSavePlace.FILE, now(place.stored, gallery = false), "a phone without a gallery save has files only")
        }
        assertEquals(PhotoSavePlace.ASK, now("photos", canFetch = false))
        assertEquals(PhotoSavePlace.FILE, now("file", canFetch = false))
    }

    /** With no dialog between, the same picture pressed twice is saved once; another one waits its turn, and is not lost. */
    @Test fun aPictureSentStraightToTheGalleryIsSavedOnceAndOthersTakeTheirTurn() {
        val choice = PhotoSaveChoice()
        val first = request("1.jpg")
        assertTrue(choice.startStraight(first))
        assertFalse(choice.startStraight(request("1.jpg")), "the same picture again")
        val second = request("2.jpg")
        assertEquals("写真に保存しています…", choice.straightNotice())
        assertTrue(choice.startStraight(second), "another picture is not refused")
        assertTrue("終わり次第" in choice.straightNotice(), "it says that it waits")
        // The setting changed meanwhile: the dialog does not start the one on its way either.
        val asked = request("2.jpg").also(choice::ask)
        assertFalse(choice.startPhoto(asked))
        choice.straightEnded(first)
        assertFalse(choice.startPhoto(asked), "the end of the first freed the second")
        choice.straightEnded(second)
        assertTrue(choice.startPhoto(asked))
        assertFalse(choice.startStraight(request("2.jpg")), "on its way from the dialog")
        choice.ended(asked)
        assertTrue(choice.startStraight(first), "it may be saved again once it ended")
    }

    /** One picture at a time, in the order pressed; a failed one holds nobody, and one too many is told, not lost. */
    @Test fun picturesGoIntoTheGalleryOneByOneAndOneTooManyIsTold() = runBlocking {
        val choice = PhotoSaveChoice()
        val gate = CompletableDeferred<Unit>()
        val order = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val saves = (0 until PHOTO_SAVES_MAX).map { at ->
            async(start = CoroutineStart.UNDISPATCHED) {
                choice.saveInTurn {
                    if (at == 0) gate.await()
                    order += at
                    if (at == 1) error("断られた")
                }
            }
        }
        assertEquals(PHOTO_SAVES_FULL, choice.saveInTurn { order += -1 }.exceptionOrNull()?.message)
        assertEquals(emptyList(), order.toList(), "nothing passes the first")
        gate.complete(Unit)
        val ends = withTimeout(30_000) { saves.awaitAll() }
        assertEquals((0 until PHOTO_SAVES_MAX).toList(), order.toList())
        assertEquals(listOf(1), ends.indices.filter { ends[it].isFailure })
        assertEquals("断られた", ends[1].exceptionOrNull()?.message)
    }

    /** A screen that goes away is not done with its picture until the copy's clean-up ended. */
    @Test fun aCancelledSaveEndsOnlyAfterItsCleanUp() = runBlocking {
        val choice = PhotoSaveChoice()
        val started = CompletableDeferred<Unit>()
        val slow = CompletableDeferred<Unit>()
        var cleaned = false
        val save = launch {
            val _ = choice.saveInTurn {
                try { started.complete(Unit); awaitCancellation() } finally { withContext(NonCancellable) { slow.await() }; cleaned = true }
            }
        }
        withTimeout(30_000) { started.await() }
        save.cancel()
        repeat(20) { yield() }
        assertFalse(save.isCompleted, "it still cleans up")
        slow.complete(Unit)
        withTimeout(30_000) { save.join() }
        assertTrue(cleaned)
        assertTrue(choice.saveInTurn {}.isSuccess, "the next one goes on")
    }
}
