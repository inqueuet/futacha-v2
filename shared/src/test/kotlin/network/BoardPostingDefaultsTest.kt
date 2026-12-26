package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.aimoge.AimogeClientPolicy
import com.valoser.futacha.shared.network.aimoge.aimogePostingCapabilities
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostAttachmentDecision
import com.valoser.futacha.shared.ui.toshiaki.decideCompatPostAttachment
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostAttachmentLimitLabel
import com.valoser.futacha.shared.util.ImageData
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Each site's own posting limits: あいもげ was given Futaba's 3 MB, and its forms refused videos the site takes. */
class BoardPostingDefaultsTest {
    @BeforeTest fun on() { AimogeAvailability.sitesEnabled = true }
    @AfterTest fun off() { AimogeAvailability.sitesEnabled = false }

    private val aimoge = "https://nijiurachan.net/b/aimg/"

    @Test fun aVideoAimogeTakesIsTakenByTheForms() {
        val limits = defaultBoardPostingCapabilities(aimoge)
        for (name in listOf("a.mp4", "a.webm", "a.mov")) assertEquals(
            ToshiakiPostAttachmentDecision.Accept,
            decideCompatPostAttachment(ImageData(ByteArray(12_000_000), name), limits.maxFileSizeBytes.toInt(), limits.supportedExtensions), name
        )
        assertNotEquals(
            ToshiakiPostAttachmentDecision.Accept,
            decideCompatPostAttachment(ImageData(ByteArray(limits.maxFileSizeBytes.toInt() + 1), "a.mp4"), limits.maxFileSizeBytes.toInt(), limits.supportedExtensions)
        )
        assertEquals("20MB", toshiakiPostAttachmentLimitLabel(limits.maxFileSizeBytes.toInt()))
    }

    @Test fun thePolicyOfABoardIsWhatItsFormsUse() {
        fun policy(types: Set<String>, bytes: Long) = AimogeClientPolicy(types, bytes, 1_000, 0, 0, 0)
        val small = aimogePostingCapabilities(policy(setOf("image/jpeg", "video/mp4", "image/heic"), 5_000_000))
        assertEquals(setOf("jpg", "jpeg", "mp4"), small.supportedExtensions)
        assertEquals(5_000_000, small.maxFileSizeBytes)
        // Types the app does not know: the known ones, and the server decides. Never more than a picker reads.
        val unknown = aimogePostingCapabilities(policy(setOf("application/x-new"), 900_000_000))
        assertEquals(defaultBoardPostingCapabilities(aimoge).supportedExtensions, unknown.supportedExtensions)
        assertEquals(com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES, unknown.maxFileSizeBytes)
    }

    @Test fun futabasBoardsStillRefuseWhatTheyDo() {
        val limits = defaultBoardPostingCapabilities("https://img.2chan.net/b/")
        for (name in listOf("a.mov", "a.mp4")) assertNotEquals(
            ToshiakiPostAttachmentDecision.Accept,
            decideCompatPostAttachment(ImageData(ByteArray(limits.maxFileSizeBytes.toInt() + 1), name), limits.maxFileSizeBytes.toInt(), limits.supportedExtensions), name
        )
        assertNotEquals(ToshiakiPostAttachmentDecision.Accept, decideCompatPostAttachment(ImageData(ByteArray(10), "a.mov"), limits.maxFileSizeBytes.toInt(), limits.supportedExtensions))
    }
}
