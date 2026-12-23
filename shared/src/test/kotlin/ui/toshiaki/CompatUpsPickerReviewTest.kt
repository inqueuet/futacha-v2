package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.MAX_PICKED_IMAGE_BYTES
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Review 2026-11-11: 「imgのスレにあぷ小で画像を張り付けようとしても『添付ファイルが読み込めません』」.
 * The あぷ小 pickers of ふたちゃ・ふたばー風・ふたったー風 read with the 8,192,000-byte default, so a phone
 * photo over that was refused while reading.  All four modes must read up to the posting limit, and a
 * picture over 3000KB must be shrunk instead of refused.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class CompatUpsPickerReviewTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    @Test
    fun everyUpsPickerReadsMoreThanAPhonePhoto() {
        assertTrue(TOSHIAKI_UPS_PICKER_MAX_BYTES > MAX_PICKED_IMAGE_BYTES)
        assertTrue(TOSHIAKI_UPS_PICKER_MAX_BYTES >= 20_000_000L)
        val files = listOf(
            "shared/src/main/kotlin/ui/board/FutachaPostToolbar.kt",
            "shared/src/main/kotlin/ui/toshiaki/ToshiakiPostScreen.kt",
            "shared/src/main/kotlin/ui/futaber/FutaberPostToolsPanel.kt",
            "shared/src/main/kotlin/ui/ftutter/FtutterPost.kt",
        )
        files.forEach { path ->
            val source = File(root, path).readText()
            assertTrue("TOSHIAKI_UPS_PICKER_MAX_BYTES" in source, "$path: あぷ小 picker uses the default read limit")
            // S-1 (final audit): a single あぷ小 pick goes through prepareCompatUpsPick, which strips and then calls
            // prepareCompatUpsUpload (its own test below checks that it shrinks).
            assertTrue("prepareCompatUpsUpload" in source || "prepareCompatUpsPick" in source, "$path: an oversized picture is refused instead of shrunk")
        }
    }

    /**
     * Audit 2026-12-08 G11: ふたったー風's several-picture pick ran applyCompatPickedPictures in a bare launch, so a
     * temporary file that could not be read closed the app; the other modes catch it into a message. (A source test:
     * the launch sits in a composable.)
     */
    @Test
    fun ftutterSeveralPicturePickCatchesAFailureIntoAMessage() {
        val source = File(root, "shared/src/main/kotlin/ui/ftutter/FtutterPost.kt").readText()
        val start = source.indexOf("applyCompatPickedPictures(")
        assertTrue(start >= 0)
        val block = source.substring(start, source.indexOf("upsBusy = false", start))
        assertTrue("scope.launch" !in block, "it runs as the pick's change, not in a coroutine of its own")
        assertTrue("catch (e: kotlinx.coroutines.CancellationException)" in block, "a cancellation still ends it")
        assertTrue("catch (e: Exception)" in block && "error = " in block, "a failure becomes the error text")
    }

    @Test
    fun aSmallPictureIsUploadedAsItIs() = runBlocking {
        val picture = ImageData(jpeg(64, 64), "small.jpg")
        val prepared = prepareCompatUpsUpload(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(picture)).getOrThrow()
        assertFalse(prepared.shrunk)
        assertTrue(prepared.image.bytes.contentEquals(picture.bytes))
    }

    @Test
    fun aPhotoOverThreeMegabytesIsShrunkToFit() = runBlocking {
        val big = jpeg(3000, 2400)
        assertTrue(big.size > 3_000_000, "fixture must exceed the あぷ小 limit (${big.size})")
        val prepared = prepareCompatUpsUpload(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(big, "photo.jpg"))).getOrThrow()
        assertTrue(prepared.shrunk)
        assertTrue(isCompatUpsUploadSizeAllowed(prepared.image.bytes.size))
    }

    @Test
    fun anOversizedGifIsStillRefused() = runBlocking {
        val gif = ByteArray(3_100_000) { 0x47 }
        assertTrue(prepareCompatUpsUpload(com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(gif, "anime.gif"))).isFailure)
        assertEquals("あぷ小の3000KBに収まるよう画像を縮小しました", TOSHIAKI_UPS_SHRUNK_NOTICE)
    }

    private fun jpeg(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val random = Random(7)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, random.nextInt(0x1000000))
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        val param = writer.defaultWriteParam.apply {
            compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT
            compressionQuality = 1f
        }
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.write(null, javax.imageio.IIOImage(image, null, null), param)
        }
        writer.dispose()
        return out.toByteArray()
    }
}
