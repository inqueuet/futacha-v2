package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.ui.picker.PostFormWork
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.originOfPicture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * On Robolectric with the real picture code: the bytes that are taken are real pictures, so "taken" and "its preparation
 * failed" are two endings, each expected by name (they were one, over bytes that were no picture: a change that made
 * every pick fail passed).
 *
 * A picture already attached, then a new pick that ends in each way a pick can end: taken, a compression question, an
 * あぷ小 question, refused for its type, refused for its size, and its preparation failing. The earlier picture is never
 * the attachment after it (a send would go with the picture the person replaced), a question holds the send until it
 * is answered, a newer pick takes an earlier question's place, and an earlier question answered late does nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FutaberAttachmentReplaceSweepTest {
    private val capabilities = BoardPostingCapabilities(maxFileSizeBytes = 10_000, supportedExtensions = setOf("jpg", "png", "webm"))
    private val earlier = SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2, 3), "earlier.png"))

    private enum class Ends { TAKEN, FAILED, COMPRESSION_QUESTION, UPS_QUESTION, REFUSED }

    private fun drawn(format: String): ByteArray = ByteArrayOutputStream().also { out ->
        check(ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), format, out))
    }.toByteArray().also { check(it.size < 10_000) { "${it.size} bytes" } }

    private val picks: List<Triple<String, ImageData, Ends>> = listOf(
        Triple("a picture within the limit", ImageData(drawn("jpg"), "new.jpg"), Ends.TAKEN),
        Triple("a PNG within the limit", ImageData(drawn("png"), "new.png"), Ends.TAKEN),
        Triple("a video within the limit", ImageData(ByteArray(500) { 1 }, "new.webm"), Ends.TAKEN),
        Triple("handwriting", ImageData(drawn("png"), "hand.png", isHandwriting = true), Ends.TAKEN),
        Triple("a file named as a picture that is none", ImageData(ByteArray(500) { 1 }, "broken.jpg"), Ends.FAILED),
        Triple("a picture over the limit", ImageData(ByteArray(20_000) { 1 }, "big.jpg"), Ends.COMPRESSION_QUESTION),
        Triple("a video the board does not take", ImageData(ByteArray(500) { 1 }, "clip.mp4"), Ends.UPS_QUESTION),
        Triple("a file of no taken type", ImageData(ByteArray(10) { 1 }, "tool.exe"), Ends.REFUSED),
        Triple("a video over the limit", ImageData(ByteArray(20_000) { 1 }, "big.webm"), Ends.REFUSED),
        Triple("an empty file", ImageData(ByteArray(0), "empty.png"), Ends.REFUSED)
    )

    private fun <T> withAttachment(block: suspend (FutaberAttachment) -> T): T = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
        try {
            val attachment = FutaberAttachment(scope, PostFormWork("test") { "test" })
            attachment.restore(earlier)
            block(attachment)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun FutaberAttachment.settled() = withTimeout(10_000) { while (processing) delay(10) }

    @Test
    fun theEarlierPictureIsNeverTheAttachmentAfterANewPickHoweverItEnds() {
        val ended = mutableMapOf<Ends, Int>()
        for ((name, picked, ends) in picks) for (offered in listOf(true, false)) withAttachment { attachment ->
            val where = "$name (${if (offered) "handed over" else "picked"})"
            val said = if (offered) attachment.offer(picked, capabilities, isReply = false, attachment.work.ask())
            else attachment.take(picked, capabilities, isReply = false, request = attachment.work.ask())
            attachment.settled()
            // offer answers once the preparation starts, take once it ended.
            assertEquals(ends == Ends.TAKEN || (offered && ends == Ends.FAILED), said, where)
            assertNotSame(earlier, attachment.image, "$where: the earlier picture is still the attachment")
            when (ends) {
                Ends.COMPRESSION_QUESTION -> {
                    assertTrue(attachment.pendingCompression != null, where)
                    assertTrue(attachment.holdsTheSend, "$where: a send may go while the question is open")
                }
                Ends.UPS_QUESTION -> {
                    assertTrue(attachment.pendingUps != null, where)
                    assertTrue(attachment.holdsTheSend, "$where: a send may go while the question is open")
                }
                Ends.REFUSED -> {
                    assertNull(attachment.image, where)
                    assertTrue(attachment.error != null, where)
                    assertFalse(attachment.holdsTheSend, where)
                }
                Ends.TAKEN -> {
                    val made = assertNotNull(attachment.image, "$where: not taken: ${attachment.error}")
                    assertSame(originOfPicture(picked), originOfPicture(made.image), "$where: the attachment is the new pick")
                    assertNull(attachment.error, where)
                    assertFalse(attachment.holdsTheSend, where)
                }
                Ends.FAILED -> {
                    assertNull(attachment.image, where)
                    assertNotNull(attachment.error, "$where: a failure is told")
                    assertFalse(attachment.holdsTheSend, where)
                }
            }
            ended.merge(ends, 1, Int::plus)
        }
        assertEquals(Ends.entries.toSet(), ended.keys, "every way to end was tried")
        assertEquals(picks.size * 2, ended.values.sum())
    }

    @Test
    fun aNewerPickTakesAnEarlierQuestionsPlaceHoweverItEnds() {
        val questions = picks.filter { it.third == Ends.COMPRESSION_QUESTION || it.third == Ends.UPS_QUESTION }
        for ((asking, question, _) in questions) for ((name, picked, ends) in picks) withAttachment { attachment ->
            attachment.offer(question, capabilities, isReply = false, attachment.work.ask())
            val earlierVideo = attachment.pendingUps?.first
            attachment.offer(picked, capabilities, isReply = false, attachment.work.ask())
            attachment.settled()
            val where = "$asking, then $name"
            // The question open now is the newer pick's own, or none.
            assertEquals(ends == Ends.COMPRESSION_QUESTION, attachment.pendingCompression != null, where)
            assertEquals(ends == Ends.UPS_QUESTION, attachment.pendingUps != null, where)
            if (ends == Ends.COMPRESSION_QUESTION) assertEquals(picked, attachment.pendingCompression, where)
            // The first question's answer, given late, never brings its file in.
            val answered = attachment.takeUpsAnswer()
            if (earlierVideo != null && ends != Ends.UPS_QUESTION) assertNull(answered, where)
        }
    }

    @Test
    fun anUpsAnswerGivenAfterAnotherChangeStartedSendsNothing() = withAttachment { attachment ->
        val video = picks.first { it.third == Ends.UPS_QUESTION }.second
        attachment.offer(video, capabilities, isReply = false, attachment.work.ask())
        assertTrue(attachment.pendingUps != null)
        // Another change (a paste, a several-picture pick) was asked for before the answer.
        attachment.work.ask()
        assertNull(attachment.takeUpsAnswer())
        assertNull(attachment.pendingUps)
        // Answered while it is the newest: the video it asked about.
        attachment.offer(video, capabilities, isReply = false, attachment.work.ask())
        assertEquals(video, attachment.takeUpsAnswer())
    }

    @Test
    fun aFileWhoseChangeWasReplacedSinceIsNotTakenAndTakesNothingAway() {
        for ((name, picked, _) in picks) for (offered in listOf(true, false)) withAttachment { attachment ->
            val asked = attachment.work.ask()
            // The person acted again while the file was read.
            val newer = attachment.work.ask()
            val taken = if (offered) attachment.offer(picked, capabilities, isReply = false, asked)
            else attachment.take(picked, capabilities, isReply = false, request = asked)
            attachment.settled()
            assertFalse(taken, name)
            assertEquals(earlier, attachment.image, "$name: what was there stays for the newer change")
            assertNull(attachment.pendingCompression, name)
            assertNull(attachment.pendingUps, name)
            assertTrue(attachment.work.isLatest(newer), name)
        }
    }
}
