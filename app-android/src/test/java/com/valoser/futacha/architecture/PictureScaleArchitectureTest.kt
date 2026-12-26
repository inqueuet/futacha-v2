package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A picture is decoded at least as large as it is drawn. Two ways it was not, and each blurred thumbnails:
 *
 * - A request that says a size but not how it is drawn is decoded to fit inside the size; drawn cropped, its short side
 *   is stretched. Every such request says `.scale(…)` or `.drawnCropped(…)`.
 * - The size asked for was a constant smaller than the box (50 dp in a cell that fills its column). A size given to the
 *   preview is a whole thumbnail (250 px, the largest Futaba makes), `pictureBoxPx` of the very side the box is laid
 *   out with, or one of the measured values listed here.
 */
class PictureScaleArchitectureTest {
    @Test fun everySizedRequestSaysHowItIsDrawn() {
        val found = ProductionCode.files.sumOf { sizedRequests(it.text).size }
        assertTrue("the sized requests were found: $found", found >= 14)
        assertEquals(emptyList<String>(), ProductionCode.files.flatMap { file ->
            sizedRequests(file.text).filterNot(DRAWN::containsMatchIn).map { "${file.nameWithExtension}: ${it.take(120)}" }
        })
    }

    @Test fun everyPreviewIsAskedForAtItsBoxSize() {
        val found = ProductionCode.files.sumOf { sizes(it.text).size }
        assertTrue("the preview sizes were found: $found", found >= 15)
        val names = ProductionCode.files.flatMap { file -> sizes(file.text) }.toSet()
        assertEquals("stale entries", emptyList<String>(), MEASURED.keys.filterNot { it in names })
        assertEquals(emptyList<String>(), ProductionCode.files.flatMap { file ->
            tooSmall(file.text).map { "${file.nameWithExtension}: $it" }
        })
    }

    @Test fun theRulesFindTheEarlierCode() {
        val request = "ImageRequest.Builder(context)\n    .data(url)\n    .size(px, px)\n    .precision(Precision.INEXACT)\n    .build()"
        assertEquals(1, sizedRequests("val a = $request").filterNot(DRAWN::containsMatchIn).size)
        assertEquals(0, sizedRequests("val a = ${request.replace(".size(px, px)", ".size(px, px).drawnCropped(crop)")}").filterNot(DRAWN::containsMatchIn).size)
        val cell = "val targetSizePx = with(density) { 50.dp.toPx().toInt() }\nPreview(targetSizePx = targetSizePx, modifier = Modifier.fillMaxSize())"
        assertEquals(listOf("with(density) { 50.dp.toPx().toInt() }"), tooSmall(cell))
        assertEquals(listOf("120"), tooSmall("Preview(url, targetSizePx = 120, contentDescription = x)"))
        assertEquals(listOf("pictureBoxPx(50.dp)"), tooSmall("Preview(targetSizePx = pictureBoxPx(50.dp), modifier = Modifier.fillMaxSize())"))
        assertEquals(emptyList<String>(), tooSmall("Preview(targetSizePx = com.app.pictureBoxPx(50.dp), modifier = Modifier.size(50.dp))"))
        assertEquals(emptyList<String>(), tooSmall("Preview(targetSizePx = 250, modifier = Modifier.fillMaxSize())"))
    }

    private companion object {
        val DRAWN = Regex("""\.(?:scale|drawnCropped)\(""")
        private val REQUEST = Regex("""\bImageRequest\.Builder\(""")
        private val SIZE = Regex("""\btargetSizePx\s*=(?!=)\s*""")
        private const val WHOLE_THUMBNAIL_PX = 250

        val MEASURED = mapOf(
            "cellPx" to "ふたったー風's grid: the measured width by its columns",
            "pictureSizePx" to "ふたちゃ's grid: gridCellSide of the measured width",
            "postPicturePx" to "ふたったー風: ftutterImageTargetPx of the post's own box, 500 at least",
            "targetSizePx" to "handed on, or declared in the same file and looked at there",
            "thumbnailPixels" to "ふたったー風: the size the person chose in its settings",
        )

        /** Each builder chain that says a size, up to its `build()`. */
        fun sizedRequests(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return REQUEST.findAll(code).map { start ->
                val end = code.indexOf(".build()", start.range.first).let { if (it < 0) code.length else it }
                code.substring(start.range.first, end)
            }.filter { ".size(" in it }.toList()
        }

        fun sizes(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return SIZE.findAll(code).map { value(code, it.range.last + 1) }.toList()
        }

        fun tooSmall(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return SIZE.findAll(code).mapNotNull { match ->
                val value = value(code, match.range.last + 1)
                val side = Regex("""^(?:[a-z]\w*\.)*pictureBoxPx\((.+)\)$""").find(value)?.groupValues?.get(1)
                val good = when {
                    value.toIntOrNull() != null -> value.toInt() >= WHOLE_THUMBNAIL_PX
                    side != null -> code.substring((match.range.first - NEAR).coerceAtLeast(0), (match.range.last + NEAR).coerceAtMost(code.length))
                        .let { near -> ".size($side)" in near || side.startsWith("maxOf(settings.tabWidth, settings.tabHeight)") }
                    else -> value in MEASURED
                }
                value.takeUnless { good }
            }.toList()
        }

        private const val NEAR = 2_000

        /** One value from [from]: up to a comma, a closing bracket or a line end outside brackets. */
        private fun value(code: String, from: Int): String {
            var depth = 0
            var at = from
            while (at < code.length) {
                when (code[at]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> { if (depth == 0) break; depth-- }
                    ',', '\n' -> if (depth == 0) break
                }
                at++
            }
            return code.substring(from, at).trim()
        }
    }
}
