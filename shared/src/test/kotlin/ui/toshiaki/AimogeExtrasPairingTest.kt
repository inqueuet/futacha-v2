package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.repo.aimoge.AimogeExtrasNotReady
import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * あいもげ's 2nd and 3rd pictures go only with the post whose first picture they were picked with. Before, the post
 * took and waited for whatever the board held (another form's pictures too), a picture whose name had the same stem
 * counted as a copy of the first, the pictures of a form waited for went even when their first was another picture,
 * and a wait past its limit sent the post with fewer pictures than chosen.
 */
class AimogeExtrasPairingTest {
    private val board = "https://nijiurachan.net/b/ai2/"
    private fun img(n: Int, name: String = "p$n.jpg") = ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), n.toByte()), name)
    private val extras = listOf(SanitizedAttachment.forTest(img(2)), SanitizedAttachment.forTest(img(3)))

    @BeforeTest fun on() { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true }
    @AfterTest fun clean() { AimogePendingExtras.clearAll(); com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = false }

    @Test
    fun anotherPictureOfTheSameNameIsNotTheFirstsCopy() {
        val form = Any()
        val first = img(1, "image.jpg")
        AimogePendingExtras.set(board, extras, owner = form, first = first)
        // The first is still being compressed; another pick hands the form a different picture of the same name.
        val other = SanitizedAttachment.forTest(ImageData(byteArrayOf(7, 7, 7), "image.jpg"))
        AimogePendingExtras.follow(form, other)
        assertTrue(AimogePendingExtras.forPost(board).isEmpty())
        // A copy made from the first (stripped, compressed: the factories record it) still carries them.
        AimogePendingExtras.set(board, extras, owner = form, first = first)
        val copy = SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2), "image.jpg"), madeFrom = first)
        AimogePendingExtras.follow(form, copy)
        assertEquals(extras, AimogePendingExtras.forPost(board))
    }

    @Test
    fun aPostDoesNotWaitForNorTakeAnotherFormsPictures() = runTest {
        val mine = Any()
        val myFirst = img(1)
        AimogePendingExtras.set(board, extras, owner = mine, first = myFirst)
        val shown = SanitizedAttachment.forTest(myFirst)
        AimogePendingExtras.follow(mine, shown)
        // Another form on the same board is preparing pictures for its own first, and never ends.
        AimogePendingExtras.beginPreparing(Any(), board, img(9))
        val capture = AimogePendingExtras.captureForPost(board, shown)
        assertEquals(extras, AimogePendingExtras.picturesOf(capture), "at once, with no wait")
        assertTrue(AimogePendingExtras.picturesOf(AimogePendingExtras.captureForPost(board, SanitizedAttachment.forTest(img(5)))).isEmpty(),
            "a post with another first picture takes none")
    }

    @Test
    fun theWaitedFormsPicturesGoOnlyWithTheFirstThisPostSends() = runTest {
        val form = Any()
        val first = img(1)
        AimogePendingExtras.beginPreparing(form, board, first)
        val capture = AimogePendingExtras.captureForPost(board, SanitizedAttachment.forTest(first))
        // Meanwhile the form picked again: its pictures now go with another first.
        AimogePendingExtras.set(board, extras, owner = form, first = img(8))
        AimogePendingExtras.endPreparing(form)
        assertTrue(AimogePendingExtras.picturesOf(capture).isEmpty())
    }

    @Test
    fun aWaitPastItsLimitRefusesThePost() = runTest {
        val form = Any()
        val first = img(1)
        AimogePendingExtras.beginPreparing(form, board, first)
        val capture = AimogePendingExtras.captureForPost(board, SanitizedAttachment.forTest(first))
        assertFailsWith<AimogeExtrasNotReady> { AimogePendingExtras.picturesOf(capture) }
    }

    /** What tells a copy from another picture holds no picture: the first one's bytes went on living beside its copy. */
    @Test
    fun theMarkOfAPictureHoldsNoneOfItsBytes() {
        val fields = com.valoser.futacha.shared.util.PictureOrigin::class.java.declaredFields.filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
        // The one thing kept: a short text made of the bytes (their number and SHA-256), of a picture a draft brought back.
        assertEquals(listOf("readBackAs" to String::class.java), fields.map { it.name to it.type }, fields.toString())
        val large = com.valoser.futacha.shared.util.ImageData(ByteArray(3_000_000) { it.toByte() }, "a.jpg", isHandwriting = false)
        assertTrue(com.valoser.futacha.shared.util.markOfPicture(large).length < 80)
    }

    /** Two threads' forms: each keeps its own pictures through the other's pick, and each gets its own back. */
    @Test
    fun eachFormKeepsItsOwnPicturesThroughAnothersPick() {
        val firstA = img(1, "a.jpg"); val firstB = img(5, "b.jpg")
        val extrasB = listOf(SanitizedAttachment.forTest(img(6)))
        val formA = Any(); val formB = Any()
        AimogePendingExtras.set(board, extras, owner = formA, first = firstA)
        AimogePendingExtras.follow(formA, SanitizedAttachment.forTest(firstA), listOf("A"))
        AimogePendingExtras.park(formA, listOf("A"))
        AimogePendingExtras.set(board, extrasB, owner = formB, first = firstB)
        AimogePendingExtras.follow(formB, SanitizedAttachment.forTest(firstB), listOf("B"))
        assertEquals(extrasB, AimogePendingExtras.forPost(board))
        AimogePendingExtras.park(formB, listOf("B"))
        assertTrue(AimogePendingExtras.forPost(board).isEmpty(), "nothing put aside is sent")

        val againA = Any()
        val shownA = SanitizedAttachment.forTest(firstA)
        AimogePendingExtras.follow(againA, shownA, listOf("A"))
        assertEquals(extras, AimogePendingExtras.captureForPost(board, shownA).pictures)
        // The other form came back with another picture: only its own are forgotten.
        AimogePendingExtras.follow(Any(), SanitizedAttachment.forTest(img(9)), listOf("B"))
        assertEquals(extras, AimogePendingExtras.of(board, againA))
        AimogePendingExtras.follow(formB, SanitizedAttachment.forTest(firstB), listOf("B"))
        assertEquals(extras, AimogePendingExtras.captureForPost(board, shownA).pictures)
        assertTrue(AimogePendingExtras.captureForPost(board, SanitizedAttachment.forTest(firstB)).pictures.isEmpty())
    }

    /** What is put aside is bounded: the longest put aside goes, its form is told once, the form on screen loses nothing. */
    @Test
    fun theLongestPutAsideGoesAndItsFormIsTold() {
        val onScreen = Any()
        AimogePendingExtras.set(board, extras, owner = onScreen, first = img(1))
        fun aside(n: Int) {
            val form = Any()
            AimogePendingExtras.set(board, listOf(SanitizedAttachment.forTest(img(n))), owner = form, first = img(100 + n))
            AimogePendingExtras.park(form, listOf(n))
        }
        for (n in 1..AimogePendingExtras.PARKED_MAX_FORMS + 1) aside(n)
        assertTrue(AimogePendingExtras.takeLost(listOf(1)))
        assertTrue(!AimogePendingExtras.takeLost(listOf(1)), "told once")
        for (n in 2..AimogePendingExtras.PARKED_MAX_FORMS + 1) assertTrue(!AimogePendingExtras.takeLost(listOf(n)))
        assertEquals(extras, AimogePendingExtras.of(board, onScreen))
    }

    @Test
    fun aLargePutAsideHoldGoesByItsSize() {
        fun aside(n: Int, bytes: Int) {
            val form = Any()
            AimogePendingExtras.set(board, listOf(SanitizedAttachment.forTest(ImageData(ByteArray(bytes), "$n.jpg"))), owner = form, first = img(n))
            AimogePendingExtras.park(form, listOf(n))
        }
        val most = AimogePendingExtras.PARKED_MAX_BYTES.toInt()
        aside(1, most / 2)
        aside(2, most / 2 - 100)
        assertTrue(!AimogePendingExtras.takeLost(listOf(1)), "both fit")
        aside(3, 1_000)
        assertTrue(AimogePendingExtras.takeLost(listOf(1)))
        assertTrue(!AimogePendingExtras.takeLost(listOf(2)))
    }

    /** A post pressed in the frame after the pick, before the form reported what it shows, still takes them. */
    @Test
    fun aPostPressedBeforeTheFormReportsItsPictureTakesThem() {
        val first = img(1)
        AimogePendingExtras.set(board, extras, owner = Any(), first = first)
        assertEquals(extras, AimogePendingExtras.captureForPost(board, SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "x.jpg"), madeFrom = first)).pictures)
        assertTrue(AimogePendingExtras.captureForPost(board, SanitizedAttachment.forTest(img(4))).pictures.isEmpty())
    }
}
