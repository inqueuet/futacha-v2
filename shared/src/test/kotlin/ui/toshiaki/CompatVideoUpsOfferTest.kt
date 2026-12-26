package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.defaultBoardPostingCapabilities
import com.valoser.futacha.shared.ui.futaber.FutaberAttachment
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** aimg seq63: a video the board does not take (img/b) is offered to あぷ小 instead of only being refused. */
class CompatVideoUpsOfferTest {
    private val imgB = setOf("gif", "jpg", "jpeg", "png")
    private val mayB = setOf("gif", "jpg", "jpeg", "png", "webm", "mp4")
    private fun video(name: String = "clip.mp4", size: Int = 1_000_000) = ImageData(ByteArray(size) { 1 }, name)

    @Test
    fun anMp4OnImgIsOfferedToUps() {
        val offer = toshiakiVideoUpsOffer(video(), imgB, isAimoge = false)
        assertIs<ToshiakiVideoUpsOffer.Offer>(offer)
        assertTrue("あぷ小へ上げて、本文にファイル名を入れますか？" in offer.message)
    }

    @Test
    fun aBoardThatTakesTheVideoAndAimogeAndPicturesAreLeftAlone() {
        assertNull(toshiakiVideoUpsOffer(video(), mayB, isAimoge = false))
        assertNull(toshiakiVideoUpsOffer(video("clip.mov"), emptySet(), isAimoge = true))
        assertNull(toshiakiVideoUpsOffer(ImageData(ByteArray(10), "a.webp"), imgB, isAimoge = false))
    }

    @Test
    fun aReplyThatTakesNoAttachmentStillOffersUps() {
        assertIs<ToshiakiVideoUpsOffer.Offer>(toshiakiVideoUpsOffer(video(), mayB, isAimoge = false, attachmentAllowed = false))
    }

    @Test
    fun overUpsLimitIsRefusedWithAReason() {
        val offer = toshiakiVideoUpsOffer(video(size = TOSHIAKI_UPS_VIDEO_MAX_BYTES + 1), imgB, isAimoge = false)
        assertIs<ToshiakiVideoUpsOffer.Refuse>(offer)
        assertTrue("3000KB" in offer.message)
    }

    @Test
    fun theUploadAddsTheNameToTheBody() = runTest {
        var body = "本文"
        val uploaded = mutableListOf<String>()
        val message = uploadCompatVideoToUps(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(video()), { uploaded += it.fileName; "fu12345.mp4" }) { body = appendCompatPostText(body, it); true }
        assertEquals(listOf("clip.mp4"), uploaded)
        assertEquals("本文\nfu12345.mp4", body)
        assertTrue("fu12345.mp4" in message)
        assertTrue("上げられませんでした" in uploadCompatVideoToUps(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(video()), { error("x") }) { body = "changed"; true })
        assertEquals("本文\nfu12345.mp4", body)
    }

    @Test
    fun theFutaberAndFtutterAttachmentAsksInsteadOfRefusing() {
        val attachment = FutaberAttachment(CoroutineScope(Dispatchers.Unconfined), com.valoser.futacha.shared.ui.picker.PostFormWork("test") { "test" })
        attachment.offer(video(), defaultBoardPostingCapabilities("https://img.2chan.net/b/futaba.php"), isReply = false, attachment.work.ask())
        assertNotNull(attachment.pendingUps)
        assertNull(attachment.error)
        assertNull(attachment.image)
    }

    /** A video that went up but whose name the form did not take (started over since) is told, not said to be added. */
    @Test fun aNameTheFormDidNotTakeIsTold() = runTest {
        val message = uploadCompatVideoToUps(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(video()), { "fu777.mp4" }) { false }
        assertEquals(toshiakiUploadedButNotAddedMessage(listOf("fu777.mp4")), message)
    }
}
