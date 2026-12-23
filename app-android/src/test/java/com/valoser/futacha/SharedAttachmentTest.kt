package com.valoser.futacha

import android.content.Intent
import android.net.Uri
import com.valoser.futacha.shared.ui.board.IncomingSharedAttachment
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedAttachmentTest {
    private fun share(type: String, put: Intent.() -> Unit = {}) = Intent(Intent.ACTION_SEND).setType(type).apply(put)

    @After fun nothingStaysOffered() { val _ = IncomingSharedAttachment.withdrawAfterFailedShare() }

    @Test fun aShareWithoutAReadableFileIsStillAShare() {
        val content = Uri.parse("content://pictures/1")
        assertEquals(SharedAttachment.File(content), sharedAttachmentOf(share("image/png") { putExtra(Intent.EXTRA_STREAM, content) }))
        assertEquals(SharedAttachment.File(content), sharedAttachmentOf(share("video/mp4") { putExtra(Intent.EXTRA_STREAM, content) }))
        assertEquals(SharedAttachment.Unreadable, sharedAttachmentOf(share("image/png")))
        assertEquals(SharedAttachment.Unreadable, sharedAttachmentOf(share("image/png") { putExtra(Intent.EXTRA_STREAM, "text") }))
        assertEquals(SharedAttachment.Unreadable, sharedAttachmentOf(share("image/png") { putExtra(Intent.EXTRA_STREAM, Intent()) }))
        assertEquals(SharedAttachment.Unreadable, sharedAttachmentOf(share("image/png") { putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///sdcard/1.png")) }))
        for (other in listOf(null, Intent(), Intent(Intent.ACTION_VIEW).setType("image/png"), share("text/plain"))) {
            assertEquals(SharedAttachment.None, sharedAttachmentOf(other))
        }
    }

    /** The latest share decides: with no file in it, the picture shared before is not offered in its place. */
    @Test fun anUnreadableShareTakesBackTheEarlierPicture() = runBlocking {
        IncomingSharedAttachment.offer(ImageData(byteArrayOf(1), "earlier.png"))
        val message = IncomingSharedAttachment.receive(untilShownUnlocked = {}, allowed = { true }, read = { null })
        assertNull(IncomingSharedAttachment.pending.value)
        assertEquals("共有された画像を読み込めませんでした（上限32MB）。前に共有された画像も取り消しました", message)
    }
}
