package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.staged
import com.valoser.futacha.shared.util.stashed
import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.stripCompatPickedPicture

/**
 * Audit P12-12: the 2nd and 3rd あいもげ pictures of a multiple pick get what the mode does to its first picture
 * (futacha, ふたばー風, ふたったー風); としあき(仮) removes the place from all of its pick first and sends the rest as they
 * are then (applyCompatPreparedPictures, SanitizedAttachment step 5).
 */
@RunWith(RobolectricTestRunner::class)
class AimogeExtraPicturesStripTest {
    @get:Rule val never = NeverCalled()

    private val board = "https://nijiurachan.net/b/ai2/"
    private val gifs = CompatPostGifMetadataStripTest()

    @BeforeTest fun on() { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true }
    @AfterTest fun clean() { AimogePendingExtras.clearAll(); com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = false }

    private val asIs: suspend (ImageData) -> Result<SanitizedAttachment> = { Result.success(SanitizedAttachment.forTest(it)) }

    private fun pick(owner: Any, prepareExtra: suspend (ImageData) -> Result<SanitizedAttachment>, vararg pictures: ImageData): String = runBlocking {
        applyCompatPickedPictures(
            pictures.toList().staged(), current = null, attachmentAllowed = true, isAimoge = true, boardUrl = board,
            setAttachment = { true }, upload = { never("never") }, appendName = { never("never") },
            owner = owner, prepareExtra = prepareExtra, prepareUpload = asIs, isLatest = { true }
        )
    }

    private fun gif(name: String) = ImageData(gifs.animatedGif(withMetadata = true), name)

    @Test fun theExtrasAreStrippedLikeTheFirstPicture() {
        val owner = Any()
        val message = pick(owner, { SanitizedAttachment.picked(it) }, gif("1.gif"), gif("2.gif"), gif("3.gif"))
        val sent = AimogePendingExtras.of(board, owner)
        assertEquals(2, sent.size, message)
        sent.forEach { picture ->
            assertContentEquals(gifs.animatedGif(withMetadata = false), picture.bytes, picture.fileName)
            assertTrue("GPSLatitude" !in picture.bytes.decodeToString())
        }
    }

    // としあき(仮): its pick lost its place before; the extras go as they were handed over.
    @Test fun withoutAPreparationTheExtrasGoAsPicked() = runBlocking {
        val owner = Any()
        applyCompatPreparedPictures(
            listOf(gif("1.gif"), gif("2.gif")).map(SanitizedAttachment::forTest).stashed(), current = null, attachmentAllowed = true,
            isAimoge = true, boardUrl = board, setAttachment = { true }, upload = { never("never") }, appendName = { never("never") },
            owner = owner, isLatest = { true }
        )
        assertContentEquals(gifs.animatedGif(withMetadata = true), AimogePendingExtras.of(board, owner).single().bytes)
    }

    @Test fun aPictureThePreparationFailsOnIsLeftOutNotSentUnstripped() {
        val owner = Any()
        val message = pick(owner, { if (it.fileName == "2.gif") Result.failure(IllegalStateException("broken")) else SanitizedAttachment.picked(it) },
            gif("1.gif"), gif("2.gif"), gif("3.gif"))
        assertEquals(listOf("3.gif"), AimogePendingExtras.of(board, owner).map { it.fileName })
        assertTrue("1枚は位置情報を削除できなかったので使いません" in message, message)
    }

    // C-2: futacha's multiple pick on a Futaba board sent the 2nd picture onward to あぷ小 raw.
    @Test fun thePicturesForUpsAreStrippedWhenAskedAndAFailedOneIsNotUploaded() = runBlocking {
        val uploaded = mutableListOf<SanitizedAttachment>()
        val message = applyCompatPickedPictures(
            listOf(gif("1.gif"), gif("2.gif"), gif("3.gif"), gif("4.gif")).staged(), current = null, attachmentAllowed = true,
            isAimoge = false, boardUrl = "https://may.2chan.net/b/futaba.php",
            setAttachment = { true }, upload = { uploaded += it; it.fileName }, appendName = { true }, prepareExtra = asIs,
            prepareUpload = { if (it.fileName == "3.gif") Result.failure(IllegalStateException("broken")) else SanitizedAttachment.picked(it) }, isLatest = { true }
        )
        assertEquals(2, uploaded.size, message)
        uploaded.forEach { assertContentEquals(gifs.animatedGif(withMetadata = false), it.bytes, it.fileName) }
        assertTrue("1枚はあぷ小へ上げられませんでした" in message, message)
        // What was prepared before (としあき(仮)'s pick, its place already gone) goes as it is.
        uploaded.clear()
        applyCompatPreparedPictures(
            listOf(gif("1.gif"), gif("2.gif")).map(SanitizedAttachment::forTest).stashed(), current = null, attachmentAllowed = true,
            isAimoge = false, boardUrl = "https://may.2chan.net/b/futaba.php",
            setAttachment = { true }, upload = { uploaded += it; it.fileName }, appendName = { true }, isLatest = { true }
        )
        assertContentEquals(gifs.animatedGif(withMetadata = true), uploaded.single().bytes)
    }

    // Final audit S-1: a single picture for あぷ小 went up as picked (EXIF, and GPS when the picker kept it) while the
    // attachment was stripped: futacha with its toggle on, and ふたばー風・ふたったー風 (single and multiple).
    @Test fun aSinglePictureForUpsIsStrippedAndOneThatCannotBeIsNotUploaded() = runBlocking {
        val futacha = assertIs<ToshiakiUpsPick.Ready>(prepareCompatUpsPick(gif("one.gif")) { SanitizedAttachment.picked(it) })
        assertContentEquals(gifs.animatedGif(withMetadata = false), futacha.prepared.image.bytes)
        val frozen = assertIs<ToshiakiUpsPick.Ready>(prepareCompatUpsPick(gif("one.gif"), com.valoser.futacha.shared.ui.futaber.FUTABER_UPS_STRIP))
        assertContentEquals(gifs.animatedGif(withMetadata = false), frozen.prepared.image.bytes)
        assertEquals(ToshiakiUpsPick.StripFailed, prepareCompatUpsPick(gif("one.gif")) { Result.failure(IllegalStateException("broken")) })
        // A strip that hands the picture over as it is (the type's test factory): as picked.
        val asPicked = assertIs<ToshiakiUpsPick.Ready>(prepareCompatUpsPick(gif("one.gif"), asIs))
        assertContentEquals(gifs.animatedGif(withMetadata = true), asPicked.prepared.image.bytes)
        // The multiple pick of ふたばー風・ふたったー風 passes the same strip for its あぷ小 pictures.
        val uploaded = mutableListOf<SanitizedAttachment>()
        applyCompatPickedPictures(
            listOf(gif("1.gif"), gif("2.gif")).staged(), current = null, attachmentAllowed = true,
            isAimoge = false, boardUrl = "https://may.2chan.net/b/futaba.php",
            setAttachment = { true }, upload = { uploaded += it; it.fileName }, appendName = { true }, prepareExtra = asIs,
            prepareUpload = com.valoser.futacha.shared.ui.futaber.FUTABER_UPS_STRIP, isLatest = { true }
        )
        assertContentEquals(gifs.animatedGif(withMetadata = false), uploaded.single().bytes)
    }

    @Test fun handwritingAndVideosPassAsTheyAre() = runBlocking {
        val video = ImageData(byteArrayOf(1, 2, 3), "clip.mp4")
        assertTrue(stripCompatPickedPicture(video).getOrThrow() === video)
    }
}
