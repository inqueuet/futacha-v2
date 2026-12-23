package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the person wrote in toshiaki's post form is kept whole or refused whole, never cut to fit. */
class ToshiakiWrittenTextKeptWholeTest {
    private val max = TOSHIAKI_POST_COMMENT_MAX_CHARS

    @Test
    fun aRestoredDraftIsKeptWholeAndAnAdditionPastTheLimitIsRefused() {
        val long = "あ".repeat(max + 500)
        assertTrue(toshiakiCommentTakes(0, long, restoringDraft = true), "a stored draft comes back whole")
        assertFalse(toshiakiCommentTakes(max - 10, "x".repeat(max + 1), restoringDraft = false), "an addition past the limit")
        assertTrue(toshiakiCommentTakes(max - 10, "x".repeat(max), restoringDraft = false), "an addition at the limit")
        // An over-long draft can still be made shorter, and not longer.
        assertTrue(toshiakiCommentTakes(max + 500, "x".repeat(max + 499), restoringDraft = false))
        assertFalse(toshiakiCommentTakes(max + 500, "x".repeat(max + 501), restoringDraft = false))
    }

    @Test
    fun anUpsCommentPastItsLimitIsRefusedBeforeAnythingIsSent() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { error("network must not be reached") }
        try {
            val refused = uploadCompatUps(
                client.http,
                SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "image.png")),
                "c".repeat(TOSHIAKI_UPS_COMMENT_MAX_CHARS + 1),
                "248600",
                "test",
                publishDelayMillis = 0L,
            )
            assertEquals("コメントは${TOSHIAKI_UPS_COMMENT_MAX_CHARS}文字までです", refused.exceptionOrNull()?.message)
        } finally {
            client.close()
        }
    }
}
