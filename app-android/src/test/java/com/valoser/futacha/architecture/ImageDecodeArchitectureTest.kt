package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A picture's pixels are paid for in memory (width × height × 4 bytes), whatever its bytes: a small file can say
 * 20,000 × 20,000. Pictures shown go through Coil, which decodes at most its `maxBitmapSize` (by default 4096 × 4096,
 * 64 MiB) whatever size a request asks for or leaves out; nothing here raises it. The few places that decode a picture
 * themselves read its size first and decode it smaller, with the pixel count in `Long`; each is listed with how. A new
 * place fails until its budget is written here.
 */
class ImageDecodeArchitectureTest {
    private val decodes = Regex("""\bBitmapFactory\s*\.\s*decode\w*\s*\(|\bImageDecoder\s*\.\s*decode\w*\s*\(|\bBitmapRegionDecoder\b""")

    private val decodersOutsideCoil = mapOf(
        "FutaberWallpaper.kt" to "reads the size, then decodes at most 512 px on the longer side (wallpaperCheckSample)",
        "ToshiakiPostPlatformActions.kt" to "the aspect ratio reads the size only; pHash samples down to TOSHIAKI_PHASH_MAX_DECODE_PIXELS, counted in Long",
        "CompatPostImageCompression.kt" to "reads the size, then samples down to 8,000,000 pixels, counted in Long",
    )

    private val raisesCoilsLimit = Regex("""\bmaxBitmapSize\s*\(""")

    @Test fun onlyListedPlacesDecodeOutsideCoil() {
        val found = ProductionCode.files.filter { decodes.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals("decodes outside Coil: new ones (write their pixel budget here), or listed ones gone", decodersOutsideCoil.keys.sorted(), found.sorted())
    }

    @Test fun nothingRaisesCoilsDecodeLimit() {
        val found = ProductionCode.files.filter { raisesCoilsLimit.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals("Coil's maxBitmapSize changed", emptyList<String>(), found)
    }

    @Test fun theRulesFindWhatTheyLookFor() {
        val code = blankCommentsAndStrings(
            """
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val c = android.graphics.ImageDecoder.decodeBitmap(source) { _, _, _ -> }
            ImageLoader.Builder(context).maxBitmapSize(Size(8192, 8192))
            """.trimIndent(),
        )
        assertEquals(2, decodes.findAll(code).count())
        assertTrue(raisesCoilsLimit.containsMatchIn(code))
    }
}
