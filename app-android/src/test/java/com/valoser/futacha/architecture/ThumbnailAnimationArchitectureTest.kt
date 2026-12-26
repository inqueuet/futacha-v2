package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place of the shared code that builds a picture request follows 「サムネイルのGIFを動かす」 (`.stillPicture(…)`, from
 * `thumbnailStaysStill`), or is listed with the reason it does not. Only the thumbnails upgraded to their originals looked
 * at the switch: a small picture given the original itself (a あぷ小 picture, the original taken after a failed thumbnail)
 * moved with the switch off.
 */
class ThumbnailAnimationArchitectureTest {
    @Test fun everyPictureRequestFollowsTheSwitchOrSaysWhyNot() {
        val found = ProductionCode.files.map { it.nameWithExtension to free(it.text) }.sumByName().filterValues { it > 0 }
        assertEquals("requests that do not follow the switch", KEPT.mapValues { it.value.first }, found)
        val following = ProductionCode.files.sumOf { Regex("""\.stillPicture\(""").findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the requests that follow it were found: $following", following >= 10)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val painter = rememberAsyncImagePainter(
                model = ImageRequest.Builder(platformContext).data(previewUrl).size(px, px).precision(Precision.INEXACT).build(),
                imageLoader = imageLoader
            )
            val now = ImageRequest.Builder(platformContext).data(url).apply { if (gif) transformations(a.build()) }.stillPicture(still).build()
        """.trimIndent()
        assertEquals(1, free(earlier))
    }

    private companion object {
        /** The requests of [text] with no `.stillPicture(` before their own `.build()`. */
        fun free(text: String): Int {
            val code = blankCommentsAndStrings(text)
            return Regex("""ImageRequest\.Builder\(""").findAll(code).count { start ->
                var depth = 0
                var at = start.range.last
                var follows = false
                while (at < code.length) {
                    when (code[at]) {
                        '(', '{' -> depth++
                        ')', '}' -> { depth--; if (depth < 0) break }
                        '.' -> if (depth == 0) {
                            if (code.startsWith(".stillPicture(", at)) follows = true
                            if (code.startsWith(".build(", at)) break
                        }
                    }
                    at++
                }
                !follows
            }
        }

        const val WHOLE = "the picture itself, opened by the person: it moves"
        const val POSTER = "a video's first frame"
        val KEPT = mapOf(
            "FutaberVideoPoster.kt" to (1 to POSTER),
            "ThreadVideoPreviewComponents.kt" to (1 to POSTER),
            "ToshiakiViewerScaffold.kt" to (1 to POSTER),
            "ThreadImagePreviewComponents.kt" to (2 to WHOLE),
            "ToshiakiViewerScreen.kt" to (3 to WHOLE),
            "ThreadAttachmentGallerySupport.kt" to (1 to "always one frame (StaticGifThumbnailTransformation)"),
            "HighQualityThumbnail.kt" to (1 to "the plan's allowAnimation is the switch"),
            "ImageEditSession.kt" to (1 to "read to be edited: one frame, never shown moving"),
        )
    }
}
