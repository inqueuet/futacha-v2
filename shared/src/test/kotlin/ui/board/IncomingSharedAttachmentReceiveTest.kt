package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule

/**
 * Audit 2026-12-08 G18: while a new share was still loading (a slow cloud picture), the earlier shared picture could
 * still be attached, and the new one then replaced it. The earlier one is now taken back as soon as the share starts.
 */
class IncomingSharedAttachmentReceiveTest {
    @get:Rule val never = NeverCalled()

    @AfterTest fun clear() { IncomingSharedAttachment.withdrawAfterFailedShare() }

    private val earlier = ImageData(byteArrayOf(1, 2, 3), "a.png")
    private val later = ImageData(byteArrayOf(4, 5, 6), "b.png")

    @Test fun theEarlierPictureIsGoneWhileTheNewShareLoads() = runBlocking {
        IncomingSharedAttachment.offer(earlier)
        var offeredWhileLoading: ImageData? = earlier
        val message = IncomingSharedAttachment.receive(untilShownUnlocked = {}, allowed = { true }, read = {
            offeredWhileLoading = IncomingSharedAttachment.pending.value
            later
        })
        assertNull(offeredWhileLoading, "the earlier picture could still be attached while the new share loaded")
        assertEquals(later, IncomingSharedAttachment.pending.value)
        assertEquals(IncomingSharedAttachment.SHARE_RECEIVED_MESSAGE, message)
    }

    @Test fun aFailedShareStillSaysTheEarlierPictureWasTakenBack() = runBlocking {
        IncomingSharedAttachment.offer(earlier)
        val message = IncomingSharedAttachment.receive(untilShownUnlocked = {}, allowed = { true }, read = { null })
        assertNull(IncomingSharedAttachment.pending.value)
        assertEquals("共有された画像を読み込めませんでした（上限32MB）。前に共有された画像も取り消しました", message)

        val notMedia = IncomingSharedAttachment.receive(untilShownUnlocked = {}, allowed = { false }, read = { never("never read") })
        assertEquals("共有されたファイルは画像・動画ではありません", notMedia)
    }
}
