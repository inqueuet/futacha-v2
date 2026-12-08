package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.ImageData
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * External review 12-07: share picture A (offered), then share B that cannot be read (over 32 MB): A stayed offered and
 * 「共有された画像を添付」 attached A. The failed share now takes A back, and its message says so.
 */
class IncomingSharedAttachmentWithdrawTest {
    @AfterTest fun clear() { IncomingSharedAttachment.withdrawAfterFailedShare() }

    @Test fun aFailedShareTakesBackTheEarlierPicture() {
        IncomingSharedAttachment.offer(ImageData(byteArrayOf(1, 2, 3), "a.png"))
        assertTrue(IncomingSharedAttachment.withdrawAfterFailedShare())
        assertNull(IncomingSharedAttachment.pending.value)
        assertEquals(
            "共有された画像を読み込めませんでした（上限32MB）。前に共有された画像も取り消しました",
            IncomingSharedAttachment.failedShareMessage("共有された画像を読み込めませんでした（上限32MB）", withdrew = true)
        )
    }

    @Test fun aFailedShareWithNothingOfferedKeepsTodaysMessage() {
        assertFalse(IncomingSharedAttachment.withdrawAfterFailedShare())
        assertEquals(
            "共有された画像を読み込めませんでした（上限32MB）",
            IncomingSharedAttachment.failedShareMessage("共有された画像を読み込めませんでした（上限32MB）", withdrew = false)
        )
    }
}
