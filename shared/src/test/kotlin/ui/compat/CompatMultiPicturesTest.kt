package com.valoser.futacha.shared.ui.compat

import com.valoser.futacha.shared.util.staged
import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompatMultiPicturesTest {
    private fun img(n: Int) = ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), n.toByte()), "p$n.jpg")
    /** The split is what these tests look at: the pictures go through as they are. */
    private val asIs: suspend (ImageData) -> Result<com.valoser.futacha.shared.util.SanitizedAttachment> =
        { Result.success(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(it)) }

    private val AIMOGE = "https://nijiurachan.net/b/ai2/"
    @kotlin.test.BeforeTest fun on() { com.valoser.futacha.shared.compat.AimogeAvailability.sitesEnabled = true }
    @AfterTest fun clean() { AimogePendingExtras.clearAll(); com.valoser.futacha.shared.compat.AimogeAvailability.sitesEnabled = false }

    @Test
    fun onFutabaTheFirstIsAttachedAndTheRestGoToApuSmallInOrder() = runTest {
        var attached: ImageData? = null
        val uploaded = mutableListOf<String>()
        var body = "本文"
        val message = applyCompatPickedPictures(
            listOf(img(1), img(2), img(3)).staged(), current = null, attachmentAllowed = true, isAimoge = false, boardUrl = "",
            setAttachment = { attached = it; true }, upload = { uploaded += it.fileName; "fu${uploaded.size}.jpg" },
            appendName = { body = appendCompatPostText(body, it) }, prepareExtra = asIs, prepareUpload = asIs
        )
        assertEquals("p1.jpg", attached?.fileName)
        assertEquals(listOf("p2.jpg", "p3.jpg"), uploaded)
        assertEquals("本文\nfu1.jpg\nfu2.jpg", body)
        assertTrue("2枚をあぷ小" in message, message)
    }

    @Test
    fun withAnAttachmentAlreadyOrOnAReplyThatTakesNoneEveryPictureGoesToApuSmall() = runTest {
        val split = splitCompatPictures(listOf(img(1), img(2)), current = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(img(9)), attachmentAllowed = true, isAimoge = false)
        assertNull(split.attachment)
        assertEquals(2, split.uploads.size)
        val noSlot = splitCompatPictures(listOf(img(1)), current = null, attachmentAllowed = false, isAimoge = false)
        assertEquals(1, noSlot.uploads.size)
        val over = splitCompatPictures(List(12) { img(it) }, current = null, attachmentAllowed = true, isAimoge = false)
        assertEquals(9, over.uploads.size)
        assertEquals(2, over.dropped)
    }

    @Test
    fun aFailedUploadKeepsTheOthers() = runTest {
        var body = ""
        val message = applyCompatPickedPictures(
            listOf(img(1), img(2), img(3)).staged(), null, true, false, "", { true }, upload = { if (it.fileName == "p2.jpg") error("x") else "fu.jpg" },
            appendName = { body = appendCompatPostText(body, it) }, prepareExtra = asIs, prepareUpload = asIs
        )
        assertEquals("fu.jpg", body)
        assertTrue("1枚はあぷ小へ上げられません" in message, message)
    }

    // Audit 2026-12-08 G14: an upload whose list could not be read after it was sent may be on あぷ小 already; it was
    // told as 「上げられませんでした」, inviting a second upload of the same picture.
    @Test
    fun anUploadThatMayHaveBeenAcceptedIsNotToldAsFailed() = runTest {
        val message = applyCompatPickedPictures(
            listOf(img(1), img(2), img(3)).staged(), null, true, false, "", { true },
            upload = {
                when (it.fileName) {
                    "p2.jpg" -> error("一覧を読めませんでした\n$COMPAT_UPS_MAY_HAVE_BEEN_ACCEPTED")
                    else -> error("送れませんでした")
                }
            },
            appendName = {}, prepareExtra = asIs, prepareUpload = asIs
        )
        assertTrue("1枚は受け付けられた可能性があります。あぷ小の一覧を確認してください" in message, message)
        assertTrue("1枚はあぷ小へ上げられませんでした" in message, message)
    }

    // Audit 2026-12-08 G13: a form that refused the first picture, or asked first whether to compress it, was still
    // reported as 「1枚目を添付しました」.
    @Test
    fun aFirstPictureTheFormDidNotTakeIsNotReportedAsAttached() = runTest {
        val uploaded = mutableListOf<String>()
        val withRest = applyCompatPickedPictures(
            listOf(img(1), img(2)).staged(), null, true, false, "",
            setAttachment = { false }, upload = { uploaded += it.fileName; "fu.jpg" }, appendName = {},
            prepareExtra = asIs, prepareUpload = asIs
        )
        assertTrue("1枚目を添付しました" !in withRest, withRest)
        assertTrue("1枚をあぷ小" in withRest, withRest)
        assertEquals(listOf("p2.jpg"), uploaded)

        val alone = applyCompatPickedPictures(
            listOf(img(1)).staged(), null, true, false, "",
            setAttachment = { false }, upload = { error("never") }, appendName = {},
            prepareExtra = asIs, prepareUpload = asIs
        )
        assertEquals("", alone, "the form tells its own refusal or question; no 「画像を使えませんでした」 either")

        val taken = applyCompatPickedPictures(
            listOf(img(1)).staged(), null, true, false, "",
            setAttachment = { true }, upload = { error("never") }, appendName = {},
            prepareExtra = asIs, prepareUpload = asIs
        )
        assertEquals("1枚目を添付しました", taken)
    }

    @Test
    fun onAimogeTheRestAreHeldWithTheFirstAndNothingIsUploaded() = runTest {
        var attached: ImageData? = null
        val message = applyCompatPickedPictures(
            listOf(img(1), img(2), img(3), img(4)).staged(), null, true, isAimoge = true, boardUrl = AIMOGE,
            setAttachment = { attached = it; true }, upload = { error("never") }, appendName = { error("never") },
            prepareExtra = asIs, prepareUpload = asIs
        )
        assertEquals("p1.jpg", attached?.fileName)
        assertEquals(listOf("p2.jpg", "p3.jpg"), AimogePendingExtras.of(AIMOGE).map { it.fileName })
        assertTrue(AimogePendingExtras.of("https://nijiurachan.net/b/other/").isEmpty(), "only the board they were picked on")
        assertTrue("合わせて3枚" in message && "1枚は数の上限" in message, message)
    }

    // External review 2026-12-08: the pick's own notice (G12: the first could not be read, the next one is first instead)
    // was shown first and then replaced at once by this message, or cleared when the form told its own refusal.
    @Test
    fun thePicksNoticeComesFirstAndIsKeptWhenTheFormRefuses() = runTest {
        val notice = "添付ファイルが読み込めません。1枚目を読めなかったので、2枚目を1枚目として使います"
        val taken = applyCompatPickedPictures(
            listOf(img(2)).staged(), null, true, false, "",
            setAttachment = { true }, upload = { error("never") }, appendName = {},
            prepareExtra = asIs, prepareUpload = asIs, notice = notice
        )
        assertEquals("$notice。1枚目を添付しました", taken)

        val refused = applyCompatPickedPictures(
            listOf(img(2)).staged(), null, true, false, "",
            setAttachment = { false }, upload = { error("never") }, appendName = {},
            prepareExtra = asIs, prepareUpload = asIs, notice = notice
        )
        assertEquals(notice, refused)

        val prepared = applyCompatPreparedPictures(
            emptyList(), null, true, false, "",
            setAttachment = { true }, upload = null, appendName = {}, notice = notice
        )
        assertTrue(prepared.startsWith(notice), prepared)
    }
}
