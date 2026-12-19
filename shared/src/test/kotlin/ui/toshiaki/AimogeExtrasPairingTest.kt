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
}
